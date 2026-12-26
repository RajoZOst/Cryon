package com.rajozost.anticheat.core.alt;

import java.util.Locale;

/**
 * How alike two accounts are: points for every trait they share, weighted by how rare it is, minus points for traits
 * that clearly differ. No allocation; O(1) per pair.
 *
 * <ul>
 *   <li>Network: an address hash in common is the strongest trait (a shared home, or the same person); a /24 network
 *       in common (dynamic addresses, the same provider's pool) much weaker.</li>
 *   <li>Mouse step (sensitivity): the slider is continuous, so two accounts with the same non-default step within
 *       {@value #STEP_TOLERANCE} (relative) almost always share a mouse setting. The default (100 %) counts little.
 *       A clearly different step costs points: one person rarely changes sensitivity between accounts.</li>
 *   <li>Client: brand (vanilla counts little), the exact Forge mod list (one that many accounts have, such as Forge
 *       alone, counts little without the same mouse step), a protocol other than 1.8.</li>
 *   <li>Settings ({@code C15}): locale (en_us counts little; a different one costs points), view distance, skin
 *       parts, chat settings.</li>
 *   <li>Ping: the same median round trip within a few ms (same home, same route).</li>
 * </ul>
 *
 * <p>A trait that differs takes back what other traits gave, never what a shared address did: sensitivity and language
 * are changed in the options screen in a few seconds. It is named with the match instead ({@link #reasons}).
 */
public final class AltMatcher {

    public static final int IP = 1;
    public static final int SUBNET = 1 << 1;
    public static final int SENSITIVITY = 1 << 2;
    public static final int BRAND = 1 << 3;
    public static final int MODS = 1 << 4;
    public static final int LOCALE = 1 << 5;
    public static final int VIEW = 1 << 6;
    public static final int SKIN = 1 << 7;
    public static final int CHAT = 1 << 8;
    public static final int PROTOCOL = 1 << 9;
    public static final int PING = 1 << 10;
    /** These two differ. */
    public static final int OTHER_SENSITIVITY = 1 << 11;
    public static final int OTHER_LOCALE = 1 << 12;

    static final int W_IP = 60;
    static final int W_SUBNET = 20;
    static final int W_STEP = 25;
    static final int W_STEP_DEFAULT = 6;
    static final int W_STEP_DIFF = -20;
    static final int W_BRAND = 8;
    static final int W_BRAND_VANILLA = 1;
    static final int W_MODS = 15;
    static final int W_MODS_COMMON = 2;
    static final int W_LOCALE = 8;
    static final int W_LOCALE_COMMON = 2;
    static final int W_LOCALE_DIFF = -10;
    static final int W_VIEW = 3;
    static final int W_SKIN = 4;
    static final int W_SKIN_ALL = 1;
    static final int W_CHAT = 3;
    static final int W_PROTOCOL = 4;
    static final int W_PING = 6;
    static final int W_PING_NEAR = 3;

    /** Relative difference within which two mouse steps are the same sensitivity. */
    static final double STEP_TOLERANCE = 0.003D;
    /** Relative difference beyond which two steps are a different sensitivity (between: neither). */
    static final double STEP_DIFFERENT = 0.02D;
    /** The step of the default sensitivity (100 %): {@code 0.15 * 0.5^3 * 8}. */
    static final double DEFAULT_STEP = 0.15D;
    private static final int ALL_SKIN = 0x7F;
    /** Chat shown, colours on: the default. */
    private static final int DEFAULT_CHAT = 1;

    private AltMatcher() {
    }

    /** What so many accounts have in common that it says little about two of them. */
    public interface Common {
        /** An address or network hash: a proxy, a school, a provider's NAT. It does not count at all. */
        boolean crowded(long hash);

        /** A Forge mod list ({@link AltRecord#modsHash}). */
        boolean mods(int hash);
    }

    private static final Common NOTHING = new Common() {
        @Override
        public boolean crowded(long hash) {
            return false;
        }

        @Override
        public boolean mods(int hash) {
            return false;
        }
    };

    /** {@link #compare(AltRecord, AltRecord, Common)} with nothing in common with too many accounts. */
    public static long compare(AltRecord a, AltRecord b) {
        return compare(a, b, NOTHING);
    }

