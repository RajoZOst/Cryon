package com.rajozost.anticheat.core.alt;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Every account's {@link AltRecord}, the banned ones among them, and the hashes of IP-banned addresses. Owned by one
 * thread (the alt service's); not thread-safe. Bounded to {@value #MAX_RECORDS} records: beyond it the longest unseen
 * account that is not banned is dropped. A match scans the banned records only (or all for a staff lookup), a few
 * microseconds per thousand.
 */
public final class AltStore {

    public static final int MAX_RECORDS = 50_000;
    /**
     * An address used by more accounts than this is shared (a proxy without IP forwarding, a school, a café) and links
     * nobody, unless at least half of them are banned: that is one player and a pile of accounts. A network
     * ({@code /24}) used by more than {@link #MAX_SUBNET_ACCOUNTS} links nobody either (a provider's NAT).
     */
    public static final int MAX_IP_ACCOUNTS = 10;
    public static final int MAX_SUBNET_ACCOUNTS = 30;
    /**
     * A mod list is no trait of one player where more accounts than this have it and more than one in
     * {@link #MODS_SHARE} (Forge alone, a popular pack), again unless at least half of them are banned.
     */
    public static final int MAX_MODS_ACCOUNTS = 5;
    static final int MODS_SHARE = 50;
    private static final int MAGIC = 0x4143414C; // ACAL
    private static final int VERSION = 1;

    /** One account like another, with its points and shared traits ({@link AltMatcher}). */
    public static final class Match {
        public final AltRecord other;
        public final int score;
        public final int mask;

        Match(AltRecord other, int score, int mask) {
            this.other = other;
            this.score = score;
            this.mask = mask;
        }
    }

    private final File file;
    private final Map<UUID, AltRecord> byId = new HashMap<>();
    private final Map<String, UUID> byName = new HashMap<>();
    private final Map<UUID, AltRecord> banned = new HashMap<>();
    private Set<Long> bannedIps = Collections.emptySet();
    /** Accounts per address hash and per network hash (an account counts once per hash it holds); {@link #index}. */
    private final Map<Long, Integer> ipAccounts = new HashMap<>();
    private final Map<Long, Integer> subnetAccounts = new HashMap<>();
    /** Accounts per mod list. */
    private final Map<Integer, Integer> modsAccounts = new HashMap<>();
    /** The banned ones among {@link #ipAccounts} and {@link #modsAccounts}. */
    private final Map<Long, Integer> ipBanned = new HashMap<>();
    private final Map<Integer, Integer> modsBanned = new HashMap<>();
    private final AltMatcher.Common common = new AltMatcher.Common() {
        @Override
        public boolean crowded(long hash) {
            return AltStore.this.crowded(hash);
        }

        @Override
        public boolean mods(int hash) {
            int n = modsAccounts.getOrDefault(hash, 0);
            return n > byId.size() / MODS_SHARE && shared(n, modsBanned.getOrDefault(hash, 0), MAX_MODS_ACCOUNTS);
        }
    };
    private boolean dirty;

    public AltStore(File file) {
        this.file = file;
    }

    public int size() {
        return byId.size();
    }

    public int bannedCount() {
        return banned.size();
    }

    public AltRecord get(UUID id) {
        return byId.get(id);
    }

    /** By exact UUID or name (any case); null if never seen. */
    public AltRecord find(String nameOrUuid) {
        try {
            return byId.get(UUID.fromString(nameOrUuid));
        } catch (IllegalArgumentException e) {
            UUID id = byName.get(nameOrUuid.toLowerCase(Locale.ROOT));
            return id == null ? null : byId.get(id);
        }
    }

    /** Adds or updates an account from a fresh sample; returns the stored record. */
    public AltRecord upsert(AltRecord sample) {
        AltRecord r = byId.get(sample.id);
        if (r == null) {
            if (byId.size() >= MAX_RECORDS) {
                evictOne();
            }
            r = new AltRecord(sample.id);
            r.firstMillis = sample.lastMillis;
            byId.put(r.id, r);
        }
        if (!r.name.isEmpty() && !r.name.equalsIgnoreCase(sample.name) && !sample.name.isEmpty()) {
            byName.remove(r.name.toLowerCase(Locale.ROOT), r.id);
        }
        index(r, -1);
        r.merge(sample);
        index(r, 1);
        if (!r.name.isEmpty()) {
            byName.put(r.name.toLowerCase(Locale.ROOT), r.id);
        }
        dirty = true;
        return r;
    }

    /**
     * Marks an account banned (a record is made for an account never seen, so a later sample fills it in). True if it
     * was not banned before.
     */
    public boolean markBanned(UUID id, String name, String reason, long millis) {
        AltRecord r = byId.get(id);
        if (r == null) {
            AltRecord sample = new AltRecord(id);
            sample.name = name == null ? "" : name;
            sample.lastMillis = millis;
            r = upsert(sample);
        }
        boolean fresh = !r.banned();
        index(r, -1);
        r.bannedMillis = millis;
        index(r, 1);
        r.banReason = reason == null ? "" : reason;
        banned.put(id, r);
        dirty = true;
        return fresh;
    }

    /** Lifts a ban (unbanned by staff). True if it was banned. */
    public boolean unban(UUID id) {
        AltRecord r = banned.remove(id);
        if (r == null) {
            return false;
        }
        index(r, -1);
        r.bannedMillis = 0L;
        index(r, 1);
        r.banReason = "";
        dirty = true;
        return true;
    }

    /** The banned accounts' IDs (copy). */
    public Set<UUID> bannedIds() {
        return new HashSet<>(banned.keySet());
    }

    /** Hashes of the addresses on the server's IP-ban list. */
    public void setBannedIps(Set<Long> hashes) {
        bannedIps = hashes;
    }

    /** True if one of the account's addresses is IP-banned. */
    public boolean ipBanned(AltRecord r) {
        for (long ip : r.ips) {
            if (ip != 0L && bannedIps.contains(ip)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Accounts with at least {@code minScore} points against {@code who}, best first, at most {@code limit}. Only
     * banned accounts with {@code bannedOnly}, only accounts not banned with {@code unbannedOnly}.
     */
    public List<Match> matches(AltRecord who, boolean bannedOnly, boolean unbannedOnly, int minScore, int limit) {
        List<Match> out = new ArrayList<>();
        for (AltRecord o : bannedOnly ? banned.values() : byId.values()) {
            if (o == who || o.id.equals(who.id) || (unbannedOnly && o.banned())) {
                continue;
            }
            long c = AltMatcher.compare(who, o, common);
            int score = AltMatcher.score(c);
            if (score >= minScore) {
                out.add(new Match(o, score, AltMatcher.mask(c)));
            }
        }
        out.sort((x, y) -> Integer.compare(y.score, x.score));
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /**
     * Drops accounts not seen since {@code before}, banned ones not banned or seen since {@code bannedBefore}.
     * Returns how many.
     */
    public int purge(long before, long bannedBefore) {
        int n = 0;
        for (Iterator<AltRecord> it = byId.values().iterator(); it.hasNext(); ) {
            AltRecord r = it.next();
            boolean old = r.banned() ? Math.max(r.lastMillis, r.bannedMillis) < bannedBefore : r.lastMillis < before;
            if (old) {
                index(r, -1);
                it.remove();
                byName.remove(r.name.toLowerCase(Locale.ROOT), r.id);
                banned.remove(r.id);
                n++;
            }
        }
        if (n > 0) {
            dirty = true;
        }
        return n;
    }

    /** True if too many accounts share this address or network hash for it to link two of them. */
    public boolean crowded(long hash) {
        Integer ip = ipAccounts.get(hash);
        if (ip != null) {
            return shared(ip, ipBanned.getOrDefault(hash, 0), MAX_IP_ACCOUNTS);
        }
        Integer net = subnetAccounts.get(hash);
        return net != null && net > MAX_SUBNET_ACCOUNTS;
    }

    private static boolean shared(int accounts, int banned, int max) {
        return accounts > max && 2 * banned < accounts;
    }

    private void index(AltRecord r, int delta) {
        for (int i = 0; i < AltRecord.ADDRESSES; i++) {
            count(ipAccounts, r.ips[i], delta, r.ips, i);
            count(subnetAccounts, r.subnets[i], delta, r.subnets, i);
            if (r.banned()) {
                count(ipBanned, r.ips[i], delta, r.ips, i);
            }
        }
        if (r.modsHash != 0) {
            add(modsAccounts, r.modsHash, delta);
            if (r.banned()) {
                add(modsBanned, r.modsHash, delta);
            }
        }
    }

    /** Adds {@code delta} for {@code hash} unless it already appeared earlier in the same array. */
    private static void count(Map<Long, Integer> counts, long hash, int delta, long[] all, int at) {
        if (hash == 0L) {
            return;
        }
        for (int j = 0; j < at; j++) {
            if (all[j] == hash) {
                return;
            }
        }
        add(counts, hash, delta);
    }

    private static <K> void add(Map<K, Integer> counts, K key, int delta) {
        int next = counts.getOrDefault(key, 0) + delta;
        if (next <= 0) {
            counts.remove(key);
        } else {
            counts.put(key, next);
        }
    }

    private void evictOne() {
        AltRecord oldest = null;
        for (AltRecord r : byId.values()) {
            if (!r.banned() && (oldest == null || r.lastMillis < oldest.lastMillis)) {
                oldest = r;
            }
        }
        if (oldest != null) {
            index(oldest, -1);
            byId.remove(oldest.id);
            byName.remove(oldest.name.toLowerCase(Locale.ROOT), oldest.id);
        }
    }

    /** Reads the file if it exists; returns the records read. A damaged file leaves what was read so far. */
    public int load() throws IOException {
        if (!file.isFile()) {
            return 0;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("not an alt file");
            }
            int version = in.readInt();
            if (version != VERSION) {
                throw new IOException("unknown version " + version);
            }
            int n = in.readInt();
            for (int i = 0; i < n && byId.size() < MAX_RECORDS; i++) {
                AltRecord r = AltRecord.read(in);
                byId.put(r.id, r);
                index(r, 1);
                if (!r.name.isEmpty()) {
                    byName.put(r.name.toLowerCase(Locale.ROOT), r.id);
                }
                if (r.banned()) {
                    banned.put(r.id, r);
                }
            }
        }
        dirty = false;
        return byId.size();
    }

    /** Writes the file (through a temporary file) if anything changed. */
    public void save() throws IOException {
        if (!dirty) {
            return;
        }
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(byId.size());
            for (AltRecord r : byId.values()) {
                r.write(out);
            }
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        dirty = false;
    }
}
