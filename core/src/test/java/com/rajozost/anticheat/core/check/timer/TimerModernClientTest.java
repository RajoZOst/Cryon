package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.timer.ModernTimerSimulation.Config;
import com.rajozost.anticheat.core.check.timer.ModernTimerSimulation.Mode;
import com.rajozost.anticheat.core.check.timer.ModernTimerSimulation.Result;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TimerA-C against 1.9-1.21 clients ({@link ModernTimerSimulation}): legitimate ones of every kind fail nothing, and
 * each way to run fewer, more or bundled ticks is confirmed for each of them.
 */
class TimerModernClientTest {

    private static final long MS = 1_000_000L;

    /** Protocol, ViaVersion's idle filler seen, 1.21.2+ tick end. */
    private static final int[][] CLIENTS = {
            {110, 0, 0}, {340, 0, 0}, {340, 1, 0}, {765, 0, 0}, {767, 0, 0}, {767, 1, 0}, {774, 0, 0}, {774, 0, 1}};

    private static Config client(int[] kind) {
        Config c = new Config();
        c.protocol = kind[0];
        c.filler = kind[1] == 1;
        c.tickEnd = kind[2] == 1;
        return c;
    }

    @Test
    void legitClientsFailNothing() {
        double[][] nets = {{2, 0}, {40, 10}, {80, 40}, {150, 80}};
        double[] frames = {240, 60, 12, 5};
        long seed = 1;
        for (int[] kind : CLIENTS) {
            for (double[] net : nets) {
                for (double fps : frames) {
                    Config c = client(kind);
                    c.pingMs = net[0];
                    c.jitterMs = net[1];
                    c.fps = fps;
                    c.usesPerSecond = 3;
                    c.teleportPerSecond = 0.2D;
                    // By turns: freezes, uplink stalls, and a stalled path or main thread behind ViaVersion.
                    c.freezePerSecond = seed % 2 == 0 ? 0.1D : 0.0D;
                    c.stallPerSecond = seed % 3 == 0 ? 0.05D : 0.0D;
                    c.serverStallPerSecond = seed % 5 < 2 ? 0.1D : 0.0D;
                    c.fillerLate = seed % 5 == 0;
                    Result r = ModernTimerSimulation.run(c, seed++);
                    assertEquals(0L, r.failed(), c + ": " + r);
                }
            }
        }
    }

    /** A frame of 0.3 s in a fight answers dozens of transactions: its catch-up ticks still fit in it. */
    @Test
    void aFreezeUnderManyTransactionsFailsNothing() {
        for (int[] kind : CLIENTS) {
            for (int perTick : new int[]{3, 6, 10}) {
                Config c = client(kind);
                c.transactionsPerTick = perTick;
                c.freezePerSecond = 0.3D;
                c.freezeMinMs = 200;
                c.freezeMaxMs = 900;
                for (long seed = 1; seed <= 3; seed++) {
                    Result r = ModernTimerSimulation.run(c, seed);
                    assertEquals(0L, r.failed(), perTick + " a tick, " + c + ": " + r);
                }
            }
        }
    }

    /**
     * Behind a proxy with ViaVersion the version comes after the join. Until then the packets that ViaVersion writes for
     * skipped ticks count as the client's, so a freeze while it loads the world leaves it far ahead of its own ticks:
     * neither that lead nor the failures it gave count once the version is known.
     */
    @Test
    void aFreezeBeforeTheVersionIsNamedFailsNothing() {
        for (int protocol : new int[]{110, 340, 767}) {
            for (long seed = 1; seed <= 60; seed++) {
                Config c = behindProxy(protocol, seed);
                c.fps = seed % 2 == 0 ? 200 : 12;
                c.jitterMs = 40;
                c.freezePerSecond = 0.6D;
                c.freezeMinMs = 200;
                c.freezeMaxMs = 700;
                c.seconds = 20;
                c.standsTicks = 1;
                c.modes = new Mode[]{Mode.WALK, Mode.SPRINT, Mode.SPRINT_JUMP};
                Result r = ModernTimerSimulation.run(c, seed);
                assertEquals(0L, r.failed(), "named after " + c.namedAfterMs + " ms, seed " + seed + ", " + c + ": " + r);
            }
        }
    }

