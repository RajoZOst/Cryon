package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.alt.AddressHasher;
import com.rajozost.anticheat.core.alt.AltMatcher;
import com.rajozost.anticheat.core.alt.AltRecord;
import com.rajozost.anticheat.core.alt.AltStore;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Alt linking: every account's fingerprint ({@link AltRecord}: brand, Forge mods, client settings, mouse step, ping
 * and keyed hashes of its addresses) is kept in {@code alts.dat}; a new or changed fingerprint is compared with every
 * banned account, and a ban with every account not banned. A match of {@code alts.alert-score} points tells staff
 * (chat, console, violations.log). Information only: nobody is banned for a match.
 *
 * <p>The main thread samples online players every {@value #SAMPLE_SECONDS} s (a few field reads each; a sample is
 * sent only when it changed) and reads the server's ban lists every {@value #BAN_SYNC_SECONDS} s. Hashing, matching
 * and the file live on one daemon thread. Raw addresses never leave memory: they are hashed with a random key
 * ({@code alts.key}) that is made once and stays on the server.
 */
public final class AltService {

    static final long SAMPLE_SECONDS = 10L;
    static final long BAN_SYNC_SECONDS = 120L;
    private static final long SAVE_SECONDS = 60L;
    private static final long PURGE_HOURS = 6L;
    /** A session's fingerprint is first judged after this long (brand, settings and ping have arrived). */
    private static final long SETTLE_MILLIS = 5_000L;
    /** Ban reasons of bans read from the server's ban list (lifted when the entry goes). */
    private static final String BAN_LIST = "ban-list";
    static final int DEFAULT_ALERT_SCORE = 60;
    static final int DEFAULT_STRONG_SCORE = 85;
    static final int DEFAULT_RETENTION_DAYS = 90;
    static final int DEFAULT_BANNED_RETENTION_DAYS = 365;
    private static final int LOOKUP_LIMIT = 8;
    private static final int LOOKUP_MIN_SCORE = 25;

    private final Plugin plugin;
    private final CheckService checks;
    private final AltStore store;
    private final Background io;
    /** Io thread only. */
    private AddressHasher hasher;
    /** Io thread only: per online player, the score band already reported per banned account (1 alert, 2 strong). */
    private final Map<UUID, Map<UUID, Integer>> reported = new HashMap<>();
    /** Main thread: the last sample signature per online player. */
    private final Map<UUID, Long> sent = new HashMap<>();
    private final Map<UUID, Long> joined = new ConcurrentHashMap<>();
    private SessionRegistry sessions;
    private BukkitTask sampler;
    private BukkitTask banSync;

    private volatile boolean enabled = true;
    private volatile int alertScore = DEFAULT_ALERT_SCORE;
    private volatile int strongScore = DEFAULT_STRONG_SCORE;
    private volatile long retentionMillis = TimeUnit.DAYS.toMillis(DEFAULT_RETENTION_DAYS);
    private volatile long bannedRetentionMillis = TimeUnit.DAYS.toMillis(DEFAULT_BANNED_RETENTION_DAYS);
    private volatile boolean ready;

    AltService(Plugin plugin, CheckService checks) {
        this.plugin = plugin;
        this.io = new Background(plugin, "Cryon-alts", "Alts");
        this.checks = checks;
        this.store = new AltStore(new File(plugin.getDataFolder(), "alts.dat"));
    }

    /** Main thread, from {@link CheckService#load()}. */
    void configure(boolean enabled, int alertScore, int strongScore, int retentionDays, int bannedRetentionDays) {
        this.enabled = enabled;
        this.alertScore = Math.max(1, alertScore);
        this.strongScore = Math.max(this.alertScore, strongScore);
        this.retentionMillis = TimeUnit.DAYS.toMillis(Math.max(1, retentionDays));
        this.bannedRetentionMillis = TimeUnit.DAYS.toMillis(Math.max(retentionDays, bannedRetentionDays));
    }

    public boolean enabled() {
        return enabled;
    }

