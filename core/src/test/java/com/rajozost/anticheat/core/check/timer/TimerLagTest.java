package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.timer.ModernTimerSimulation.Mode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Lag and low frame rates never cause a Timer mitigation (#34). A tick that fails TimerA is kept from the server
 * ({@code mitigation.timer-drop}), a confirmed TimerA sets back and a confirmed TimerB weakens the player's hits, so here
 * no tick of a legitimate client may fail either one, for every kind of client and at every frame rate.
 */
class TimerLagTest {

    /** At 20 every frame runs a tick, below it some frames run several. */
    private static final double[] FPS = {144, 60, 30, 20, 13, 10, 7, 5};

    /** A line and what the PC does on it: ping and jitter (ms, each way), lost segments, hitches and stalls a second. */
    private static final class Line {
        final String name;
        double ping = 20;
        double jitter = 2;
        double loss;
        double hitches;
        double stalls;

        Line(String name) {
            this.name = name;
        }
    }

    private static List<Line> lines() {
        List<Line> list = new ArrayList<>();
        list.add(new Line("steady"));
        Line jitter = new Line("jitter");
        jitter.ping = 150;
        jitter.jitter = 80;
        list.add(jitter);
        Line shortLine = new Line("more jitter than ping");
        shortLine.ping = 3;
        shortLine.jitter = 50;
        list.add(shortLine);
        Line resends = new Line("lost segments");
        resends.ping = 60;
        resends.jitter = 10;
        resends.loss = 0.01D;
        list.add(resends);
        Line hitches = new Line("hitches");
        hitches.hitches = 0.2D;
        list.add(hitches);
        Line stalls = new Line("stalls");
        stalls.stalls = 0.1D;
        list.add(stalls);
        Line all = new Line("everything");
        all.ping = 100;
        all.jitter = 60;
        all.loss = 0.005D;
        all.hitches = 0.1D;
        all.stalls = 0.05D;
        list.add(all);
        return list;
    }

    /** What went wrong in one session, or null. */
    private static String judge(String session, long failedA, long failedB, long dropped, long confirmed) {
        return failedA + failedB + dropped + confirmed == 0 ? null : String.format("%s: A %d, B %d, %d confirmed, "
                + "%d ticks dropped", session, failedA, failedB, confirmed, dropped);
    }

    /** Clients that send a packet every tick: 1.7, 1.8, and 1.21.11 through ViaVersion or on a modern server. */
    private static String everyTick(String client, TimerSimulation.Profile p, long seed) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "lag");
        if (client.equals("1.7.10")) {
            ctx.clientVersion(0, 5);
        } else if (client.startsWith("1.21.11")) {
            if (client.endsWith("server")) {
                ctx.serverVersion(0, 774);
            }
            ctx.clientVersion(0, 774);
            ctx.clientTickEnd(0);
            p.modern = true;
        }
        long[] seen = new long[2];
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> seen[0] += v.confirmed ? 1 : 0);
        ctx.addListeners(timer);
        ctx.addTickListener((player, nanos) -> seen[1] += timer.takeExcessTick() ? 1 : 0);
        new TimerSimulation(p, seed).run(150_000, 1.0D, 0, ctx);
        return judge(client + " " + p, timer.failures(CheckType.TIMER_A), timer.failures(CheckType.TIMER_B), seen[1],
                seen[0]);
    }

    private static TimerSimulation.Profile profile(Line line, double fps) {
        TimerSimulation.Profile p = new TimerSimulation.Profile().named(line.name + ", " + fps + " fps");
        p.pingMs = line.ping;
        p.jitterMs = line.jitter;
        p.packetLoss = line.loss;
        p.fps = fps;
        p.freezePerSecond = line.hitches;
        p.freezeMaxMs = 800;
        p.uplinkStallPerSecond = line.stalls;
        p.downlinkStallPerSecond = line.stalls;
        p.stallMaxMs = 800;
        return p;
    }

    /** 1.9-1.21.1 through ViaVersion: idle ticks send nothing, or on a proxy ViaVersion's own packet. */
    private static String skipping(int protocol, boolean filler, Line line, double fps, long seed) {
        ModernTimerSimulation.Config c = new ModernTimerSimulation.Config();
        c.protocol = protocol;
        c.filler = filler;
        c.seconds = 150;
        c.pingMs = line.ping;
        c.jitterMs = line.jitter;
        c.packetLoss = line.loss;
        c.fps = fps;
        c.freezePerSecond = line.hitches;
        c.freezeMaxMs = 800;
        c.stallPerSecond = line.stalls;
        c.stallMaxMs = 800;
        ModernTimerSimulation.Result r = ModernTimerSimulation.run(c, seed);
        return judge(line.name + ", " + c, r.failedA, r.failedB, r.dropped, r.flags);
    }

    private static void none(List<String> failed) {
        failed.removeIf(f -> f == null);
        assertEquals(new ArrayList<>(), failed);
    }

    @Test
    void lagNeverMitigatesAClientThatSendsEveryTick() {
        List<String> failed = new ArrayList<>();
        for (String client : new String[]{"1.7.10", "1.8.9", "1.21.11", "1.21.11 on a modern server"}) {
            for (Line line : lines()) {
                for (double fps : FPS) {
                    for (long seed = 1; seed <= 3; seed++) {
                        failed.add(everyTick(client, profile(line, fps), seed));
                    }
                }
            }
        }
        none(failed);
    }

    @Test
    void lagNeverMitigatesAClientThatSkipsIdleTicks() {
        List<String> failed = new ArrayList<>();
        for (int protocol : new int[]{107, 340, 498, 754, 763, 767}) {
            for (Line line : lines()) {
                for (double fps : FPS) {
                    for (long seed = 1; seed <= 3; seed++) {
                        failed.add(skipping(protocol, seed == 3, line, fps, seed));
                    }
                }
            }
        }
        none(failed);
    }

    /**
     * At 20 fps or less a tick can be a whole tick late, as much as the margin. Half of the lowest round trip taken off
     * it was more than such a line's shortest way there and back, whose round trips are all longer: 1 of 36 sessions
     * lost a legitimate tick.
     */
    @Test
    void aLineWithMoreJitterThanPingDropsNoTick() {
        List<String> failed = new ArrayList<>();
        Random random = new Random(34);
        for (long seed = 1; seed <= 200; seed++) {
            Line line = new Line("ping under 12 ms, seed " + seed);
            line.ping = 1 + random.nextInt(12);
            line.jitter = 15 + random.nextInt(65);
            failed.add(everyTick("1.8.9", profile(line, 4 + random.nextInt(17)), seed));
        }
        none(failed);
    }

    /** Seven frames a second, each with two or three ticks: only the first of a frame's ticks was proven a tick. */
    @Test
    void sprintJumpingAtSevenFramesASecondIsNotASlowTimer() {
        List<String> failed = new ArrayList<>();
        for (int protocol : new int[]{340, 498, 754, 763}) {
            for (long seed = 1; seed <= 12; seed++) {
                ModernTimerSimulation.Config c = new ModernTimerSimulation.Config();
                c.protocol = protocol;
                c.fps = 7;
                c.modes = new Mode[]{Mode.SPRINT_JUMP};
                ModernTimerSimulation.Result r = ModernTimerSimulation.run(c, seed);
                failed.add(judge(c + ", seed " + seed, r.failedA, r.failedB, r.dropped, r.flags));
            }
        }
        none(failed);
    }

    /** Frames at an exact rate, as vertical sync or a frame limit gives them. */
    private static String exactFrames(int protocol, double fps, Mode mode, int jumpEvery, long seed) {
        ModernTimerSimulation.Config c = new ModernTimerSimulation.Config();
        c.protocol = protocol;
        c.fps = fps;
        c.fpsJitter = 0;
        c.jitterMs = 1;
        c.modes = new Mode[]{mode};
        c.jumpEvery = jumpEvery;
        ModernTimerSimulation.Result r = ModernTimerSimulation.run(c, seed);
        return judge(mode + " every " + jumpEvery + " ticks, " + c + ", seed " + seed, r.failedA, r.failedB, r.dropped,
                r.flags);
    }

    /**
     * The 12 ticks of a jump take 18 frames at 30 fps, so each one may begin right at its first tick and end with a tick
     * that waited for its frame, over and over.
     */
    @Test
    void jumpingAtAnExactFrameRateIsNotASlowTimer() {
        List<String> failed = new ArrayList<>();
        for (int protocol : new int[]{110, 340, 754, 763}) {
            for (double fps : new double[]{144.0D, 60.0D, 30.0D, 240.0D / 9, 20.0D, 165.0D / 9, 15.0D, 120.0D / 9, 10.0D,
                    60.0D / 9, 144.0D / 22}) {
                for (Mode mode : new Mode[]{Mode.SPRINT_JUMP, Mode.WALK_JUMP, Mode.JUMP}) {
                    for (long seed = 1; seed <= 3; seed++) {
                        failed.add(exactFrames(protocol, fps, mode, 0, seed));
                    }
                }
            }
        }
        none(failed);
    }

    /**
     * The same with a pause after each jump: below 20 fps the client may land in the first tick of a frame and stand
     * still in the frame's other ticks, which send nothing.
     */
    @Test
    void jumpsInStepWithTheFramesAreNotASlowTimer() {
        List<String> failed = new ArrayList<>();
        for (int every = 13; every <= 32; every++) {
            for (double fps : new double[]{30.0D, 16.0D, 12.0D, 10.0D, 60.0D / 7, 175.0D / 22, 60.0D / 8, 165.0D / 23}) {
                for (long seed = 1; seed <= 6; seed++) {
                    failed.add(exactFrames(754, fps, Mode.JUMP, every, seed));
                }
            }
        }
        none(failed);
    }
}
