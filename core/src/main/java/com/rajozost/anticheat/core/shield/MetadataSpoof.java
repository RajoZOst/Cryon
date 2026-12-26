package com.rajozost.anticheat.core.shield;

/**
 * Which entity metadata (data watcher) entries of another player are replaced, and with what. 1.8 indices for an
 * {@code EntityPlayer} (client reference: {@code EntityLivingBase.entityInit}, {@code EntityPlayer.entityInit}):
 * 6 health (float), 7 potion particle color (int), 8 potion ambient (byte), 17 absorption (float). Index 0 (flags,
 * including the invisibility bit) and everything else pass through.
 */
public final class MetadataSpoof {

    public static final int HEALTH = 6;
    public static final int POTION_COLOR = 7;
    public static final int POTION_AMBIENT = 8;
    public static final int ABSORPTION = 17;

    /**
     * Health every other player appears to have. Positive (a client that sees health at or below 0 plays the death
     * animation) and the vanilla maximum, so the client never sees a value it could not have seen anyway.
     */
    public static final float FAKE_HEALTH = 20.0F;

    /** {@link #entry}: the entry is left out of the packet. */
    public static final Object OMIT = new Object();

    private MetadataSpoof() {
    }

    /**
     * What a viewer is sent at {@code index} of another player: {@link #replacement}, or {@link #OMIT} if an option
     * hides this entry and the client holds that value already. The server sends an entry each time the real value
     * changes, so the same fake one again and again would still tell every heart that heals and every hit.
     */
    public static Object entry(int index, Object value, ShieldSettings settings, ShownPlayer shown) {
        Object sent = replacement(index, value, settings);
        if (hides(index, settings) && shown.holds(index, sent)) {
            return OMIT;
        }
        shown.sent(index, sent);
        return sent;
    }

    private static boolean hides(int index, ShieldSettings settings) {
        switch (index) {
            case HEALTH:
            case ABSORPTION:
                return settings.health();
            case POTION_COLOR:
            case POTION_AMBIENT:
                return settings.effects();
            default:
                return false;
        }
    }

    /**
     * The value to send instead of {@code value} at {@code index}, or {@code value} itself (same reference) when it
     * passes through. Values of an unexpected type always pass through.
     */
    public static Object replacement(int index, Object value, ShieldSettings settings) {
        switch (index) {
            case HEALTH:
                // A dead player keeps its real (non-positive) health so the death animation still plays.
                if (settings.health() && value instanceof Float && (Float) value > 0.0F
                        && (Float) value != FAKE_HEALTH) {
                    return FAKE_HEALTH;
                }
                return value;
            case ABSORPTION:
                return settings.health() && value instanceof Float && (Float) value != 0.0F ? (Object) 0.0F : value;
            case POTION_COLOR:
                return settings.effects() && value instanceof Integer && (Integer) value != 0 ? (Object) 0 : value;
            case POTION_AMBIENT:
                return settings.effects() && value instanceof Byte && (Byte) value != 0 ? (Object) (byte) 0 : value;
            default:
                return value;
        }
    }
}
