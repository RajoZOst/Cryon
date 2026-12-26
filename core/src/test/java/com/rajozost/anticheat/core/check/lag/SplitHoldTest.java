package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** BacktrackF's SplitHold: the answer after a tick's entity moves against the one right before them. */
class SplitHoldTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;

    /** One client's frames and ticks against a server that writes a transaction before and after its entity moves. */
    private static final class Line {
        final List<Violation> violations = new ArrayList<>();
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "line");
        final BacktrackWaitChecks checks = new BacktrackWaitChecks(CheckConfig::defaults, violations::add);
        /** Time between two frames, and the first one. */
        double frameMs = 5;
        double firstFrameMs = 3;
        /** From a tick's first transaction to its second. */
        double gapMs = 1;
        /** The second answer (and what must follow it in order) is held this long. */
        double holdMs;
        /** The client's ticks run in the first frame after this many ms of each 50. */
        double tickPhaseMs = 20;
        boolean attacks = true;
        /** A 1.12.2 player who stands still: it hits every 13th tick and sends its position every 20th, no more. */
        boolean still;
        /** Each packet to the server takes up to this much longer, and none overtakes another. */
        double upJitterMs;

        private double frame(double at) {
            return firstFrameMs + Math.ceil((at - firstFrameMs) / frameMs) * frameMs;
        }

        BacktrackWaitChecks run(int ticks) {
            if (still) {
                ctx.clientVersion(0, 340);
            }
            ctx.addListeners(checks);
            ctx.serverSpawnPlayer(0, TARGET, 64, 2048, 0);
            List<double[]> events = new ArrayList<>(); // time, order, kind, value
            double sent = 0;
            for (int k = 0; k < ticks; k++) {
                double t = 1_000 + k * 50;
                short id = (short) (-1 - 2 * k);
                events.add(new double[]{t, 0, 0, id});
                events.add(new double[]{t + gapMs, 0, 1, id - 1});
                sent = Math.max(sent, frame(t + 20));
                events.add(new double[]{sent + 20, 1, 2, id});
                sent = Math.max(sent, frame(t + gapMs + 20) + holdMs);
                events.add(new double[]{sent + 20, 1, 2, id - 1});
                events.add(new double[]{frame(t + 20 + tickPhaseMs) + 20, 2, 3, k});
            }
            Comparator<double[]> order = (a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : a[1] != b[1]
                    ? Double.compare(a[1], b[1]) : a[2] == 2 ? Double.compare(b[3], a[3]) : 0;
            events.sort(order);
            if (upJitterMs > 0) {
                Random random = new Random((long) (firstFrameMs * 1000));
                double last = 0;
                for (double[] e : events) {
                    if (e[2] >= 2) {
                        e[0] = last = Math.max(last, e[0] + random.nextDouble() * upJitterMs);
                    }
                }
                events.sort(order);
            }
            for (double[] e : events) {
                long nanos = (long) (e[0] * MS);
                switch ((int) e[2]) {
                    case 0:
                        ctx.serverTransaction(nanos, 0, (short) e[3], false);
                        ctx.serverEntityRelativeMove(nanos, TARGET, e[3] % 4 == -1 ? 3 : -3, 0, 0, true);
                        break;
                    case 1:
                        ctx.serverTransaction(nanos, 0, (short) e[3], false);
                        break;
                    case 2:
                        ctx.clientTransaction(nanos, 0, (short) e[3], true);
                        break;
                    default:
                        if (attacks && (!still || e[3] % 13 == 0)) {
                            ctx.clientSwing(nanos);
                            ctx.clientAttack(nanos, TARGET);
                        }
                        if (!still || e[3] % 20 == 0) {
                            ctx.clientFlying(nanos, true, 0, 64, 0, !still || e[3] == 0, 0, 0, true);
                        }
                }
            }
            return checks;
        }
    }

    private static BacktrackWaitChecks line(Consumer<Line> tweak) {
        Line l = new Line();
        tweak.accept(l);
        return l.run(600);
    }

    /**
     * Whatever the hold, the check sees it unless the answers happen to come with the client's ticks: that is what a
     * client at 20 fps shows. The phase between the two drifts over a session.
     */
    @Test
    void holdAfterTheMovesFailsAtAnyLength() {
        holdAfterTheMovesFails(false);
    }

    /** The same for a 1.12.2 player who stands still: the few ticks it sends tell its frames from a slow client's. */
    @Test
    void holdAfterTheMovesFailsWhileThePlayerStandsStill() {
        holdAfterTheMovesFails(true);
    }

    private static void holdAfterTheMovesFails(boolean still) {
        for (double hold : new double[]{30, 35, 45, 60, 100, 200}) {
            StringBuilder passed = new StringBuilder();
            int seen = 0;
            for (double phase = 2.5; phase < 50; phase += 5) {
                double p = phase;
                BacktrackWaitChecks c = line(l -> {
                    l.still = still;
                    l.holdMs = hold;
                    l.tickPhaseMs = p;
                });
                if (c.violations() > 0) {
                    seen++;
                } else {
                    passed.append(' ').append(p);
                }
            }
            assertTrue(seen >= 7, hold + " ms passes at tick phases" + passed);
        }
    }

    /**
     * Frames in step with the server's ticks: one can begin between the two transactions for a whole fight (found by
     * the packet fuzzer at 20 fps).
     */
    @Test
    void framesInStepWithTheServerNeverFail() {
        for (double frame : new double[]{50, 25, 50.0 / 3, 12.5, 100, 100.0 / 3, 49.8, 50.3, 24.9, 16.6}) {
            for (double first = 0; first < frame; first += frame / 23) {
                for (double gap : new double[]{1, 6, 12, 20}) {
                    double f = first;
                    BacktrackWaitChecks c = line(l -> {
                        l.frameMs = frame;
                        l.firstFrameMs = f;
                        l.gapMs = gap;
                    });
                    assertEquals(0, c.failures(), frame + " ms frames from " + f + ", gap " + gap);
                    assertTrue(c.splitJudged() > 400);
                }
            }
        }
    }

    /**
     * A 1.9-1.21.1 player who stands still sends nothing in most of its ticks: that its frames run them shows only now
     * and then ({@code filled} seed 6001948, #469).
     */
    @Test
    void framesInStepNeverFailAPlayerWhoStandsStill() {
        for (double jitter : new double[]{0, 5, 15}) {
            for (double frame : jitter > 0 ? new double[]{50, 100}
                    : new double[]{50, 100, 49.8, 50.3, 48, 52, 99.5, 200.0 / 3, 100.0 / 3, 25, 16.6}) {
                for (double first = 0; first < frame; first += frame / 11) {
                    for (double gap : new double[]{1, 7, 15}) {
                        double f = first;
                        BacktrackWaitChecks c = line(l -> {
                            l.still = true;
                            l.frameMs = frame;
                            l.firstFrameMs = f;
                            l.gapMs = gap;
                            l.upJitterMs = jitter;
                        });
                        assertEquals(0, c.failures(), frame + " ms frames from " + f + ", gap " + gap + ", jitter "
                                + jitter);
                        assertTrue(c.splitJudged() > 400);
                    }
                }
            }
        }
    }

    /** Outside fights a hold gains nothing, and is not judged. */
    @Test
    void nothingIsJudgedWithoutAttacks() {
        BacktrackWaitChecks c = line(l -> {
            l.holdMs = 60;
            l.attacks = false;
        });
        assertEquals(0, c.splitJudged());
    }

    private static BacktrackWaitChecks simulated(long seed, double lineMs, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed * 7919L;
        c.movingTarget = true;
        c.postTransaction = true;
        c.durationMs = 120_000;
        c.down.baseMs = c.up.baseMs = lineMs / 2 + seed * 3;
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        BacktrackWaitChecks checks = new BacktrackWaitChecks(CheckConfig::defaults,
                v -> assertEquals(CheckType.BACKTRACK_F, v.check));
        ctx.addListeners(checks);
        new NetworkSimulation(c, ctx).run();
        return checks;
    }

    @Test
    void badLinesNeverFail() {
        for (double line : new double[]{20, 80, 300}) {
            for (long seed = 1; seed <= 3; seed++) {
                for (int fps : new int[]{15, 20, 40, 144}) {
                    for (double[] net : new double[][]{{0, 0}, {15, 0.04}, {40, 0.02}, {60, 0.01}}) {
                        BacktrackWaitChecks c = simulated(seed, line, n -> {
                            n.fps = fps;
                            n.down.jitterMs = n.up.jitterMs = net[0];
                            n.down.loss = n.up.loss = net[1];
                        });
                        assertEquals(0, c.failures(), line + " ms, seed " + seed + ", " + fps + " fps, jitter " + net[0]
                                + ", loss " + net[1]);
                        assertTrue(c.splitEvidence() < SplitHold.EVIDENCE - 3, "evidence " + c.splitEvidence());
                    }
                }
            }
        }
    }

    @Test
    void splitBacktrackFailsOnAnyLine() {
        for (double line : new double[]{20, 80, 150}) {
            for (long seed = 1; seed <= 3; seed++) {
                for (long hold : new long[]{75, 100, 150}) {
                    BacktrackWaitChecks c = simulated(seed, line, n -> {
                        n.down.jitterMs = n.up.jitterMs = 10;
                        n.cheat = NetworkSimulation.Cheat.SPLIT_BACKTRACK;
                        n.cheatMs = hold;
                    });
                    assertTrue(c.violations() > 0, line + " ms, seed " + seed + ", hold " + hold + ": evidence "
                            + c.splitEvidence());
                }
            }
        }
    }
}
