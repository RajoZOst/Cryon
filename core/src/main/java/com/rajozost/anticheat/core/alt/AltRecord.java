package com.rajozost.anticheat.core.alt;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

/**
 * One account's fingerprint for alt linking: what its client says about itself (brand, Forge mods, settings), the
 * mouse step (sensitivity), its ping and the keyed hashes of the addresses it played from. No raw address is stored:
 * {@link #ips} and {@link #subnets} are HMAC values whose key never leaves the server. Plain data; not thread-safe.
 */
public final class AltRecord {

    /** Addresses remembered per account (most recent first). */
    public static final int ADDRESSES = 4;
    static final int MAX_TEXT = 64;

    public final UUID id;
    public String name = "";
    public long firstMillis;
    public long lastMillis;
    /** Keyed hashes of the latest addresses (IPv6: their /64) and their /24 or /48 (IPv6) networks; 0 = empty slot. */
    public final long[] ips = new long[ADDRESSES];
    public final long[] subnets = new long[ADDRESSES];
    /** {@code MC|Brand}, lower case; null until known. */
    public String brand;
    /** Hash of the sorted Forge mod list (name and version); 0 without mods. */
    public int modsHash;
    /** Client protocol (47 = 1.8.x); 0 unknown. */
    public int protocol;
    /** Client settings ({@code C15}): locale lower case (null until known), view distance, chat, skin parts. */
    public String locale;
    public int viewDistance = -1;
    /** Chat visibility ordinal times two, plus one with chat colours; -1 unknown. */
    public int chat = -1;
    public int skin = -1;
    /** Degrees one mouse count turns the camera (MouseStep); 0 unknown. */
    public float step;
    /** Median transaction round trip in ms; -1 unknown. */
    public int pingMillis = -1;
    /** Ban time in ms, 0 when not banned; with the reason. */
    public long bannedMillis;
    public String banReason = "";

    public AltRecord(UUID id) {
        this.id = id;
    }

    public boolean banned() {
        return bannedMillis > 0L;
    }

    /** Puts an address hash (and its network's) first, dropping the oldest. */
    public void addAddress(long ip, long subnet) {
        if (ip == 0L) {
            return;
        }
        int at = ADDRESSES - 1;
        for (int i = 0; i < ADDRESSES; i++) {
            if (ips[i] == ip) {
                at = i;
                break;
            }
        }
        for (int i = at; i > 0; i--) {
            ips[i] = ips[i - 1];
            subnets[i] = subnets[i - 1];
        }
        ips[0] = ip;
        subnets[0] = subnet;
    }

    /** Takes every field {@code o} knows (a newer sample of the same account); ban state and first time are kept. */
    public void merge(AltRecord o) {
        if (!o.name.isEmpty()) {
            name = o.name;
        }
        lastMillis = Math.max(lastMillis, o.lastMillis);
        if (firstMillis == 0L || (o.firstMillis > 0L && o.firstMillis < firstMillis)) {
            firstMillis = o.firstMillis;
        }
        for (int i = ADDRESSES - 1; i >= 0; i--) {
            addAddress(o.ips[i], o.subnets[i]);
        }
        if (o.brand != null) {
            brand = o.brand;
        }
        if (o.brand != null || o.modsHash != 0) {
            modsHash = o.modsHash;
        }
        if (o.protocol != 0) {
            protocol = o.protocol;
        }
        if (o.locale != null) {
            locale = o.locale;
        }
        if (o.viewDistance >= 0) {
            viewDistance = o.viewDistance;
        }
        if (o.chat >= 0) {
            chat = o.chat;
        }
        if (o.skin >= 0) {
            skin = o.skin;
        }
        if (o.step > 0.0F) {
            step = o.step;
        }
        if (o.pingMillis >= 0) {
            pingMillis = o.pingMillis;
        }
    }

    /** Text as stored: trimmed to {@value #MAX_TEXT} chars and lower case, or null. */
    public static String clean(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim().toLowerCase(Locale.ROOT);
        return t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT) : t;
    }

    /** Sensitivity in percent (0-200) for a mouse step, as the options screen shows it; NaN for 0. */
    public static double sensitivityPercent(double step) {
        if (!(step > 0.0D)) {
            return Double.NaN;
        }
        double f = Math.cbrt(step / 1.2D);
        return (f - 0.2D) / 0.6D * 200.0D;
    }

    void write(DataOutput out) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
        out.writeUTF(name);
        out.writeLong(firstMillis);
        out.writeLong(lastMillis);
        for (int i = 0; i < ADDRESSES; i++) {
            out.writeLong(ips[i]);
            out.writeLong(subnets[i]);
        }
        out.writeUTF(brand == null ? "\0" : brand);
        out.writeInt(modsHash);
        out.writeInt(protocol);
        out.writeUTF(locale == null ? "\0" : locale);
        out.writeByte(viewDistance);
        out.writeByte(chat);
        out.writeShort(skin);
        out.writeFloat(step);
        out.writeInt(pingMillis);
        out.writeLong(bannedMillis);
        out.writeUTF(banReason.length() > 200 ? banReason.substring(0, 200) : banReason);
    }

    static AltRecord read(DataInput in) throws IOException {
        AltRecord r = new AltRecord(new UUID(in.readLong(), in.readLong()));
        r.name = in.readUTF();
        r.firstMillis = in.readLong();
        r.lastMillis = in.readLong();
        for (int i = 0; i < ADDRESSES; i++) {
            r.ips[i] = in.readLong();
            r.subnets[i] = in.readLong();
        }
        String brand = in.readUTF();
        r.brand = "\0".equals(brand) ? null : brand;
        r.modsHash = in.readInt();
        r.protocol = in.readInt();
        String locale = in.readUTF();
        r.locale = "\0".equals(locale) ? null : locale;
        r.viewDistance = in.readByte();
        r.chat = in.readByte();
        r.skin = in.readShort();
        r.step = in.readFloat();
        r.pingMillis = in.readInt();
        r.bannedMillis = in.readLong();
        r.banReason = in.readUTF();
        return r;
    }
}
