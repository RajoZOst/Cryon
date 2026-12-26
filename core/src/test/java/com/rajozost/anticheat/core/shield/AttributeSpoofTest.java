package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttributeSpoofTest {

    private static final ShieldSettings NONE = ShieldSettings.defaults().with(ShieldOption.HEALTH, false)
            .with(ShieldOption.EFFECTS, false);

    /** Health Boost is in the maximum health, Speed and Slowness are modifiers of the movement speed. */
    @Test
    void whatNamesAnEffectIsNotSent() {
        ShieldSettings on = ShieldSettings.defaults();
        assertTrue(AttributeSpoof.hidden("generic.maxHealth", on));
        assertTrue(AttributeSpoof.hidden("generic.movementSpeed", on));
    }

    @Test
    void eachWithItsOwnOption() {
        ShieldSettings health = NONE.with(ShieldOption.HEALTH, true);
        assertTrue(AttributeSpoof.hidden("generic.maxHealth", health));
        assertFalse(AttributeSpoof.hidden("generic.movementSpeed", health));
        ShieldSettings effects = NONE.with(ShieldOption.EFFECTS, true);
        assertFalse(AttributeSpoof.hidden("generic.maxHealth", effects));
        assertTrue(AttributeSpoof.hidden("generic.movementSpeed", effects));
        assertFalse(AttributeSpoof.hidden("generic.maxHealth", NONE));
        assertFalse(AttributeSpoof.hidden("generic.movementSpeed", NONE));
    }

    /** PacketEvents names an attribute as newer versions do. */
    @Test
    void everySpellingOfTheName() {
        ShieldSettings on = ShieldSettings.defaults();
        for (String key : new String[]{"maxHealth", "max_health", "generic.max_health", "minecraft:generic.max_health",
                "minecraft:max_health", "movementSpeed", "movement_speed", "minecraft:generic.movement_speed"}) {
            assertTrue(AttributeSpoof.hidden(key, on), key);
        }
    }

    @Test
    void otherAttributesAreSent() {
        ShieldSettings on = ShieldSettings.defaults();
        for (String key : new String[]{null, "", "_", "health", "speed", "generic.attackDamage",
                "generic.knockbackResistance", "generic.followRange", "horse.jumpStrength", "generic.attackSpeed",
                "generic.maxHealthBonus", "generic.flyingMovementSpeed"}) {
            assertFalse(AttributeSpoof.hidden(key, on), key);
        }
    }
}
