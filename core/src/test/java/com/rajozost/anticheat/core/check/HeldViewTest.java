package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** BacktrackE on a held view: what one stall gives, what several holds give, and hits after the client caught up. */
class HeldViewTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> violations = new ArrayList<>();
    private final List<AttackResult> results = new ArrayList<>();
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, violations::add);
    private final ArrayDeque<Short> held = new ArrayDeque<>();
    private short nextTx = -1;
    private long now;

    HeldViewTest() {
        ctx.addAttackListener(checks);
        ctx.addAttackListener((p, a) -> {
            AttackResult copy = new AttackResult();
            copy.copyFrom(a);
            results.add(copy);
        });
        ctx.serverJoinGame(0, 1);
        // A calm minute: a line that never held an answer.
        for (; now < 60_000; now += 50) {
            tick(0, false);
        }
        // 2 blocks ahead of a client that stands still and looks at it.
        ctx.serverSpawnPlayer(now * MS, 7, 2 * 32, 64 * 32, 0);
        ticks(20, 0, false);
    }

    /** A server tick (the target moves {@code dx}/32), its answer 20 ms later unless held, and a client tick. */
    private void tick(int dx, boolean hold) {
        short id = nextTx--;
        ctx.serverTransaction(now * MS, 0, id, false);
        if (dx != 0) {
            ctx.serverEntityRelativeMove(now * MS, 7, dx, 0, 0, true);
        }
        if (hold) {
            held.add(id);
        } else {
            answerHeld(now + 20);
            ctx.clientTransaction((now + 20) * MS, 0, id, true);
        }
        ctx.clientFlying((now + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
    }

    private void ticks(int n, int dx, boolean hold) {
        for (int i = 0; i < n; i++, now += 50) {
            tick(dx, hold);
        }
    }

    private void answerHeld(long ms) {
        while (!held.isEmpty()) {
            ctx.clientTransaction(ms * MS, 0, held.poll(), true);
        }
    }

    private void attack() {
        ctx.clientSwing((now - 24) * MS);
        ctx.clientAttack((now - 24) * MS, 7);
        ctx.clientFlying((now - 23) * MS, true, 0, 64, 0, true, -90F, 0F, true);
    }

    /** The target walks from 2 to 5 blocks while the client answers nothing, is hit, and comes back. */
    private void holdAndHit(int hits) {
        ticks(8, 12, true);
        for (int i = 0; i < hits; i++) {
            attack();
            ticks(1, 0, true);
        }
        ticks(8, -12, false);
        ticks(12, 0, false);
    }

    @Test
    void oneStallIsNotReportedHoweverManyHitsItGives() {
        holdAndHit(5);
        assertEquals(5, results.size());
        for (AttackResult a : results) {
            assertEquals(HitValidator.BACKTRACK, HitValidator.verdict(CheckConfig.defaults(), a), "still refused");
            assertTrue(a.answersHeld);
        }
        assertEquals(1, checks.failures(CheckType.BACKTRACK_E));
        assertTrue(checks.buffer(CheckType.BACKTRACK_E) > 0);
        assertEquals(new ArrayList<>(), violations);
    }

    /** A Backtrack holds in hit after hit: some eight in a row without a clean hit between them. */
    @Test
    void holdsOneAfterTheOtherAreReported() {
        int holds = 0;
        while (violations.isEmpty() && holds < 20) {
            holdAndHit(1);
            holds++;
        }
        assertTrue(holds >= 6 && holds <= 10, holds + " holds");
        assertEquals(1, violations.size());
        assertEquals(CheckType.BACKTRACK_E, violations.get(0).check);
        assertEquals(1, checks.violations(CheckType.BACKTRACK_E));
        assertEquals(0, checks.quietConfirmations(CheckType.BACKTRACK_E));
    }

    /** A lost segment every 10 s of a fight, for ten minutes. */
    @Test
    void stallsNowAndThenAreNotReported() {
        for (int i = 0; i < 60; i++) {
            holdAndHit(3);
            for (int k = 0; k < 20; k++) {
                attack();
                ticks(8, 0, false);
            }
        }
        assertEquals(60, checks.failures(CheckType.BACKTRACK_E));
        assertEquals(new ArrayList<>(), violations);
    }

    /**
     * A Backtrack that holds often and seldom hits with it (LiquidBounce's Smart with a chance): a hold every 2.2 s, a hit
     * on every fifth. Such hits tell nothing until the holds are more than the line's; then they count in full.
     */
    @Test
    void rareHitsOfAClientThatHoldsOftenAreReported() {
        int holds = 0;
        while (violations.isEmpty() && holds < 40) {
            if (++holds % 5 == 0) {
                holdAndHit(3);
            } else {
                ticks(8, 0, true);
                ticks(20, 0, false);
            }
            for (int k = 0; k < 2; k++) {
                attack();
                ticks(8, 0, false);
            }
        }
        assertTrue(holds >= 12 && holds <= 20, holds + " holds");
        assertEquals(holds / 5, checks.failures(CheckType.BACKTRACK_E));
        assertEquals(1, checks.violations(CheckType.BACKTRACK_E));
    }

    /** Holds as often while calm: the line is bad, and stays quiet however long it fights. */
    @Test
    void aLineThatHoldsWhileCalmTooIsNotReported() {
        for (int i = 0; i < 40; i++) {
            ticks(8, 0, true);
            ticks(20, 0, false);
        }
        for (int i = 0; i < 40; i++) {
            holdAndHit(1);
        }
        assertFalse(results.get(results.size() - 1).heldOften);
    }

    /** Every packet 400 ms late through a fight with a target that steps in and out: the client never catches up. */
    @Test
    void oneHoldThroughAFightIsReported() {
        ticks(8, 12, true);
        for (int i = 0; i < 64; i++) {
            attack();
            ctx.clientTransaction((now - 20) * MS, 0, held.poll(), true);
            ticks(1, i % 16 < 8 ? -12 : 12, true);
        }
        assertTrue(checks.violations(CheckType.BACKTRACK_E) >= 1);
    }

    /**
     * Everything is answered right before the hit, which is still aimed at the old view: as after a lost segment, so it is
     * neither refused nor reported before the holds are more than the line's.
     */
    @Test
    void hitsRightAfterTheClientCaughtUpAddUp() {
        for (int i = 1; i <= 14; i++) {
            ticks(8, 12, true);
            answerHeld(now - 25);
            attack();
            AttackResult a = results.get(results.size() - 1);
            assertFalse(a.answersHeld, "answered before the hit");
            assertEquals(a.heldOften ? HitValidator.BACKTRACK : HitValidator.ALLOW,
                    HitValidator.verdict(CheckConfig.defaults(), a));
            assertEquals(i, checks.failures(CheckType.BACKTRACK_E));
            if (i <= 5) {
                assertFalse(a.heldOften, "after " + i + " hits");
                assertEquals(new ArrayList<>(), violations, "after " + i + " hits");
            }
            ticks(8, -12, false);
            ticks(12, 0, false);
        }
        assertTrue(results.get(results.size() - 1).heldOften);
        assertTrue(checks.violations(CheckType.BACKTRACK_E) >= 3);
    }

    /** Wi-Fi that pauses for 100-400 ms every 5 or 10 s, in fights and out of them. */
    @Test
    void wifiPausesAreNotReported() {
        for (double perSecond : new double[]{0.1, 0.2}) {
            assertEquals(0, flags(CheckType.BACKTRACK_E, 60, c -> {
                c.down.baseMs = c.up.baseMs = 20;
                c.down.jitterMs = c.up.jitterMs = 10;
                c.down.burstsPerSecond = perSecond;
            }), perSecond + " pauses per second");
        }
    }

    private static int flags(CheckType type, Consumer<NetworkSimulation.Config> tweak) {
        return flags(type, 3, tweak);
    }

    private static int flags(CheckType type, int seeds, Consumer<NetworkSimulation.Config> tweak) {
        int caught = 0;
        for (long seed = 1; seed <= seeds; seed++) {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = seed * 7919L;
            c.movingTarget = true;
            c.postTransaction = true;
            c.durationMs = 120_000;
            tweak.accept(c);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
            ctx.addAttackListener(checks);
            new NetworkSimulation(c, ctx).run();
            caught += checks.violations(type) > 0 ? 1 : 0;
        }
        return caught;
    }

    @Test
    void catchingUpRightBeforeEveryHitIsCaught() {
        for (double line : new double[]{20, 80}) {
            assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
                c.down.baseMs = c.up.baseMs = line / 2;
                c.cheat = NetworkSimulation.Cheat.FLUSH_ON_HIT;
                c.cheatMs = 150;
            }), line + " ms");
        }
    }

    /** Long holds by chance after one hit in eight: 4-6 hits a minute on a held view. */
    @Test
    void longHoldsByChanceAreCaught() {
        assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
            c.cheat = NetworkSimulation.Cheat.SMART_BACKTRACK;
            c.cheatMs = c.cheatMinMs = 500;
            c.cheatChance = 0.17D;
            c.durationMs = 180_000;
            c.fights = new long[][]{{20_000, 80_000}, {90_000, 170_000}};
        }));
    }

    /** The line cut both ways for up to 200 ms every 1.5 s: each hit would be dated back into its hold. */
    @Test
    void lagSwitchIsCaught() {
        assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
            c.cheat = NetworkSimulation.Cheat.BLINK;
            c.cheatMs = 200;
            c.cheatMinMs = 125;
            c.blinkEveryMs = 1500;
            c.blinkHoldsKeepAlives = c.blinkHoldsIncoming = c.blinkInFights = true;
        }));
    }

    @Test
    void lossyLinesAreNotCaught() {
        for (double line : new double[]{20, 80, 160}) {
            for (int fps : new int[]{20, 40, 60, 144}) {
                assertEquals(0, flags(CheckType.BACKTRACK_E, c -> {
                    c.fps = fps;
                    c.down.baseMs = c.up.baseMs = line / 2;
                    c.down.jitterMs = c.up.jitterMs = 15;
                    c.down.loss = c.up.loss = 0.002;
                }), line + " ms, " + fps + " fps");
            }
        }
    }

    /** A 1.9-1.21.1 player who walks about, stands still for 30 % of the time and fights every other half minute. */
    private static void skippingIdleTicks(NetworkSimulation.Config c, int protocol, double line) {
        c.protocol = protocol;
        c.stepping = true;
        c.idleShare = 0.3D;
        c.fightIdleShare = 0.1D;
        c.durationMs = 180_000;
        c.fights = new long[][]{{20_000, 50_000}, {80_000, 110_000}, {140_000, 170_000}};
        c.down.baseMs = c.up.baseMs = line / 2;
        c.down.jitterMs = c.up.jitterMs = 5;
    }

    /**
     * A client that sends no packet in an idle tick has no clock of its ticks, but its holds count as anyone's: each one
     * is a new one, and no more than the line's when it holds as often in calm, also where only the answers of a player
     * who stands still show it.
     */
    @Test
    void badLinesOfAClientThatSkipsIdleTicksAreNotReported() {
        for (int protocol : new int[]{340, 767}) {
            for (double line : new double[]{20, 80, 300}) {
                assertEquals(0, flags(CheckType.BACKTRACK_E, 20, c -> {
                    skippingIdleTicks(c, protocol, line);
                    c.down.loss = c.up.loss = 0.002;
                }), protocol + ", " + line + " ms with loss");
                assertEquals(0, flags(CheckType.BACKTRACK_E, 20, c -> {
                    skippingIdleTicks(c, protocol, line);
                    c.down.burstsPerSecond = 0.2;
                }), protocol + ", " + line + " ms with pauses");
            }
        }
    }

    @Test
    void aBacktrackThatSkipsIdleTicksIsCaught() {
        for (int protocol : new int[]{340, 767}) {
            for (double line : new double[]{20, 80, 150}) {
                assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
                    skippingIdleTicks(c, protocol, line);
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 200;
                }), protocol + ", Backtrack at " + line + " ms");
                assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
                    skippingIdleTicks(c, protocol, line);
                    c.cheat = NetworkSimulation.Cheat.SMART_BACKTRACK;
                    c.cheatMs = c.cheatMinMs = 500;
                    c.cheatChance = 0.25D;
                }), protocol + ", now and then at " + line + " ms");
            }
            assertEquals(3, flags(CheckType.BACKTRACK_E, c -> {
                skippingIdleTicks(c, protocol, 20);
                c.cheat = NetworkSimulation.Cheat.BLINK;
                c.cheatMs = 200;
                c.cheatMinMs = 125;
                c.blinkEveryMs = 1500;
                c.blinkHoldsKeepAlives = c.blinkHoldsIncoming = c.blinkInFights = true;
            }), protocol + ", lag switch");
        }
    }
}