    private static Config behindProxy(int protocol, long seed) {
        Config c = client(new int[]{protocol, 1, 0});
        c.namedAfterMs = 100 + seed * 997 % 1900;
        c.pingMs = 20 + seed * 37 % 200;
        return c;
    }

    @Test
    void aFastTimerIsCaughtWhenTheVersionIsNamedLate() {
        for (int protocol : new int[]{110, 340, 767}) {
            for (long seed = 1; seed <= 5; seed++) {
                Config c = behindProxy(protocol, seed);
                c.timer = 1.05D;
                c.cheatFromMs = 0;
                Result r = ModernTimerSimulation.run(c, seed);
                assertTrue(r.caughtAfter >= 0 && r.caughtAfter <= 40, c + ": " + r);
            }
        }
    }

    private static void caught(String cheat, double withinSeconds, Consumer<Config> with) {
        for (int[] kind : CLIENTS) {
            Config c = client(kind);
            with.accept(c);
            for (long seed = 1; seed <= 2; seed++) {
                Result r = ModernTimerSimulation.run(c, seed);
                assertTrue(r.caughtAfter >= 0 && r.caughtAfter <= withinSeconds, cheat + ", " + c + ": " + r);
            }
        }
    }

    @Test
    void slowTimerIsCaught() {
        caught("timer 0.9 sprinting", 20, c -> {
            c.timer = 0.9D;
            c.modes = new Mode[]{Mode.SPRINT};
        });
        caught("timer 0.8 sprint jumping", 25, c -> {
            c.timer = 0.8D;
            c.modes = new Mode[]{Mode.SPRINT_JUMP};
        });
        caught("timer 0.8", 60, c -> c.timer = 0.8D);
    }

    /**
     * Standing still sends nothing for up to a second, like a freeze, but the client answers meanwhile: its timer does
     * not dip afterwards (1.9-1.12.1), so there is no slowness to allow for.
     */
    @Test
    void standingStillDoesNotHideASlowTimer() {
        caught("timer 0.9", 40, c -> c.timer = 0.9D);
        caught("3 ticks at 0.45x, 5 at 1.5x", 100, c -> c.pattern = new double[][]{{35, 1.0D}, {3, 0.45D}, {5, 1.5D}});
    }

    /** A right click gives TimerB a tick back only when nothing shows that its tick sent a packet of its own. */
    @Test
    void usesDoNotHideASlowTimer() {
        caught("timer 0.8 with 10 uses a second", 60, c -> {
            c.timer = 0.8D;
            c.usesPerSecond = 10;
        });
    }

    @Test
    void fastTimerIsCaught() {
        caught("timer 1.05", 20, c -> c.timer = 1.05D);
    }

    /** Slow ticks paid back by fast ones (TickBase charge, balance abuse): the balance never grows, the bursts do. */
    @Test
    void balancedTimersAreCaught() {
        Mode[] fight = {Mode.SPRINT, Mode.SPRINT_JUMP, Mode.WALK, Mode.TURN};
        caught("6 ticks at 0.67x, 10 at 1.43x", 20, c -> {
            c.modes = fight;
            c.pattern = new double[][]{{20, 1.0D}, {6, 0.67D}, {10, 1.43D}};
        });
        caught("27 ticks at 0.9x, 3 at 5x", 20, c -> {
            c.modes = fight;
            c.pattern = new double[][]{{27, 0.9D}, {3, 5.0D}};
        });
    }

