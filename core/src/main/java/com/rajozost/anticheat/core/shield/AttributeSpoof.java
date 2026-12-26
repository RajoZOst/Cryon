package com.rajozost.anticheat.core.shield;

/**
 * Which attributes of another player ({@code S20 UpdateAttributes}) a viewer is not sent. A 1.8 server sends two for a
 * player, and a client uses neither of them for someone else (it draws no health and does not move the player itself):
 * <ul>
 *   <li>the maximum health, which shows a Health Boost and turns any number into a share: with {@code health};</li>
 *   <li>the movement speed, whose modifiers name Speed and Slowness and their level: with {@code effects}. Sprinting is
 *       in it as well, and in the flags every client gets.</li>
 * </ul>
 * They are left out, not replaced: a packet that came with an effect would tell that there was one.
 */
public final class AttributeSpoof {

    private static final String MAX_HEALTH = "maxhealth";
    private static final String MOVEMENT_SPEED = "movementspeed";

    private AttributeSpoof() {
    }

    /** Whether the attribute of this name is not sent. {@code generic.maxHealth}, {@code minecraft:max_health}, ... */
    public static boolean hidden(String key, ShieldSettings settings) {
        return settings.health() && named(key, MAX_HEALTH) || settings.effects() && named(key, MOVEMENT_SPEED);
    }

    /** Whether {@code key} ends in {@code name} (lower case), whatever its case and underscores. No allocation. */
    private static boolean named(String key, String name) {
        if (key == null) {
            return false;
        }
        int k = key.length() - 1;
        for (int n = name.length() - 1; n >= 0; n--, k--) {
            while (k >= 0 && key.charAt(k) == '_') {
                k--;
            }
            if (k < 0 || Character.toLowerCase(key.charAt(k)) != name.charAt(n)) {
                return false;
            }
        }
        return k < 0 || !Character.isLetterOrDigit(key.charAt(k));
    }
}
