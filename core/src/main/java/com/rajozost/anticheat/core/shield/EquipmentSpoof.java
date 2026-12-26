package com.rajozost.anticheat.core.shield;

/**
 * How another player's armor and held item are stripped (1.8 item NBT). The item type always stays, so armor models,
 * bow, block and eat animations still work. Everything an ESP or ArmorHUD reads (durability, enchantments, custom
 * names, lore, attributes, book authors) goes; only tags that change how the item looks are kept. Enchanted gear keeps
 * its glint through an empty {@code ench} list, so the enchantments themselves are never sent.
 */
public final class EquipmentSpoof {

    public static final String DISPLAY = "display";
    public static final String ENCH = "ench";

    private EquipmentSpoof() {
    }

    /**
     * The damage value to send. Items with durability (tools, weapons, armor: {@code maxDamage > 0}) are sent
     * undamaged. For every other item the damage value is its variant (wool color, potion type, golden apple, skull
     * type) and is kept, because the client needs it to render the item.
     */
    public static int damage(int maxDamage, int damage) {
        return maxDamage > 0 ? 0 : damage;
    }

    /**
     * One of everything: the client draws no number on what another player holds or wears, so how many pearls, golden
     * apples or soups are left only shows to a client that reads the packet.
     */
    public static int amount(int amount) {
        return Math.min(amount, 1);
    }

    /**
     * Root tags kept: {@code SkullOwner} (the skin of a worn head) and {@code BlockEntityTag} (banner patterns).
     * {@code display} is handled by {@link #keepDisplayTag}; enchantments are handled by {@link #glint}.
     */
    public static boolean keepRootTag(String name) {
        return "SkullOwner".equals(name) || "BlockEntityTag".equals(name);
    }

    /**
     * Whether to send an empty {@code ench} list. The 1.8.9 client draws the glint when the tag holds a list under
     * {@code ench} ({@code isItemEnchanted}), whatever it contains, so an empty list shows the glint a vanilla
     * player sees without naming any enchantment or level. Only "enchanted or not" leaks.
     */
    public static boolean glint(boolean hasEnchList) {
        return hasEnchList;
    }

    /** Inside {@code display}, only {@code color} (dyed leather armor, so team colors still show) is kept. */
    public static boolean keepDisplayTag(String name) {
        return "color".equals(name);
    }
}