    /** Ticks held back while standing still are no lag: the answers show that the frames ran. */
    @Test
    void ticksBankedWhileIdleAreCaught() {
        caught("10 ticks at once after standing still", 60, c -> {
            c.burst = 10;
            c.modes = new Mode[]{Mode.IDLE, Mode.SPRINT, Mode.SPRINT_JUMP};
        });
        caught("10 ticks at once after standing still, 6 transactions a tick", 60, c -> {
            c.burst = 10;
            c.modes = new Mode[]{Mode.IDLE, Mode.SPRINT, Mode.SPRINT_JUMP};
            c.transactionsPerTick = 6;
        });
    }

    /** Packets that are no tick of the client still tick the player on the server. */
    @Test
    void extraPlayerTicksAreCaught() {
        caught("one status-only packet more per tick", 5, c -> c.statusSpam = 1.0D);
        caught("4 status-only packets more a second", 10, c -> c.statusSpam = 0.2D);
        for (int[] kind : CLIENTS) {
            if (kind[0] < 756) {
                continue;
            }
            for (boolean uses : new boolean[]{true, false}) {
                Config c = client(kind);
                c.useSpam = 3.0D;
                c.useSpamUses = uses;
                Result r = ModernTimerSimulation.run(c, 1);
                assertTrue(r.caughtAfter >= 0 && r.caughtAfter <= 10, c + ": " + r);
            }
        }
    }

    // ---- TimerA on idle packets and uses ------------------------------------------------------------------------

    private final List<Violation> raised = new ArrayList<>();
    private final TimerChecks timer = new TimerChecks(CheckConfig::defaults, raised::add);
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private long t = 1000 * MS;
    private short tx;

    private void join(int protocol) {
        ctx.addListeners(timer);
        ctx.clientVersion(0, protocol);
        ctx.clientViaSettings(0, ViaSettings.DEFAULTS);
        ctx.serverJoinGame(0, 1);
        ctx.serverHealth(0, 10.0F, 20);
        ctx.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
        frames(20);
    }

    /** The client stands still: it answers, and sends no flying packet. */
    private void frames(int ticks) {
        for (int i = 0; i < ticks; i++) {
            ctx.serverTransaction(t, 0, --tx, false);
            ctx.clientTransaction(t + 20 * MS, 0, tx, true);
            t += 50 * MS;
        }
    }

    private void use() {
        ctx.clientUseRotation(t, 0.5D, 64.0D, 0.5D, 0F, 0F, true);
        ctx.traceItemUse(t, ConnectionEvents.USE_CONSUME);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private long failed(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void eatingWithStatusOnlyPacketsFails() {
        join(340);
        use();
        frames(4);
        for (int i = 0; i < 28; i++) {
            ctx.clientFlying(t, false, 0, 0, 0, false, 0F, 0F, true);
        }
        ctx.serverSetSlot(t, 0, 36);
        assertEquals(28, timer.excessTicks());
    }

    /**
     * A server that holds a player with a teleport per tick to one place. The tick after the first answer ends there as
     * well, still without motion and so in the air, and its packet passes for the answer to the second teleport. The
     * next tick lands and says so, but only once.
     */
    @Test
    void aPlayerHeldByTeleportsLandsWithAPacketOfItsOwn() {
        join(404);
        ctx.clientFlying(t, true, 0.7D, 64.0D, 0.5D, true, 5F, 0F, true);
        ctx.serverTransaction(t, 0, --tx, false);
        ctx.serverPlayerPosLook(t, 0.5D, 64.0D, 0.5D, 0F, 0F, HEAD);
        ctx.serverTransaction(t + 50 * MS, 0, --tx, false);
        ctx.serverPlayerPosLook(t + 50 * MS, 0.5D, 64.0D, 0.5D, 0F, 0F, HEAD);
        t += 120 * MS;
        ctx.clientTransaction(t, 0, (short) (tx + 1), true);
        ctx.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, 5F, 0F, false);
        ctx.clientTransaction(t, 0, tx, true);
        ctx.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, 9F, 0F, false);
        assertEquals(2, ctx.teleportAnswers());
        ctx.clientFlying(t, false, 0, 0, 0, false, 0F, 0F, true);
        assertEquals(0, timer.excessTicks(), raised.toString());
        ctx.clientFlying(t, false, 0, 0, 0, false, 0F, 0F, true);
        assertEquals(1, timer.excessTicks());
    }

