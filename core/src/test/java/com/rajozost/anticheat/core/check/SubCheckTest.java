package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubCheckTest {

    private static final CheckSettings S = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);

    @Test
    void nanWeightCountsAsAFullFailureAndNeverDisablesTheCheck() {
        List<Violation> seen = new ArrayList<>();
        SubCheck c = new SubCheck(CheckType.REACH_A);
        UUID id = UUID.randomUUID();
        c.fail(id, "p", 0L, S, seen::add, Double.NaN, "0/0 magnitude");
        assertEquals(2.0D, c.buffer());
        c.failWeighted(id, "p", 0L, S, seen::add, Double.NaN, 1.0D, "0/0 weight");
        assertEquals(4.0D, c.buffer());
        assertTrue(seen.get(1).confirmed);
        c.pass(S);
        assertEquals(3.5D, c.buffer());
        assertTrue(c.failQuietly(S, Double.NaN));
        assertEquals(5.0D, c.buffer(), "capped at 2 * threshold");
    }

    @Test
    void weightCapAndConfirmation() {
        List<Violation> seen = new ArrayList<>();
        SubCheck c = new SubCheck(CheckType.REACH_A);
        UUID id = UUID.randomUUID();
        c.fail(id, "p", 0L, S, seen::add, 0.125D, "half weight");
        assertEquals(1.5D, c.buffer());
        assertFalse(seen.get(0).confirmed);
        c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        assertEquals(3.5D, c.buffer());
        assertTrue(seen.get(1).confirmed);
        for (int i = 0; i < 5; i++) {
            c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        }
        assertEquals(5.0D, c.buffer(), "capped at 2 * threshold");
        assertEquals(7L, c.failures());
        assertEquals(6, c.violations());
        assertEquals(7, seen.get(6).count);
        for (int i = 0; i < 20; i++) {
            c.pass(S);
        }
        assertEquals(0.0D, c.buffer());
    }

    @Test
    void manyPassesAtOnce() {
        UUID id = UUID.randomUUID();
        CheckSettings small = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);
        SubCheck bulk = new SubCheck(CheckType.TIMER_A);
        SubCheck single = new SubCheck(CheckType.TIMER_A);
        bulk.failWeighted(id, "p", 0L, small, v -> { }, 2.0D, 1.0D, "x");
        single.failWeighted(id, "p", 0L, small, v -> { }, 2.0D, 1.0D, "x");
        bulk.pass(small, 300L);
        for (int i = 0; i < 300; i++) {
            single.pass(small);
        }
        assertEquals(1.4D, bulk.buffer(), 1e-9);
        assertEquals(single.buffer(), bulk.buffer(), 1e-9, "the same as one pass at a time");
        bulk.pass(small, 0L);
        bulk.pass(small, -5L);
        assertEquals(1.4D, bulk.buffer(), 1e-9, "no events, no decay");
        bulk.pass(small, Long.MAX_VALUE);
        assertEquals(0.0D, bulk.buffer(), "never below 0");

        CheckSettings none = new CheckSettings(true, true, 2.5D, 0.0D, 0.0D);
        SubCheck kept = new SubCheck(CheckType.TIMER_A);
        kept.failWeighted(id, "p", 0L, none, v -> { }, 2.0D, 1.0D, "x");
        kept.pass(none, Long.MAX_VALUE);
        assertEquals(2.0D, kept.buffer(), "decay 0 keeps the buffer, in one step");
    }

    /** Fails every tick. */
    private static final class EveryTick extends CheckFamily implements PlayerContext.TickListener {
        EveryTick(ViolationSink sink) {
            super(CheckConfig::defaults, sink, CheckType.BADPACKETS_L);
        }

        @Override
        public void onClientTick(PlayerContext player, long nanos) {
            sub(CheckType.BADPACKETS_L).fail(player, 1.0D, "x");
        }
    }

    /**
     * A proxy names the version after the join: what a 1.9+ client failed as a 1.8 one until then confirms nothing
     * later. A 1.7 client's failures were judged and count on.
     */
    @Test
    void aReleaseNamedAfterTheFirstPacketsStartsFromAnEmptyBuffer() {
        List<Violation> seen = new ArrayList<>();
        EveryTick family = new EveryTick(seen::add);
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "p");
        player.addListeners(family);
        for (int i = 0; i < 5; i++) {
            player.clientFlying(i * 50_000_000L, true, i, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
        }
        double full = family.buffer(CheckType.BADPACKETS_L);
        assertTrue(seen.get(4).confirmed);
        player.clientVersion(210_000_000L, 5);
        assertEquals(full, family.buffer(CheckType.BADPACKETS_L));
        player.clientVersion(220_000_000L, 340);
        assertEquals(0.0D, family.buffer(CheckType.BADPACKETS_L));
        player.clientFlying(250_000_000L, true, 5.0D, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
        assertFalse(seen.get(5).confirmed, seen.get(5).toString());
        assertEquals(2.0D, family.buffer(CheckType.BADPACKETS_L));
    }
}
