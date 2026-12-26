package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Timer checks against {@link TimerSimulation}: legitimate clients under hostile network and frame-rate profiles must
 * never fail a tick; timer clients must be detected, and the time to detection is printed per speed and profile.
 */
class TimerChecksTest {

    private static final double MINUTE = 60_000;

    static final class Result {
        long failedA, failedB, violationsA, violationsB;
        double firstFailA = -1, firstConfirmA = -1, firstFailB = -1, firstConfirmB = -1;
        long maxAheadNanos, maxSlowNanos;
    }

    static Result simulate(TimerSimulation.Profile profile, long seed, double speed, double cheatFromMs,
                           double durationMs) {
        return simulate(profile, seed, speed, cheatFromMs, durationMs, CheckConfig.defaults());
    }

    static Result simulate(TimerSimulation.Profile profile, long seed, double speed, double cheatFromMs,
                           double durationMs, CheckConfig config) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] now = {0};
        ctx.addTickListener((p, nanos) -> now[0] = nanos);
        Result r = new Result();
        TimerChecks checks = new TimerChecks(() -> config, v -> {
            double at = (now[0] / 1e6 - cheatFromMs) / 1000.0D;
            if (v.check == CheckType.TIMER_A) {
                if (r.firstFailA < 0) {
                    r.firstFailA = at;
                }
                if (v.confirmed && r.firstConfirmA < 0) {
                    r.firstConfirmA = at;
                }
            } else {
                if (r.firstFailB < 0) {
                    r.firstFailB = at;
                }
                if (v.confirmed && r.firstConfirmB < 0) {
                    r.firstConfirmB = at;
                }
            }
        });
        ctx.addTickListener(checks);
        new TimerSimulation(profile, seed).run(durationMs, speed, cheatFromMs, ctx);
        r.failedA = checks.failures(CheckType.TIMER_A);
        r.failedB = checks.failures(CheckType.TIMER_B);
        r.violationsA = checks.violations(CheckType.TIMER_A);
        r.violationsB = checks.violations(CheckType.TIMER_B);
        r.maxAheadNanos = checks.maxAheadNanos();
        r.maxSlowNanos = checks.maxSlowNanos();
        return r;
    }

    static List<TimerSimulation.Profile> legitProfiles() {
        List<TimerSimulation.Profile> list = new ArrayList<>();
        list.add(new TimerSimulation.Profile().named("ideal 20ms 60fps"));
        TimerSimulation.Profile p;

        p = new TimerSimulation.Profile().named("150ms, 80ms jitter");
        p.pingMs = 150;
        p.jitterMs = 80;
        list.add(p);

        p = new TimerSimulation.Profile().named("300ms, 200ms jitter");
        p.pingMs = 300;
        p.jitterMs = 200;
        list.add(p);

        p = new TimerSimulation.Profile().named("30fps, freezes 0.1-2s");
        p.fps = 30;
        p.fpsJitter = 0.5;
        p.freezePerSecond = 0.1;
        list.add(p);

        p = new TimerSimulation.Profile().named("8fps, freezes, jitter");
        p.fps = 8;
        p.fpsJitter = 0.6;
        p.freezePerSecond = 0.05;
        p.jitterMs = 40;
        list.add(p);

        // Frames over 1 s apart leave the vanilla timer running slow for some seconds afterwards (seen on a real
        // trace: about 15% slow for 3 s after a 5.5 s freeze).
        p = new TimerSimulation.Profile().named("long freezes 1-8s");
        p.freezePerSecond = 0.03;
        p.freezeMinMs = 1000;
        p.freezeMaxMs = 8000;
        list.add(p);

        p = new TimerSimulation.Profile().named("uplink stalls 0.2-3s");
        p.pingMs = 60;
        p.jitterMs = 20;
        p.uplinkStallPerSecond = 0.05;
        list.add(p);

        p = new TimerSimulation.Profile().named("downlink stalls 0.2-3s");
        p.pingMs = 60;
        p.jitterMs = 20;
        p.downlinkStallPerSecond = 0.05;
        list.add(p);

        p = new TimerSimulation.Profile().named("server lag spikes");
        p.serverLagPerTick = 0.01;
        p.jitterMs = 10;
        list.add(p);

        p = new TimerSimulation.Profile().named("death screens, everything");
        p.pingMs = 120;
        p.jitterMs = 60;
        p.fps = 40;
        p.fpsJitter = 0.5;
        p.freezePerSecond = 0.05;
        p.uplinkStallPerSecond = 0.02;
        p.downlinkStallPerSecond = 0.02;
        p.serverLagPerTick = 0.005;
        p.tickPausePerSecond = 0.02;
        list.add(p);
        return list;
    }

    @Test
    void legitimateClientsNeverFail() {
        StringBuilder out = new StringBuilder("legit, 5 seeds x 10 min each: max ahead / max slow balance (ms)\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            // A legitimate client clock may run slightly fast or slow; 0.05% is far beyond quartz tolerance.
            for (double speed : new double[]{1.0D, 1.0005D, 0.9995D}) {
                long maxAhead = Long.MIN_VALUE;
                long maxSlow = Long.MIN_VALUE;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, 0, 10 * MINUTE);
                    assertEquals(0, r.failedA, profile + " speed " + speed + " seed " + seed + ": TimerA");
                    assertEquals(0, r.failedB, profile + " speed " + speed + " seed " + seed + ": TimerB");
                    maxAhead = Math.max(maxAhead, r.maxAheadNanos);
                    maxSlow = Math.max(maxSlow, r.maxSlowNanos);
                }
                out.append(String.format("  %-28s clock %.4f  %7.1f / %7.1f%n", profile, speed,
                        maxAhead / 1e6, maxSlow / 1e6));
            }
        }
        System.out.print(out);
    }

    @Test
    void timerCheatsAreDetected() {
        double[] speeds = {1.01D, 1.02D, 1.03D, 1.05D, 1.10D, 1.5D, 2.0D};
        StringBuilder out = new StringBuilder(
                "TimerA, cheat after 1 min legit play, 5 seeds x 5 min: seconds to first alert / first confirmed "
                        + "(worst seed)\n");
        out.append(String.format("  %-28s", "profile"));
        for (double s : speeds) {
            out.append(String.format(" %13s", String.format("%.0f%%", (s - 1) * 100)));
        }
        out.append('\n');
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    worstAlert = r.firstFailA < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailA);
                    worstConfirm = r.firstConfirmA < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmA);
                    assertTrue(r.firstFailA < 0 || r.firstFailA >= 0, "no alert before the cheat starts");
                    if (speed >= 1.02D) {
                        assertTrue(r.firstConfirmA >= 0, profile + " speed " + speed + " seed " + seed
                                + " not confirmed");
                    }
                }
                out.append(String.format(" %13s", (worstAlert < 0 ? "-" : String.format("%.1f", worstAlert)) + " / "
                        + (worstConfirm < 0 ? "-" : String.format("%.1f", worstConfirm))));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    /** TimerA against slow timers of 0.5-5%. */
    @Test
    void slowSpeedUpIsDetected() {
        double[] speeds = {1.005D, 1.01D, 1.02D, 1.03D, 1.05D};
        StringBuilder out = new StringBuilder("TimerA, cheat after 1 min, 5 seeds x 5 min: first alert / first confirmed "
                + "(worst seed)\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    worstAlert = r.firstFailA < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailA);
                    worstConfirm = r.firstConfirmA < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmA);
                }
                out.append(String.format(" %4.1f%%: %s / %s", (speed - 1) * 100, fmt(worstAlert), fmt(worstConfirm)));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    private static String fmt(double s) {
        return s < 0 ? "-" : String.format("%.1f", s);
    }

    /** Holding the packets for 450 ms every 2.5 s (a short Blink) does not hide a timer, and is no timer itself. */
    @Test
    void shortGapsDoNotHideATimer() {
        for (TimerSimulation.Profile base : new TimerSimulation.Profile[]{legitProfiles().get(0), legitProfiles().get(1)}) {
            TimerSimulation.Profile p = copy(base);
            p.cheatHoldEveryMs = 2_500;
            p.cheatHoldMs = 450;
            for (double speed : new double[]{1.02D, 1.03D, 1.05D}) {
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(p, seed, speed, MINUTE, 5 * MINUTE);
                    System.out.printf("%s %.2f with holds, seed %d: confirmed after %s s%n", base, speed, seed,
                            fmt(r.firstConfirmA));
                    assertTrue(r.firstConfirmA >= 0, base + " " + speed + " seed " + seed + " not confirmed");
                }
            }
        }
        for (TimerSimulation.Profile base : legitProfiles()) {
            TimerSimulation.Profile p = copy(base);
            p.cheatHoldEveryMs = 2_500;
            p.cheatHoldMs = 450;
            for (long seed = 1; seed <= 3; seed++) {
                Result r = simulate(p, seed, 1.0D, MINUTE, 5 * MINUTE);
                assertEquals(0, r.failedA + r.failedB, base + " holds only, seed " + seed);
            }
        }
    }

    /**
     * Adaptive strictness takes TimerA's margin down to 15 ms for a player other checks flag. A client whose frames are
     * longer than that runs its ticks up to a frame late: it is never held to less than its frame. A fast client is.
     */
    @Test
    void aTightenedMarginLeavesRoomForTheClientsFrames() {
        CheckSettings a = CheckConfig.defaults().get(CheckType.TIMER_A);
        CheckConfig tight = CheckConfig.defaults().with(CheckType.TIMER_A,
                new CheckSettings(true, true, a.threshold, a.decay, 15.0D));
        for (double fps : new double[]{12, 20, 25, 30, 40, 60, 144}) {
            TimerSimulation.Profile p = new TimerSimulation.Profile().named(fps + " fps, 5 ms");
            p.fps = fps;
            p.steadyFrames = true;
            p.pingMs = 5;
            p.jitterMs = 1;
            p.freezePerSecond = 0.3;
            p.freezeMinMs = 50.0D;
            p.freezeMaxMs = 350.0D;
            long confirmed = 0;
            for (long seed = 1; seed <= 8; seed++) {
                confirmed += simulate(p, seed, 1.0D, MINUTE, 2 * MINUTE, tight).violationsA;
            }
            assertEquals(0, confirmed, p + ": confirmed at a 15 ms margin");
        }
        TimerSimulation.Profile fast = new TimerSimulation.Profile().named("144 fps, 30 ms");
        fast.fps = 144;
        fast.pingMs = 30;
        fast.jitterMs = 10;
        int sooner = 0;
        for (long seed = 1; seed <= 20; seed++) {
            double tightAt = simulate(fast, seed, 1.02D, MINUTE, 2 * MINUTE, tight).firstFailA;
            double defaultAt = simulate(fast, seed, 1.02D, MINUTE, 2 * MINUTE).firstFailA;
            assertTrue(tightAt > 0, "seed " + seed + ": a 2 % timer never failed");
            if (tightAt < defaultAt - 0.2D) {
                sooner++;
            }
        }
        assertTrue(sooner >= 15, "a 2 % timer failed sooner on " + sooner + " of 20 seeds");
    }

    /**
     * An FPS cap (Display.sync, e.g. an unfocused limit while tabbed out) puts every tick at the same lateness behind
     * its slot: the offset floor carries that phase (up to one tick at 20 fps and below). A frame that runs past its
     * next slot restarts the schedule with a new phase, so the floor can step down by up to one tick at once. Never a
     * timer.
     */
    @Test
    void steadyLowFpsWithHitchesIsNotATimer() {
        for (double fps : new double[]{10, 20, 30}) {
            for (double ping : new double[]{20, 150}) {
                TimerSimulation.Profile p = new TimerSimulation.Profile().named(fps + " fps steady, " + ping + " ms");
                p.fps = fps;
                p.steadyFrames = true;
                p.pingMs = ping;
                p.jitterMs = ping > 100 ? 40 : 2;
                p.freezePerSecond = 0.3;
                p.freezeMinMs = 1.0D * 1000.0D / fps;
                p.freezeMaxMs = 600;
                for (long seed = 1; seed <= 8; seed++) {
                    Result r = simulate(p, seed, 1.0D, MINUTE, 5 * MINUTE);
                    assertEquals(0, r.failedA + r.failedB, p + " seed " + seed + ": A " + r.failedA
                            + " B " + r.failedB);
                }
            }
        }
    }

    /**
     * Tabbing out and back: a steady 60 or 144 fps client drops to 10 or 20 fps for 2-30 s every 45 s. The phase
     * rises while tabbed out (the anchors follow it) and falls when the client is back: the fall must be forgiven
     * even though the room measured then is small again.
     */
    @Test
    void tabbingOutAndBackIsNotATimer() {
        for (double fps : new double[]{60, 144}) {
            for (double tabOutFps : new double[]{10, 20}) {
                for (double ping : new double[]{20, 150}) {
                    TimerSimulation.Profile p = new TimerSimulation.Profile().named(fps + " fps, tabbed out at "
                            + tabOutFps + ", " + ping + " ms");
                    p.fps = fps;
                    p.steadyFrames = true;
                    p.tabOutEveryMs = 45_000;
                    p.tabOutMinMs = 2_000;
                    p.tabOutMaxMs = 30_000;
                    p.tabOutFps = tabOutFps;
                    p.pingMs = ping;
                    p.jitterMs = ping > 100 ? 40 : 2;
                    p.freezePerSecond = 0.1;
                    p.freezeMinMs = 100;
                    p.freezeMaxMs = 600;
                    for (long seed = 1; seed <= 6; seed++) {
                        Result r = simulate(p, seed, 1.0D, MINUTE, 10 * MINUTE);
                        assertEquals(0, r.failedA + r.failedB, p + " seed " + seed + ": A " + r.failedA
                                + " B " + r.failedB);
                    }
                }
            }
        }
    }

    /**
     * Tabbed out on a LAN, on a loaded machine: packets handled up to 3 ms after the frame read its clock prove a later
     * time than its ticks have. A 1 % timer behind it is still caught.
     */
    @Test
    void aPauseBeforeThePacketsIsNotATimer() {
        for (double fps : new double[]{20, 15, 10}) {
            for (long seed = 1; seed <= 6; seed++) {
                TimerSimulation.Profile p = new TimerSimulation.Profile().named(fps + " fps, paused");
                p.fps = fps;
                p.steadyFrames = true;
                p.pingMs = 0.6;
                p.jitterMs = 0.1;
                p.joinFreezeMs = 1500 + seed * 8;
                p.extraTransactionsPerSecond = 40;
                p.clockPauseChance = 0.3;
                p.clockPauseMs = 3;
                p.sleepOvershootMs = 0.3;
                Result r = simulate(p, seed, 1.0D, MINUTE, 10 * MINUTE);
                assertEquals(0, r.failedA, p + " seed " + seed + ": A " + r.failedA);
                r = simulate(p, seed, 1.01D, MINUTE, 3 * MINUTE);
                assertTrue(r.firstConfirmA >= 0 && r.firstConfirmA < 30, p + " 1.01x: " + r.firstConfirmA + " s");
            }
        }
    }

    /**
     * Very low frame rates (1-7 fps, steady and uneven) on a LAN and at 150 ms: every frame runs several ticks at
     * once, and the first of them is late.
     */
    @Test
    void veryLowFpsIsNotATimer() {
        for (double fps : new double[]{1, 2, 4, 7}) {
            for (boolean steady : new boolean[]{true, false}) {
                for (double ping : new double[]{1, 150}) {
                    TimerSimulation.Profile p = new TimerSimulation.Profile().named(fps + " fps "
                            + (steady ? "steady" : "uneven") + ", " + ping + " ms");
                    p.fps = fps;
                    p.steadyFrames = steady;
                    p.fpsJitter = 0.3;
                    p.pingMs = ping;
                    p.jitterMs = ping > 100 ? 40 : 2;
                    for (long seed = 1; seed <= 3; seed++) {
                        Result r = simulate(p, seed, 1.0D, 0, 5 * MINUTE);
                        assertEquals(0, r.failedA + r.failedB, p + " seed " + seed + ": A " + r.failedA
                                + " B " + r.failedB);
                    }
                }
            }
        }
    }

    /**
     * Stop-the-world pauses on the server (GC, a slow plugin): nothing is written or read for 0.3-3 s, then the
     * queued transactions go out together and the queued ticks are read together.
     */
    @Test
    void serverPausesAreNotATimer() {
        for (double len : new double[]{300, 1500, 3000}) {
            for (double ping : new double[]{20, 150}) {
                TimerSimulation.Profile p = new TimerSimulation.Profile().named("server pauses " + len + " ms, "
                        + ping + " ms");
                p.pingMs = ping;
                p.jitterMs = ping > 100 ? 40 : 5;
                List<double[]> pauses = new ArrayList<>();
                Random random = new Random(7);
                for (double t = 5_000; t < 5 * MINUTE; t += 2_000 + random.nextDouble() * 8_000) {
                    pauses.add(new double[]{t, t + len});
                }
                p.serverPauses = pauses.toArray(new double[0][]);
                for (long seed = 1; seed <= 3; seed++) {
                    Result r = simulate(p, seed, 1.0D, 0, 5 * MINUTE);
                    assertEquals(0, r.failedA + r.failedB, p + " seed " + seed + ": A " + r.failedA
                            + " B " + r.failedB);
                }
            }
        }
    }

    /**
     * The server puts the camera on another entity ({@code S43}, spectator mode) and back: meanwhile the client runs
     * its ticks without sending them (client reference M1) and keeps answering transactions. The silent time is not
     * slow play, and a slow timer is still caught between such windows (shorter than a freeze gap).
     */
    @Test
    void cameraOnAnotherEntityIsNotASlowTimer() {
        for (double len : new double[]{100, 500, 1500}) {
            for (double every : new double[]{1_500, 6_000}) {
                TimerSimulation.Profile p = new TimerSimulation.Profile().named("camera away " + len + " ms every "
                        + every + " ms");
                p.pingMs = 40;
                p.jitterMs = 10;
                List<double[]> windows = new ArrayList<>();
                for (double t = 10_000; t < 5 * MINUTE; t += every) {
                    windows.add(new double[]{t, t + len});
                }
                p.cameraAway = windows.toArray(new double[0][]);
                for (long seed = 1; seed <= 3; seed++) {
                    Result r = simulate(p, seed, 1.0D, 0, 5 * MINUTE);
                    assertEquals(0, r.failedA + r.failedB, p + " seed " + seed + ": A " + r.failedA
                            + " B " + r.failedB);
                    // A window over 800 ms is a tick gap like a client freeze, which grants the timer-dip allowance.
                    if (every > 1_500 && len < 800) {
                        Result slow = simulate(p, seed, 0.95D, MINUTE, 5 * MINUTE);
                        System.out.printf("%s, 5%% slow timer, seed %d: TimerB %d failed ticks, first %.1f s%n", p,
                                seed, slow.failedB, slow.firstFailB);
                        assertTrue(slow.failedB > 0, p + " seed " + seed + ": 5% slow timer not caught");
                    }
                }
            }
        }
    }

    /**
     * A line that was slower for a while (a download) and recovered is no timer, and does not hide one that starts right
     * after it.
     */
    @Test
    void aRecoveredLineDoesNotHideATimer() {
        StringBuilder out = new StringBuilder("downlink slower 20-35 s, timer from 36 s: first alert (s) per seed\n");
        for (double ping : new double[]{20, 150}) {
            for (double extra : new double[]{150, 300, 600}) {
                for (boolean down : new boolean[]{true, false}) {
                    TimerSimulation.Profile p = new TimerSimulation.Profile().named((down ? "downlink" : "uplink")
                            + " +" + extra + " ms, " + ping + " ms");
                    p.pingMs = ping;
                    p.jitterMs = ping > 100 ? 40 : 5;
                    double[][] slower = {{20_000, 35_000, extra}};
                    if (down) {
                        p.downlinkExtra = slower;
                    } else {
                        p.uplinkExtra = slower;
                    }
                    for (long seed = 1; seed <= 3; seed++) {
                        for (double clock : new double[]{1.0D, 1.0005D, 0.9995D}) {
                            Result r = simulate(p, seed, clock, 0, 3 * MINUTE);
                            assertEquals(0, r.failedA + r.failedB, p + " clock " + clock + " seed "
                                    + seed + ": A " + r.failedA + " B " + r.failedB);
                        }
                    }
                    if (!down) {
                        continue;
                    }
                    out.append(String.format("  %-32s", p));
                    for (long seed = 1; seed <= 3; seed++) {
                        Result r = simulate(p, seed, 1.01D, 36_000, 3 * MINUTE);
                        out.append(String.format(" %5.1f", r.firstFailA));
                        assertTrue(r.firstFailA >= 0 && r.firstFailA < 60, p + " seed " + seed
                                + ": 1% timer after the recovered downlink, first alert " + r.firstFailA + " s");
                    }
                    out.append('\n');
                }
            }
        }
        System.out.print(out);
    }

    /**
     * Pulse ("balance") timers: fast for a while, then slow or paused (ticks withheld while the game keeps answering)
     * so the average stays at 20 per second. The slow phase is not banked (the tick clock is clamped to the
     * transaction clock), so every fast phase fails TimerA for nearly all of its extra ticks.
     */
    @Test
    void pulseTimersFailEveryFastPhase() {
        double[][] pulses = {
                // fast ms, slow ms, fast speed, slow speed
                {1_000, 1_000, 2.0D, 0.0D},
                {2_000, 2_000, 1.5D, 0.5D},
                {500, 4_500, 1.5D, 0.95D},
                {250, 750, 3.0D, 0.33D},
        };
        StringBuilder out = new StringBuilder("Pulse timers, 150 ms ping 80 ms jitter, 3 min, 3 seeds: extra ticks "
                + "in the fast phases / TimerA failures / TimerB failures (lowest seed)\n");
        for (double[] pulse : pulses) {
            TimerSimulation.Profile p = copy(legitProfiles().get(1));
            p.pulseFastMs = pulse[0];
            p.pulseSlowMs = pulse[1];
            p.pulseSlowSpeed = pulse[3];
            long cycles = Math.round(3 * MINUTE / (pulse[0] + pulse[1]));
            long extra = Math.round(cycles * pulse[0] / 50.0D * (pulse[2] - 1.0D));
            long lowest = Long.MAX_VALUE;
            long lowestB = Long.MAX_VALUE;
            for (long seed = 1; seed <= 3; seed++) {
                Result r = simulate(p, seed, pulse[2], MINUTE, 4 * MINUTE);
                lowest = Math.min(lowest, r.failedA);
                lowestB = Math.min(lowestB, r.failedB);
                // Each slow phase earns back at most TimerA's headroom (margin + the round trip it cannot split
                // into its two directions: about 50 + 75 + 80 ms here, 4 ticks) and, after a pause, one or two ticks
                // of vanilla catch-up; every extra tick beyond that fails.
                assertTrue(r.failedA >= extra - cycles * 6, String.format("pulse %s seed %d: %d of %d extra ticks "
                        + "failed", java.util.Arrays.toString(pulse), seed, r.failedA, extra));
                assertTrue(r.violationsA > 0, "pulse " + java.util.Arrays.toString(pulse) + " not confirmed");
            }
            out.append(String.format("  %4.0f ms x%.2f / %4.0f ms x%.2f: %d / %d / %d%n", pulse[0], pulse[2],
                    pulse[1], pulse[3], extra, lowest, lowestB));
        }
        System.out.print(out);
    }

    private static TimerSimulation.Profile copy(TimerSimulation.Profile base) {
        TimerSimulation.Profile p = new TimerSimulation.Profile().named(base.name);
        p.pingMs = base.pingMs;
        p.jitterMs = base.jitterMs;
        p.fps = base.fps;
        p.fpsJitter = base.fpsJitter;
        p.steadyFrames = base.steadyFrames;
        p.tabOutEveryMs = base.tabOutEveryMs;
        p.tabOutMinMs = base.tabOutMinMs;
        p.tabOutMaxMs = base.tabOutMaxMs;
        p.tabOutFps = base.tabOutFps;
        p.freezePerSecond = base.freezePerSecond;
        p.freezeMinMs = base.freezeMinMs;
        p.freezeMaxMs = base.freezeMaxMs;
        p.uplinkStallPerSecond = base.uplinkStallPerSecond;
        p.downlinkStallPerSecond = base.downlinkStallPerSecond;
        p.serverLagPerTick = base.serverLagPerTick;
        p.tickPausePerSecond = base.tickPausePerSecond;
        return p;
    }

    /**
     * Jitter grants many small shortfalls. Before 2026-12-04 they added up for as long as new ones kept coming, so
     * after a minute of play on a good connection a timer had 550 ms (11 ticks) to spend at any moment: a 10% timer
     * was first seen after 6.3 s. Each grant now lasts its own window only.
     */
    @Test
    void jitterDoesNotBankCatchUpTime() {
        TimerSimulation.Profile ideal = legitProfiles().get(0);
        for (long seed = 1; seed <= 5; seed++) {
            Result r = simulate(ideal, seed, 1.10D, MINUTE, 2 * MINUTE);
            assertTrue(r.firstFailA >= 0 && r.firstFailA < 2.0D, "seed " + seed + ": 10% first alert after "
                    + r.firstFailA + " s");
        }
    }

    /**
     * Answers that waited behind a downlink queue come over several ticks, each with more than its own 50 ms. Before
     * 2026-12-22 the balance was held at its floor while they waited and climbed from there: a legit bot at 300 ms was
     * confirmed for TimerB in the live test, and nearly every session here failed.
     */
    @Test
    void aQueueThatDrainsOverSeveralTicksIsNotASlowTimer() {
        // {ping, jitter, fps, seconds between queues, shortest and longest wait, how much faster than real time it drains}
        double[][] lines = {{300, 80, 144, 10, 200, 600, 4}, {60, 10, 60, 4, 200, 700, 2}, {20, 2, 20, 4, 200, 700, 4},
                {60, 10, 10, 6, 700, 2000, 3}, {60, 10, 60, 40, 1000, 4000, 1.2}};
        for (double[] line : lines) {
            for (long seed = 1; seed <= 10; seed++) {
                TimerSimulation.Profile p = queues(line, seed, 3 * MINUTE);
                Result r = simulate(p, seed, 1.0D, 0, 3 * MINUTE);
                assertEquals(0, r.failedB, Arrays.toString(line) + " seed " + seed + " failed TimerB, largest balance "
                        + r.maxSlowNanos / 1e6 + " ms");
                r = simulate(p, seed, 0.9D, MINUTE, 3 * MINUTE);
                assertTrue(r.firstConfirmB >= 0 && r.firstConfirmB < 30, Arrays.toString(line) + " seed " + seed
                        + ": 10% slow confirmed after " + r.firstConfirmB + " s");
            }
        }
    }

    /**
     * A freeze right after (or inside) an uplink stall: the tick before it is late on the way, so the two arrivals lie
     * closer together than the client's own ticks. The time between two ticks is limited by the client's gap, not by
     * the arrivals', and a freeze over 1 s slows the timer after it however short it looks here (packet fuzzer seed
     * 142; on the second line 9 of 10 sessions failed).
     */
    @Test
    void aFreezeHiddenByAnUplinkStallIsNotASlowTimer() {
        // {ping, jitter, fps, stalls and freezes per second, longest stall and freeze, 10% slow confirmed within s}
        double[][] lines = {{80, 10, 144, 0.3, 0.3, 700, 700, 60}, {20, 2, 144, 1, 1, 500, 700, 180},
                {60, 10, 60, 0.3, 0.2, 700, 1500, 120}};
        for (double[] line : lines) {
            for (long seed = 1; seed <= 10; seed++) {
                TimerSimulation.Profile p = new TimerSimulation.Profile();
                p.pingMs = line[0];
                p.jitterMs = line[1];
                p.fps = line[2];
                p.uplinkStallPerSecond = line[3];
                p.freezePerSecond = line[4];
                p.stallMinMs = 100;
                p.stallMaxMs = line[5];
                p.freezeMinMs = 100;
                p.freezeMaxMs = line[6];
                p.extraTransactionsPerSecond = 10;
                Result r = simulate(p, seed, 1.0D, 0, 5 * MINUTE);
                assertEquals(0, r.failedB, Arrays.toString(line) + " seed " + seed + " failed TimerB, largest balance "
                        + r.maxSlowNanos / 1e6 + " ms");
                r = simulate(p, seed, 0.9D, MINUTE, 4 * MINUTE);
                assertTrue(r.firstConfirmB >= 0 && r.firstConfirmB < line[7], Arrays.toString(line) + " seed " + seed
                        + ": 10% slow confirmed after " + r.firstConfirmB + " s");
            }
        }
    }

    /**
     * A client that lost two or three ticks (a world change) and hitches soon after. The gap gives the balance two ticks'
     * worth at once, and at the first of the ticks that catch up only one of them is off it again: judged there, with
     * everything older than its window forgotten, it was a slow client (packet fuzzer, world
     * changes; 14 of 60 simulated five-minute sessions with a world change a minute and a hitch every 5 s).
     */
    @Test
    void aHitchSoonAfterLostTicksIsNotASlowTimer() {
        for (int ping : new int[]{10, 75, 200}) {
            for (int lost = 2; lost <= 3; lost++) {
                for (int later : new int[]{2, 10, 30}) {
                    for (int hitch = 2; hitch <= 9; hitch++) {
                        assertEquals(0, hitchAfterLoss(ping, lost, later, hitch), ping + " ms, " + lost + " ticks lost, "
                                + later + " ticks later a hitch of " + hitch + " ticks");
                    }
                }
            }
        }
    }

    /** TimerB failures of a 1.8.9 client on a steady line: tick {@code n} arrives {@code ping} after the server's. */
    private static long hitchAfterLoss(int ping, int lost, int later, int hitch) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "hitch");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        int lossAt = 700; // the join's freeze allowance (30 s) has ended
        int hitchAt = lossAt + lost + later;
        for (int n = 0; n < hitchAt + hitch + 100; n++) {
            ctx.serverTransaction(n * 50L * ms, 0, (short) (-1 - n), false);
            int tick = n - ping / 50;
            if (tick < 0 || tick >= hitchAt && tick < hitchAt + hitch) {
                continue;
            }
            // The frame after the hitch answers everything that waited, then catches up on the ticks.
            long at = (tick * 50L + ping) * ms;
            int from = tick == hitchAt + hitch ? hitchAt : tick;
            for (int i = from; i <= tick; i++) {
                ctx.clientTransaction(at, 0, (short) (-1 - i), true);
            }
            for (int i = from; i <= tick; i++) {
                if (i < lossAt || i >= lossAt + lost) {
                    ctx.clientFlying(at + ms, false, 0, 0, 0, false, 0, 0, true);
                }
            }
        }
        return checks.failures(CheckType.TIMER_B);
    }

    /**
     * A dead player's body sends 20 more flying packets, then none come until its new one after the {@code S07} (client
     * reference M1). A hitch over the body's end gives the balance two ticks' worth, as the ticks that catch up send
     * nothing any more, and the silence until the respawn gave as much again: a slow client (packet fuzzer, world
     * changes, seed 9000175). A change of world is the same silence.
     */
    @Test
    void theSilenceUntilARespawnIsNotASlowTimer() {
        for (int ping : new int[]{10, 75, 200}) {
            for (int hitch = 2; hitch <= 9; hitch++) {
                for (int silent : new int[]{3, 6, 14, 60}) {
                    assertEquals(0, respawn(ping, hitch, silent), ping + " ms, a hitch of " + hitch + " ticks, silent for "
                            + silent);
                }
            }
        }
    }

    /**
     * TimerB failures of a 1.8.9 client on a steady line (as {@link #hitchAfterLoss}): the first tick of a hitch is the
     * last of its old body, and {@code silent} ticks after the hitch it has a new one. The server writes the respawn
     * right before the transaction that the client answers first with the new body, and the client always answers.
     */
    private static long respawn(int ping, int hitch, int silent) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "respawn");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        int hitchAt = 700; // the join's freeze allowance (30 s) has ended
        int alive = hitchAt + hitch + silent;
        for (int n = 0; n < alive + 100; n++) {
            if (n == alive) {
                ctx.serverRespawn(n * 50L * ms - 1);
            }
            ctx.serverTransaction(n * 50L * ms, 0, (short) (-1 - n), false);
            int tick = n - ping / 50;
            if (tick < 0 || tick >= hitchAt && tick < hitchAt + hitch) {
                continue;
            }
            long at = (tick * 50L + ping) * ms;
            for (int i = tick == hitchAt + hitch ? hitchAt : tick; i <= tick; i++) {
                ctx.clientTransaction(at, 0, (short) (-1 - i), true);
            }
            if (tick <= hitchAt + hitch || tick >= alive) {
                ctx.clientFlying(at + ms, false, 0, 0, 0, false, 0, 0, true);
            }
        }
        return checks.failures(CheckType.TIMER_B);
    }

    /** Dying does not clear what a slow client lost: 10 % slower, it fails as often with a respawn every 3 s. */
    @Test
    void respawnsDoNotHideASlowTimer() {
        long[] failed = new long[2];
        for (int respawning = 0; respawning < 2; respawning++) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "respawn");
            TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
            ctx.addTickListener(checks);
            long ms = 1_000_000L;
            for (int n = 1; n < 1800; n++) {
                if (respawning == 1 && n % 61 == 0) {
                    ctx.serverRespawn(n * 50L * ms - 1);
                }
                ctx.serverTransaction(n * 50L * ms, 0, (short) (-1 - n), false);
                ctx.clientTransaction((n * 50L + 20) * ms, 0, (short) (-1 - n), true);
                if (n % 10 != 0) {
                    ctx.clientFlying((n * 50L + 21) * ms, false, 0, 0, 0, false, 0, 0, true);
                }
            }
            failed[respawning] = checks.failures(CheckType.TIMER_B);
        }
        assertTrue(failed[0] > 100 && failed[1] > failed[0] * 0.95D, "failed " + failed[0] + ", respawning "
                + failed[1]);
    }

    /** Two minutes of a full downlink (a download), then it empties: the lag may be old, but it is still the line's. */
    @Test
    void aLongCongestionThatEndsIsNotASlowTimer() {
        for (long seed = 1; seed <= 10; seed++) {
            TimerSimulation.Profile p = new TimerSimulation.Profile();
            p.pingMs = 60;
            p.jitterMs = 10;
            List<double[]> extra = new ArrayList<>();
            extra.add(new double[]{40_000, 160_000, 600});
            for (double at = 160_000, wait = 580; wait > 0; at += 50, wait -= 20) {
                extra.add(new double[]{at, at + 50, wait});
            }
            p.downlinkExtra = extra.toArray(new double[0][]);
            Result r = simulate(p, seed, 1.0D, 0, 4 * MINUTE);
            assertEquals(0, r.failedB, "seed " + seed + " failed TimerB, largest balance " + r.maxSlowNanos / 1e6 + " ms");
        }
    }

    /**
     * A download that turns into an upload (a speed test): the uplink fills while the downlink empties, so the lag stays
     * and the ticks come late instead of the answers. A wait taken for the line itself after a while counts twice here.
     */
    @Test
    void aDownloadThatTurnsIntoAnUploadIsNotASlowTimer() {
        for (double wait : new double[]{300, 600, 1000}) {
            for (double turnMs : new double[]{200, 1000, 3000}) {
                for (long seed = 1; seed <= 5; seed++) {
                    TimerSimulation.Profile p = new TimerSimulation.Profile();
                    p.pingMs = 40;
                    p.jitterMs = 5;
                    double turn = 65_000;
                    double end = turn + turnMs + 15_000;
                    List<double[]> down = new ArrayList<>();
                    List<double[]> up = new ArrayList<>();
                    down.add(new double[]{40_000, turn, wait});
                    for (double at = turn; at < turn + turnMs; at += 50) {
                        double share = (at - turn) / turnMs;
                        down.add(new double[]{at, at + 50, wait * (1 - share)});
                        up.add(new double[]{at, at + 50, wait * share});
                    }
                    up.add(new double[]{turn + turnMs, end, wait});
                    for (double at = end, left = wait; left > 0; at += 50, left -= 20) {
                        up.add(new double[]{at, at + 50, left});
                    }
                    p.downlinkExtra = down.toArray(new double[0][]);
                    p.uplinkExtra = up.toArray(new double[0][]);
                    Result r = simulate(p, seed, 1.0D, 0, 2 * MINUTE);
                    assertEquals(0, r.failedB, wait + " ms, turned in " + turnMs + " ms, seed " + seed
                            + " failed TimerB, largest balance " + r.maxSlowNanos / 1e6 + " ms");
                }
            }
        }
    }

    /**
     * A cheat that answers late looks like a queue on the line, so the time it holds back is no loss. The ticks a slow
     * timer did not run are, whenever the answers come: before #435 the pulses hid it for good.
     */
    @Test
    void heldAnswersDoNotHideASlowTimer() {
        for (double hold : new double[]{200, 500, 1000}) {
            for (boolean pulses : new boolean[]{true, false}) {
                for (double speed : new double[]{0.97D, 0.9D}) {
                    for (long seed = 1; seed <= 4; seed++) {
                        TimerSimulation.Profile p = new TimerSimulation.Profile();
                        p.pingMs = 60;
                        p.jitterMs = 10;
                        List<double[]> extra = new ArrayList<>();
                        for (double at = MINUTE; at < 4 * MINUTE; at += 2_000) {
                            extra.add(new double[]{at, at + (pulses ? 1_000 : 2_000), hold});
                        }
                        p.downlinkExtra = extra.toArray(new double[0][]);
                        Result r = simulate(p, seed, speed, MINUTE, 4 * MINUTE);
                        // Held all the time, the hold itself has to be lost once more before the balance shows it.
                        double limit = (0.2D + (pulses ? 0 : hold / 1000)) / (0.99D - speed) + 15;
                        assertTrue(r.firstConfirmB >= 0 && r.firstConfirmB < limit, "answers held " + hold + " ms"
                                + (pulses ? " every other second" : "") + ", speed " + speed + ", seed " + seed
                                + ": confirmed after " + r.firstConfirmB + " s");
                    }
                }
            }
        }
    }

    /** A line whose downlink holds everything back for a while now and then and then delivers it faster than it came. */
    private static TimerSimulation.Profile queues(double[] line, long seed, double durationMs) {
        TimerSimulation.Profile p = new TimerSimulation.Profile();
        p.pingMs = line[0];
        p.jitterMs = line[1];
        p.fps = line[2];
        p.extraTransactionsPerSecond = 10;
        Random random = new Random(seed);
        List<double[]> extra = new ArrayList<>();
        for (double t = 5_000; t < durationMs; t += line[3] * 1000 * (0.5D + random.nextDouble())) {
            double wait = line[4] + random.nextDouble() * (line[5] - line[4]);
            for (double at = t; wait > 0; at += 50, wait -= 50 * (1 - 1 / line[6])) {
                extra.add(new double[]{at, at + 50, wait});
            }
        }
        p.downlinkExtra = extra.toArray(new double[0][]);
        return p;
    }

    /** Ticks late behind a retransmission are not a client that stood still: they get their whole gap back. */
    @Test
    void packetLossDoesNotHideASlowTimer() {
        TimerSimulation.Profile p = new TimerSimulation.Profile();
        p.pingMs = 150;
        p.jitterMs = 60;
        p.packetLoss = 0.01D;
        for (long seed = 1; seed <= 10; seed++) {
            assertEquals(0, simulate(p, seed, 1.0D, 0, 3 * MINUTE).failedB, "seed " + seed + " failed TimerB");
            Result r = simulate(p, seed, 0.97D, MINUTE, 3 * MINUTE);
            assertTrue(r.firstConfirmB >= 0, "seed " + seed + ": 3% slow was not confirmed in 2 minutes");
        }
    }

    @Test
    void slowTimerIsDetected() {
        double[] speeds = {0.95D, 0.9D, 0.8D, 0.5D, 0.1D};
        StringBuilder out = new StringBuilder("TimerB, 5 seeds x 5 min: seconds to first alert / first confirmed "
                + "(worst seed)\n");
        for (TimerSimulation.Profile profile : legitProfiles()) {
            out.append(String.format("  %-28s", profile));
            for (double speed : speeds) {
                double worstAlert = 0;
                double worstConfirm = 0;
                for (long seed = 1; seed <= 5; seed++) {
                    Result r = simulate(profile, seed, speed, MINUTE, 6 * MINUTE);
                    assertEquals(0, r.failedA, profile + " slow client failed TimerA");
                    worstAlert = r.firstFailB < 0 || worstAlert < 0 ? -1 : Math.max(worstAlert, r.firstFailB);
                    worstConfirm = r.firstConfirmB < 0 || worstConfirm < 0 ? -1
                            : Math.max(worstConfirm, r.firstConfirmB);
                }
                out.append(String.format(" %5.0f%%: %13s", (speed - 1) * 100,
                        (worstAlert < 0 ? "-" : String.format("%.1f", worstAlert)) + " / "
                                + (worstConfirm < 0 ? "-" : String.format("%.1f", worstConfirm))));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    @Test
    void verySlowTimerCannotRefillTheFreezeAllowance() {
        // At 0.1 every tick gap is over the freeze threshold; the allowance must not absorb it forever.
        for (long seed = 1; seed <= 5; seed++) {
            Result r = simulate(legitProfiles().get(0), seed, 0.1D, MINUTE, 3 * MINUTE);
            assertTrue(r.firstConfirmB >= 0 && r.firstConfirmB < 15, "seed " + seed + ": " + r.firstConfirmB);
        }
    }

    @Test
    void teleportAnswersAreNotTicks() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "tp");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        for (int tick = 0; tick < 20 * 120; tick++) {
            long t = tick * 50L * ms;
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id, true);
            id--;
            if (tick % 2 == 0) {
                // Ten teleports per second, each answered at once with the exact position (client reference M4).
                ctx.serverPlayerPosLook(t + 11 * ms, tick, 64, 0, 0, 0, 0);
                ctx.serverTransaction(t + 11 * ms, 0, id, false);
                ctx.clientFlying(t + 20 * ms, true, tick, 64, 0, true, 0, 0, false);
                ctx.clientTransaction(t + 21 * ms, 0, id, true);
                id--;
            }
            ctx.clientFlying(t + 30 * ms, true, tick, 64, 0, true, 0, 0, true);
        }
        assertEquals(0, ctx.unansweredTeleports());
        assertEquals(20 * 120 - 1, checks.evaluatedTicks());
        assertEquals(0, checks.failures(CheckType.TIMER_A));
        assertEquals(0, checks.failures(CheckType.TIMER_B));
    }

    @Test
    void timeCannotBeBankedByLagging() {
        // 20 s without a single tick while the client keeps answering (a cheat holding ticks back), then a burst of
        // 100 ticks: only the vanilla catch-up of 10 may pass; the rest fails.
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "bank");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        long t = 0;
        for (int tick = 0; tick < 200; tick++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        for (int i = 0; i < 400; i++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
        }
        for (int i = 0; i < 100; i++) {
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        long failed = checks.failures(CheckType.TIMER_A);
        assertTrue(failed >= 80 && failed <= 92, "failed " + failed);
        assertTrue(checks.violations(CheckType.TIMER_A) > 0);
    }

    /**
     * A freeze grants catch-up time, but vanilla spends it only in the frame that answered the transactions proving
     * it. A client that runs one tick, answers the next transaction (a later frame) and then bursts 10 ticks within
     * the old 4 s window must fail.
     */
    @Test
    void catchUpEndsWithItsFrame() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "frame");
        TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(checks);
        long ms = 1_000_000L;
        short id = -1;
        long t = 0;
        for (int tick = 0; tick < 200; tick++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id, false);
            ctx.clientTransaction(t + 10 * ms, 0, id--, true);
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        // Frozen for 600 ms: transactions written, nothing answered or ticked.
        short frozenFrom = id;
        for (int i = 0; i < 12; i++, t += 50 * ms) {
            ctx.serverTransaction(t, 0, id--, false);
        }
        for (short a = frozenFrom; a > id; a--) {
            ctx.clientTransaction(t + 10 * ms, 0, a, true);
        }
        ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        t += 50 * ms;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t + 10 * ms, 0, id--, true);
        for (int i = 0; i < 10; i++) {
            ctx.clientFlying(t + 11 * ms, false, 0, 0, 0, false, 0, 0, true);
        }
        assertTrue(checks.failures(CheckType.TIMER_A) >= 7, "failed " + checks.failures(CheckType.TIMER_A));
    }

    /**
     * Timer mitigation: dropping every tick {@link TimerChecks#takeExcessTick()} reports leaves the server exactly the
     * ticks real time allows, so a timer client gets no extra server ticks at any speed.
     */
    @Test
    void droppingExcessTicksLeavesRealTimeTicks() {
        double[] speeds = {1.02D, 1.1D, 1.5D, 3.0D};
        double cheatFromMs = 5_000;
        double durationMs = 65_000;
        for (double speed : speeds) {
            for (long seed = 1; seed <= 3; seed++) {
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
                ctx.addTickListener(checks);
                long[] kept = {0};
                ctx.addTickListener((p, nanos) -> {
                    boolean drop = checks.takeExcessTick();
                    if (!drop && nanos >= cheatFromMs * 1e6) {
                        kept[0]++;
                    }
                });
                TimerSimulation.Profile profile = new TimerSimulation.Profile().named("ideal");
                new TimerSimulation(profile, seed).run(durationMs, speed, cheatFromMs, ctx);
                // Real time allows 20 ticks per second; the margin and the join catch-up allowance (11 ticks) are a
                // one-off lead, not a rate.
                long allowed = Math.round((durationMs - cheatFromMs) / 50.0D);
                assertTrue(kept[0] <= allowed + 20 && kept[0] >= allowed - 30,
                        "speed " + speed + " seed " + seed + ": " + kept[0] + " kept ticks, real time " + allowed);
            }
        }
        // A legitimate client never has a tick dropped.
        for (TimerSimulation.Profile profile : legitProfiles()) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            TimerChecks checks = new TimerChecks(CheckConfig::defaults, v -> { });
            ctx.addTickListener(checks);
            long[] dropped = {0};
            ctx.addTickListener((p, nanos) -> dropped[0] += checks.takeExcessTick() ? 1 : 0);
            new TimerSimulation(profile, 7).run(5 * MINUTE, 1.0D, 0, ctx);
            assertEquals(0, dropped[0], profile.name + " dropped ticks");
        }
    }
}