    /** The relative rotation bits of an {@code S08}: the client keeps its own. */
    private static final int HEAD = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;

    @Test
    void eatingWithMoreUsesFails() {
        join(765);
        use();
        frames(4);
        for (int i = 0; i < 28; i++) {
            use();
        }
        ctx.serverSetSlot(t, 0, 36);
        assertTrue(timer.excessTicks() >= 25, "extra player ticks: " + timer.excessTicks());
    }

    /**
     * Legit: the client did not know yet that it may eat (its food was full in its view), so the held key started the
     * use on the server first and the client's own a round trip later. Nor does an eater who starts again fail.
     */
    @Test
    void aUseTheClientStartsLaterIsNoExtraTick() {
        join(765);
        for (int meal = 0; meal < 5; meal++) {
            use();
            ctx.serverTransaction(t, 0, --tx, false);
            use();
            ctx.clientTransaction(t + 100 * MS, 0, tx, true);
            t += 150 * MS;
            use();
            frames(28);
            ctx.serverSetSlot(t, 0, 36);
        }
        assertEquals(0, raised.size(), raised.toString());
    }

    /**
     * A 1.9+ client answers a teleport with onGround false and keeps its own: the next idle packet is still idle, with
     * either (ViaVersion up to 5.13.0 repeats the answer's). Except where it stood when it answered: its next tick has
     * no motion left to touch the ground with and is too short for a position, so the client itself sends the answer's.
     */
    @Test
    void anIdlePacketAfterATeleportIsNoTick() {
        PlayerContext proxied = new PlayerContext(UUID.randomUUID(), "t");
        long[] idle = {0};
        proxied.addListeners((PlayerContext.IdlePacketListener) (player, nanos, onGround) -> idle[0]++);
        proxied.clientVersion(0, 340);
        proxied.serverJoinGame(0, 1);
        proxied.clientFlying(MS, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
        proxied.clientFlying(50 * MS, false, 0, 0, 0, false, 0F, 0F, true);
        assertEquals(1, idle[0]);
        proxied.serverPlayerPosLook(60 * MS, 0.5D, 64.0D, 0.5D, 0F, 0F, 0);
        proxied.clientFlying(90 * MS, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, false);
        assertEquals(1, proxied.teleportAnswers());
        proxied.clientFlying(100 * MS, false, 0, 0, 0, false, 0F, 0F, true);
        assertEquals(2, idle[0]);
        proxied.clientFlying(110 * MS, false, 0, 0, 0, false, 0F, 0F, false);
        assertEquals(2, idle[0]);
        proxied.serverPlayerPosLook(120 * MS, 5.5D, 64.0D, 0.5D, 0F, 0F, 0);
        proxied.clientFlying(130 * MS, true, 5.5D, 64.0D, 0.5D, true, 0F, 0F, false);
        assertEquals(2, proxied.teleportAnswers());
        proxied.clientFlying(135 * MS, false, 0, 0, 0, false, 0F, 0F, false);
        assertEquals(3, idle[0]);
        // Its ground changed: a tick of its own.
        proxied.clientFlying(140 * MS, true, 5.6D, 64.0D, 0.5D, false, 0F, 0F, true);
        proxied.clientFlying(190 * MS, false, 0, 0, 0, false, 0F, 0F, false);
        assertEquals(3, idle[0]);
        // 1.8 sends one in every idle tick.
        PlayerContext old = new PlayerContext(UUID.randomUUID(), "t");
        old.addListeners((PlayerContext.IdlePacketListener) (player, nanos, onGround) -> idle[0]++);
        old.clientFlying(MS, false, 0, 0, 0, false, 0F, 0F, false);
        old.clientFlying(50 * MS, false, 0, 0, 0, false, 0F, 0F, false);
        assertEquals(3, idle[0]);
    }
}
