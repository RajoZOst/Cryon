package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ShownPlayerTest {

    private static final ShieldSettings ON = ShieldSettings.defaults();
    private static final ShieldSettings OFF = ShieldSettings.defaults().with(ShieldOption.HEALTH, false)
            .with(ShieldOption.EFFECTS, false);

    private final PlayerEntities players = new PlayerEntities();

    private ShownPlayer spawned() {
        players.spawned(7);
        return players.shown(7);
    }

    private static Object send(int index, Object value, ShieldSettings settings, ShownPlayer shown) {
        return MetadataSpoof.entry(index, value, settings, shown);
    }

    /** Regeneration heals half a heart at a time: the client is told nothing at all. */
    @Test
    void aHealthThatChangesIsSentOnce() {
        ShownPlayer shown = spawned();
        assertEquals(20.0F, send(6, 3.0F, ON, shown), "the spawn");
        for (float health = 4.0F; health <= 20.0F; health += 1.0F) {
            assertSame(MetadataSpoof.OMIT, send(6, health, ON, shown), "health " + health);
        }
        assertEquals(0.0F, send(17, 4.0F, ON, shown));
        assertSame(MetadataSpoof.OMIT, send(17, 0.0F, ON, shown), "the absorption is used up");
        assertEquals(0, send(7, 0x7CAFC6, ON, shown));
        assertSame(MetadataSpoof.OMIT, send(7, 0, ON, shown), "the effect ends");
        assertEquals((byte) 0, send(8, (byte) 1, ON, shown));
        assertSame(MetadataSpoof.OMIT, send(8, (byte) 0, ON, shown));
    }

    @Test
    void aDeathAndTheLifeAfterItAreSent() {
        ShownPlayer shown = spawned();
        send(6, 20.0F, ON, shown);
        assertEquals(0.0F, send(6, 0.0F, ON, shown));
        assertSame(MetadataSpoof.OMIT, send(6, 0.0F, ON, shown));
        assertEquals(20.0F, send(6, 12.0F, ON, shown), "a plugin revives the player");
        assertSame(MetadataSpoof.OMIT, send(6, 13.0F, ON, shown));
        // Entity status 3: the client sets the health to 0 itself, without an entry.
        shown.died();
        assertEquals(20.0F, send(6, 13.0F, ON, shown));
    }

    @Test
    void aNewEntityStartsAfresh() {
        ShownPlayer shown = spawned();
        send(6, 20.0F, ON, shown);
        ShownPlayer next = spawned();
        assertNotSame(shown, next);
        assertEquals(20.0F, send(6, 5.0F, ON, next));
        players.destroyed(7);
        assertNull(players.shown(7));
        assertNotNull(spawned());
        players.clear();
        assertNull(players.shown(7));
    }

    /** With an option off every entry goes out, and the values the client then holds count when it is switched on. */
    @Test
    void optionsSwitchedWhileTheClientPlays() {
        ShownPlayer shown = spawned();
        assertEquals(12.0F, send(6, 12.0F, OFF, shown));
        assertEquals(12.0F, send(6, 12.0F, OFF, shown), "nothing is left out");
        assertEquals(20.0F, send(6, 12.0F, ON, shown));
        assertSame(MetadataSpoof.OMIT, send(6, 11.0F, ON, shown));
        assertEquals(11.0F, send(6, 11.0F, OFF, shown));
        assertEquals(20.0F, send(6, 10.0F, ON, shown));
    }

    @Test
    void otherEntriesAreAlwaysSent() {
        ShownPlayer shown = spawned();
        Byte flags = (byte) 0x02;
        Integer wrongType = 5;
        for (int i = 0; i < 2; i++) {
            assertSame(flags, send(0, flags, ON, shown));
            assertSame(wrongType, send(6, wrongType, ON, shown));
        }
    }
}