    /** Points for {@code a} against {@code b}, with the traits in {@link #reasons}: {@code score | mask << 32}. */
    public static long compare(AltRecord a, AltRecord b, Common common) {
        int address = 0;
        int score = 0;
        int mask = 0;
        boolean sameMouse = false;
        if (shares(a.ips, b.ips, common)) {
            address = W_IP;
            mask |= IP;
        } else if (shares(a.subnets, b.subnets, common)) {
            address = W_SUBNET;
            mask |= SUBNET;
        }
        if (a.step > 0.0F && b.step > 0.0F) {
            double diff = Math.abs(a.step - b.step) / Math.max(a.step, b.step);
            if (diff <= STEP_TOLERANCE) {
                boolean untouched = Math.abs(a.step - DEFAULT_STEP) / DEFAULT_STEP <= STEP_TOLERANCE;
                score += untouched ? W_STEP_DEFAULT : W_STEP;
                sameMouse = !untouched;
                mask |= SENSITIVITY;
            } else if (diff > STEP_DIFFERENT) {
                score += W_STEP_DIFF;
                mask |= OTHER_SENSITIVITY;
            }
        }
        if (a.brand != null && a.brand.equals(b.brand)) {
            score += "vanilla".equals(a.brand) ? W_BRAND_VANILLA : W_BRAND;
            mask |= BRAND;
        }
        if (a.modsHash != 0 && a.modsHash == b.modsHash) {
            score += sameMouse || !common.mods(a.modsHash) ? W_MODS : W_MODS_COMMON;
            mask |= MODS;
        }
        if (a.protocol != 0 && a.protocol == b.protocol && a.protocol != 47) {
            score += W_PROTOCOL;
            mask |= PROTOCOL;
        }
        if (a.locale != null && b.locale != null) {
            if (a.locale.equals(b.locale)) {
                score += "en_us".equals(a.locale) || "en_gb".equals(a.locale) ? W_LOCALE_COMMON : W_LOCALE;
                mask |= LOCALE;
            } else {
                score += W_LOCALE_DIFF;
                mask |= OTHER_LOCALE;
            }
        }
        if (a.viewDistance >= 0 && a.viewDistance == b.viewDistance) {
            score += W_VIEW;
            mask |= VIEW;
        }
        if (a.skin >= 0 && a.skin == b.skin) {
            score += a.skin == ALL_SKIN ? W_SKIN_ALL : W_SKIN;
            mask |= SKIN;
        }
        if (a.chat >= 0 && a.chat == b.chat && a.chat != DEFAULT_CHAT) {
            score += W_CHAT;
            mask |= CHAT;
        }
        if (a.pingMillis >= 0 && b.pingMillis >= 0) {
            int d = Math.abs(a.pingMillis - b.pingMillis);
            if (d <= 5) {
                score += W_PING;
                mask |= PING;
            } else if (d <= 15) {
                score += W_PING_NEAR;
                mask |= PING;
            }
        }
        return (address + Math.max(0, score)) | ((long) mask << 32);
    }

    public static int score(long compared) {
        return (int) compared;
    }

    public static int mask(long compared) {
        return (int) (compared >>> 32);
    }

    private static boolean shares(long[] a, long[] b, Common common) {
        for (long x : a) {
            if (x == 0L) {
                continue;
            }
            for (long y : b) {
                if (x == y && !common.crowded(x)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The shared traits for staff, e.g. {@code same IP, sensitivity 87%, other language}; {@code a}'s values. What
     * differs is named last.
     */
    public static String reasons(int mask, AltRecord a) {
        StringBuilder b = new StringBuilder();
        if ((mask & IP) != 0) {
            add(b, "same IP");
        }
        if ((mask & SUBNET) != 0) {
            add(b, "same subnet");
        }
        if ((mask & SENSITIVITY) != 0) {
            add(b, String.format(Locale.ROOT, "sensitivity %.0f%%", AltRecord.sensitivityPercent(a.step)));
        }
        if ((mask & BRAND) != 0) {
            add(b, "client " + a.brand);
        }
        if ((mask & MODS) != 0) {
            add(b, "same mods");
        }
        if ((mask & PROTOCOL) != 0) {
            add(b, "protocol " + a.protocol);
        }
        if ((mask & LOCALE) != 0) {
            add(b, "language " + a.locale);
        }
        if ((mask & VIEW) != 0) {
            add(b, "view " + a.viewDistance);
        }
        if ((mask & SKIN) != 0) {
            add(b, "skin parts");
        }
        if ((mask & CHAT) != 0) {
            add(b, "chat settings");
        }
        if ((mask & PING) != 0) {
            add(b, "ping ~" + a.pingMillis + "ms");
        }
        if ((mask & OTHER_SENSITIVITY) != 0) {
            add(b, "other sensitivity");
        }
        if ((mask & OTHER_LOCALE) != 0) {
            add(b, "other language");
        }
        return b.toString();
    }

    private static void add(StringBuilder b, String s) {
        if (b.length() > 0) {
            b.append(", ");
        }
        b.append(s);
    }
}