    /** Main thread, once the sessions exist. */
    void start(SessionRegistry sessions) {
        this.sessions = sessions;
        sessions.onCreate(s -> {
            UUID id = s.context().uuid();
            if (id != null) {
                joined.put(id, System.currentTimeMillis());
            }
        });
        sessions.onRemove(s -> {
            UUID id = s.context().uuid();
            if (id != null) {
                joined.remove(id);
                io.run(() -> reported.remove(id));
            }
        });
        io.run(() -> {
            try {
                hasher = new AddressHasher(key());
            } catch (IOException e) {
                plugin.getLogger().warning("Alts: cannot read or write alts.key (" + e.getMessage()
                        + "); alt linking is off until the next restart");
                return;
            }
            try {
                int n = store.load();
                long now = System.currentTimeMillis();
                n -= store.purge(now - retentionMillis, now - bannedRetentionMillis);
                plugin.getLogger().info("Alts: " + n + " accounts, " + store.bannedCount() + " banned");
            } catch (IOException e) {
                plugin.getLogger().warning("Alts: cannot read alts.dat (" + e.getMessage() + "), starting empty");
            }
            ready = true;
        });
        io.scheduleWithFixedDelay(this::save, SAVE_SECONDS, SAVE_SECONDS, TimeUnit.SECONDS);
        io.scheduleWithFixedDelay(() -> {
            long now = System.currentTimeMillis();
            store.purge(now - retentionMillis, now - bannedRetentionMillis);
        }, PURGE_HOURS, PURGE_HOURS, TimeUnit.HOURS);
        sampler = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::sample), 20L * SAMPLE_SECONDS, 20L * SAMPLE_SECONDS);
        banSync = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::syncBans), 20L * 15L, 20L * BAN_SYNC_SECONDS);
    }

    /** The server's own random key; made once. Io thread. */
    private byte[] key() throws IOException {
        File file = new File(plugin.getDataFolder(), "alts.key");
        if (file.isFile()) {
            byte[] key = Files.readAllBytes(file.toPath());
            if (key.length >= 16) {
                return key;
            }
        }
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        plugin.getDataFolder().mkdirs();
        Files.write(file.toPath(), key);
        return key;
    }

    // ---- sampling (main thread) ------------------------------------------------------------------------------------

    private void sample() {
        if (!enabled || !ready || sessions == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Session session : sessions.all()) {
            UUID id = session.context().uuid();
            Long since = id == null ? null : joined.get(id);
            if (since == null || now - since < SETTLE_MILLIS) {
                continue;
            }
            Player player = Bukkit.getPlayer(id);
            if (player == null) {
                continue;
            }
            InetSocketAddress socket = player.getAddress();
            InetAddress inet = socket == null ? null : socket.getAddress();
            byte[] raw = inet == null ? null : inet.getAddress();
            byte[] address = AddressHasher.tells(raw) ? raw : null;
            AltRecord r = new AltRecord(id);
            r.name = player.getName();
            r.lastMillis = now;
            fill(r, session);
            // With the join in it: an account that comes back is judged and reported again, and its last visit is kept.
            long signature = signature(r, address) * 31 + since;
            Long last = sent.get(id);
            if (last != null && last == signature) {
                continue;
            }
            sent.put(id, signature);
            io.run(() -> judge(r, address));
        }
        if (sent.size() > 2 * sessions.all().size() + 64) {
            sent.keySet().retainAll(joined.keySet());
        }
    }

    /** What the session knows; main thread reads of fields the network thread writes (a stale value is harmless). */
    private static void fill(AltRecord r, Session session) {
        r.protocol = session.protocol();
        ClientChecks client = session.check(ClientChecks.class);
        if (client != null) {
            r.brand = AltRecord.clean(client.brand());
            List<String> mods = client.mods();
            if (mods != null && !mods.isEmpty()) {
                List<String> sorted = new ArrayList<>(mods);
                Collections.sort(sorted);
                int h = sorted.hashCode();
                r.modsHash = h == 0 ? 1 : h;
            }
        }
        String locale = session.settingsLocale();
        int packed = session.settingsPacked();
        if (locale != null && packed >= 0) {
            r.locale = AltRecord.clean(locale);
            r.viewDistance = packed & 0xFF;
            r.chat = (packed >>> 8) & 0xFF;
            r.skin = (packed >>> 16) & 0xFF;
        }
        KillAuraChecks aura = session.check(KillAuraChecks.class);
        if (aura != null) {
            r.step = (float) aura.mouseStep();
        }
        long rtt = session.context().latency().medianRttNanos();
        if (rtt >= 0L) {
            r.pingMillis = (int) Math.min(5_000L, Math.round(rtt / 1e6));
        }
    }

    /** Changes when a field the matcher uses changes (ping in 5 ms steps, so jitter does not resend). */
    private static long signature(AltRecord r, byte[] address) {
        long h = java.util.Arrays.hashCode(address);
        h = h * 31 + (r.brand == null ? 0 : r.brand.hashCode());
        h = h * 31 + r.modsHash;
        h = h * 31 + r.protocol;
        h = h * 31 + (r.locale == null ? 0 : r.locale.hashCode());
        h = h * 31 + r.viewDistance;
        h = h * 31 + r.chat;
        h = h * 31 + r.skin;
        h = h * 31 + Float.floatToIntBits(r.step);
        h = h * 31 + (r.pingMillis < 0 ? -1 : r.pingMillis / 5);
        return h;
    }

    // ---- matching (io thread) --------------------------------------------------------------------------------------

    private void judge(AltRecord sample, byte[] address) {
        if (hasher == null) {
            return;
        }
        if (address != null) {
            sample.addAddress(hasher.ip(address), hasher.subnet(address));
            java.util.Arrays.fill(address, (byte) 0);
        }
        AltRecord r = store.upsert(sample);
        if (r.banned()) {
            return;
        }
        Map<UUID, Integer> done = reported.computeIfAbsent(r.id, k -> new HashMap<>());
        if (store.ipBanned(r) && done.put(r.id, 2) == null) {
            String text = r.name + " plays from an IP-banned address";
            io.main(() -> alert(text, r.name + " " + r.id + " ALT ip-banned-address"));
        }
        for (AltStore.Match m : store.matches(r, true, false, alertScore, 3)) {
            int band = m.score >= strongScore ? 2 : 1;
            Integer before = done.get(m.other.id);
            if (before != null && before >= band) {
                continue;
            }
            done.put(m.other.id, band);
            String traits = AltMatcher.reasons(m.mask, r);
            String level = band == 2 ? "very likely" : "possible";
            String chat = ChatColor.AQUA + r.name + ChatColor.GOLD + " is a " + level + " alt of banned "
                    + ChatColor.AQUA + m.other.name + ChatColor.WHITE + " (" + m.score + " points: " + traits + "; "
                    + m.other.name + " banned " + date(m.other.bannedMillis) + " for " + m.other.banReason + ")";
            String log = r.name + " " + r.id + " ALT of=" + m.other.name + " " + m.other.id + " score=" + m.score
                    + " traits=" + traits;
            io.main(() -> alert(chat, log));
        }
    }

    /** Any thread: an account was banned (auto-ban or the ban list). Reports the accounts that look like it. */
    void banned(UUID id, String name, String reason) {
        if (!enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        io.run(() -> {
            if (!store.markBanned(id, name, reason, now)) {
                return;
            }
            AltRecord r = store.get(id);
            List<AltStore.Match> alts = store.matches(r, false, true, alertScore, 5);
            if (alts.isEmpty()) {
                return;
            }
            StringBuilder list = new StringBuilder();
            for (AltStore.Match m : alts) {
                if (list.length() > 0) {
                    list.append("; ");
                }
                list.append(m.other.name).append(" (").append(m.score).append(": ")
                        .append(AltMatcher.reasons(m.mask, m.other)).append(')');
                if (joined.containsKey(m.other.id)) {
                    reported.computeIfAbsent(m.other.id, k -> new HashMap<>())
                            .put(id, m.score >= strongScore ? 2 : 1);
                }
            }
            String text = list.toString();
            io.main(() -> alert(ChatColor.AQUA + r.name + ChatColor.GOLD + " banned; possible alts: " + ChatColor.WHITE
                            + text, r.name + " " + id + " ALT-SCAN " + text));
        });
    }

    // ---- ban lists (main thread reads, io thread applies) ----------------------------------------------------------

    private void syncBans() {
        if (!enabled || !ready) {
            return;
        }
        Set<String> names = new HashSet<>();
        Map<String, String> reasons = new HashMap<>();
        for (BanEntry e : Bukkit.getBanList(BanList.Type.NAME).getBanEntries()) {
            if (e.getTarget() != null) {
                String n = e.getTarget().toLowerCase(Locale.ROOT);
                names.add(n);
                String why = e.getReason();
                reasons.put(n, BAN_LIST + (why == null || why.isEmpty() ? "" : ": " + why));
            }
        }
        Set<String> ips = new HashSet<>(Bukkit.getIPBans());
        io.run(() -> {
            if (hasher == null) {
                return;
            }
            Set<Long> hashes = new HashSet<>();
            for (String ip : ips) {
                byte[] a = literal(ip);
                if (a != null) {
                    hashes.add(hasher.ip(a));
                }
            }
            store.setBannedIps(hashes);
            for (UUID id : store.bannedIds()) {
                AltRecord r = store.get(id);
                if (r != null && r.banReason.startsWith(BAN_LIST)
                        && !names.contains(r.name.toLowerCase(Locale.ROOT))) {
                    store.unban(id);
                }
            }
            for (String n : names) {
                AltRecord r = store.find(n);
                if (r != null && !r.banned()) {
                    banned(r.id, r.name, reasons.get(n));
                }
            }
        });
    }

    /** A numeric address as bytes without a name lookup, or null. */
    static byte[] literal(String ip) {
        if (ip == null || ip.isEmpty() || !(ip.indexOf(':') >= 0 || Character.isDigit(ip.charAt(0)))) {
            return null;
        }
        for (int i = 0; i < ip.length(); i++) {
            char c = ip.charAt(i);
            if (!(Character.isDigit(c) || c == '.' || c == ':' || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return null;
            }
        }
        try {
            return InetAddress.getByName(ip).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    // ---- staff lookup ----------------------------------------------------------------------------------------------

    /** {@code /ac alts <player>}: the accounts most like it, banned ones marked. */
    void lookup(CommandSender sender, String nameOrUuid) {
        int min = LOOKUP_MIN_SCORE;
        io.run(() -> {
            AltRecord r = store.find(nameOrUuid);
            List<String> lines = new ArrayList<>();
            if (r == null) {
                lines.add(ChatColor.WHITE + "No alt data on " + nameOrUuid + " (seen in the last "
                        + TimeUnit.MILLISECONDS.toDays(retentionMillis) + " days?).");
            } else {
                lines.add(ChatTheme.PREFIX + "Alts for " + ChatColor.AQUA + r.name + ChatColor.WHITE + " (last seen "
                        + date(r.lastMillis) + describe(r) + (r.banned() ? ChatColor.RED + ", banned: "
                        + r.banReason : "") + ChatColor.WHITE + ")");
                if (store.ipBanned(r)) {
                    lines.add(ChatColor.RED + " Plays from an IP-banned address.");
                }
                List<AltStore.Match> list = store.matches(r, false, false, min, LOOKUP_LIMIT);
                if (list.isEmpty()) {
                    lines.add(ChatColor.WHITE + " No accounts with " + min + "+ points.");
                }
                for (AltStore.Match m : list) {
                    ChatColor c = m.score >= strongScore ? ChatColor.RED : m.score >= alertScore ? ChatColor.GOLD
                            : ChatColor.WHITE;
                    lines.add(c + " " + m.score + " " + ChatColor.AQUA + m.other.name + (m.other.banned()
                            ? ChatColor.RED + " [banned]" : "") + ChatColor.WHITE + " " + AltMatcher.reasons(m.mask, r)
                            + ", last " + date(m.other.lastMillis));
                }
                lines.add(ChatColor.GRAY + " Alert from " + alertScore + " points, certain from " + strongScore
                        + ". Only a trace: confirm yourself before a ban.");
            }
            io.main(() -> {
                for (String l : lines) {
                    sender.sendMessage(l);
                }
            });
        });
    }

    private static String describe(AltRecord r) {
        StringBuilder b = new StringBuilder();
        if (r.brand != null) {
            b.append(", ").append(r.brand);
        }
        if (r.step > 0.0F) {
            b.append(String.format(Locale.ROOT, ", sens %.0f%%", AltRecord.sensitivityPercent(r.step)));
        }
        if (r.locale != null) {
            b.append(", ").append(r.locale);
        }
        return b.toString();
    }

    /** Accounts and banned accounts known; main thread (a racy read of two sizes). */
    String status() {
        return enabled ? store.size() + " accounts, " + store.bannedCount() + " banned" : "off";
    }

    // ---- plumbing --------------------------------------------------------------------------------------------------

    private void alert(String chat, String log) {
        checks.altAlert(ChatTheme.PREFIX + chat, log);
    }

    private static String date(long millis) {
        return new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT).format(new Date(millis));
    }

    private void save() {
        try {
            store.save();
        } catch (IOException e) {
            plugin.getLogger().warning("Alts: cannot write alts.dat: " + e);
        }
    }

    /** Main thread, on disable: stops sampling and writes the file. */
    void close() {
        if (sampler != null) {
            sampler.cancel();
        }
        if (banSync != null) {
            banSync.cancel();
        }
        io.close(this::save, 3);
    }
}
