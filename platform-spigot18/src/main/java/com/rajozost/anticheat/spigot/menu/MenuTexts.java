package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.Punisher;

/** What each Anti-ESP switch is called and does, and a rule's text with how 1.9+ clients are judged. */
final class MenuTexts {

    static String ruleText(CheckType type) {
        String via = viaText(type.family());
        return type.text() + (via == null ? "" : " " + via);
    }

    /**
     * How a 1.9+ client (ViaVersion) is judged by this family: its version branch (CheckRegistry.attach, the
     * non-fullChecks branch, and Punisher.viaFlagOnly); null when only 1.8.9 and 1.7 clients are.
     */
    static String viaText(String family) {
        if (family.equals("Reach") || family.equals("Hitbox")) {
            return "1.9+ clients: judged with their version's reach and hitboxes.";
        }
        return Punisher.viaFlagOnly(family)
                ? "1.9+ clients: judged with their version's rules (flag only, no setback, hit cancel or ban)." : null;
    }

    static String shieldName(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Health";
            case EFFECTS:
                return "Effects";
            case EQUIPMENT:
                return "Equipment";
            case NAMES:
                return "Names";
            default:
                return option.key();
        }
    }

    static String shieldText(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Fake health and absorption for other players.";
            case EFFECTS:
                return "Hide other players' potion effects.";
            case EQUIPMENT:
                return "Strip durability, amount and enchants from others' equipment (the glint stays).";
            case NAMES:
                return "Nametags and Teams modules see one shared fake name on everyone.";
            default:
                return option.description() + ".";
        }
    }

    private MenuTexts() {
    }
}
