package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.function.Supplier;

/**
 * TimerA (client ticks faster than 20 per second, {@link FastTicks}) and TimerB (slower, {@link SlowTicks}). Runs on the
 * player's network thread and sees exactly one call per client tick: teleport answers are not ticks and never reach it
 * (client reference M1, M4). See {@code docs/checks/timer.md}.
 *
 * <p><b>The client's clock.</b> The client answers a transaction no earlier than the server wrote it, and every flying
 * packet that arrives after that answer (same TCP stream) was produced after it. So {@code clock}, the write time of the
 * latest answered transaction, is a lower bound on the client's time when the current tick ran, however long the uplink
 * delayed or clumped the flying packets. Arrival time is an upper bound.
 *
 * <p><b>Clients that skip idle ticks</b> (1.9-1.21.1 through ViaVersion) only look slower for it, so TimerA needs nothing
 * else. TimerB judges only ticks that the client's own motion proves came right after the previous packet
 * ({@link TickGaps#exactFall}, {@link TickGaps#adjacentInFreeFall}, {@code movedEveryTick}). A translator's own
 * status-only packets are not the client's ticks and never reach it. <b>1.21.2+</b>: every tick ends with a flying
 * packet, but ViaVersion counts a teleport answer and the packet before a use as that tick's movement, so TimerB gives
 * a tick back for each.
 *
 * <p><b>Modern servers</b> read the client's own {@code CLIENT_TICK_END}: nothing is given back. Ticks are as long as
 * {@code /tick} makes them ({@link TickRate}): TimerA counts the shortest length the client may run, TimerB the longest,
 * and a change starts both again as a join does. So does the version a proxy names after the join: until then the
 * translator's packets for skipped ticks counted as the client's.
 */
public final class TimerChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.TeleportAnswerListener, PlayerContext.TransactionListener, PlayerContext.UseRotationListener,
        PlayerContext.IdlePacketListener, PlayerContext.ItemUseListener {

    /**
     * How fast the lowest round trip may rise again per tick (2 ms per second). It starts at 0: right after join the
     * downlink is full of chunks while the uplink is fast, so the first round trips say nothing about the uplink.
     */
    private static final long LOWEST_RTT_RISE_NANOS = 100_000L;
    /** {@link #certainRtt}: on a line with more jitter than ping, short round trips are this far apart. */
    private static final long RTT_WINDOW_NANOS = 60_000_000_000L;

    private final TickLength length = new TickLength();
    private final FastTicks fast = new FastTicks(sub(CheckType.TIMER_A), length);
    private final SlowTicks slow = new SlowTicks(sub(CheckType.TIMER_B), length);
    private final ExtraTicks extra = new ExtraTicks(fast);
    /** Whether a tick of a client that skips idle ticks certainly came right after the previous one (TimerB). */
    private final TickGaps gaps = new TickGaps();
    private long gapAnswers;
    private int gapRespawns;
    /** {@code UseTicks.stillUseRotations} already given back to TimerB. */
    private long seenUseTicks;
    private int seenRateChanges;
    /** The release the ticks so far were counted as. */
    private int protocol = Protocols.V1_8;

    private boolean started;
    private long lastTickNanos;
    private long lastAckNanos;
    private long lowestRtt;
    private final MinWindow rtts = new MinWindow(RTT_WINDOW_NANOS);
    /** 1.9+: the longest frame that may have ended since the last tick, by its answers. */
    private long longestFrame;
    private long evaluatedTicks;

    public TimerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.TIMER_A, CheckType.TIMER_B);
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
                                 float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        if (player.skipsTicks()) {
            extra.flyingSeen(player.latency());
        } else if (player.tickEndReported() && player.serverProtocol() == Protocols.V1_8) {
            slow.giveBack(TickRate.NORMAL_NANOS);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        fast.excessTick = false;
        boolean proven = followsPrevious(player);
        TickRate rate = player.tickRate();
        if (rate != null && rate.changes() != seenRateChanges) {
            seenRateChanges = rate.changes();
            length.shortest = rate.shortest();
            length.longest = rate.longest();
            restart();
        }
        if (player.protocol() != protocol) {
            protocol = player.protocol();
            restart();
        }
        long gap = nanos - lastTickNanos;
        lastTickNanos = nanos;
        LatencyTracker latency = player.latency();
        if (latency.ackedSequence() == 0) {
            // No answered transaction yet: no lower bound on the client's clock.
            return;
        }
        long ack = latency.lastAckNanos();
        if (ack != lastAckNanos) {
            lastAckNanos = ack;
            rtts.add(nanos, latency.lastRttNanos());
            fast.frames.onFirstTick(nanos, nanos - ack, gap);
        }
        long rtt = latency.lastRttNanos();
        long clock = ack - rtt;
        lowestRtt = Math.min(rtt, lowestRtt + LOWEST_RTT_RISE_NANOS);
        if (!started) {
            started = true;
            fast.start(clock, latency.ackedSequence());
            slow.start(player.protocol(), nanos, clock);
            return;
        }
        evaluatedTicks++;
        long room = fast.frames.floor(nanos);
        fast.onTick(player, nanos, clock, certainRtt(nanos, room), room);
        slow.onTick(player, nanos, gap, frozen(player, nanos, ack), clock, room, proven);
        longestFrame = 0L;
    }

    private void restart() {
        started = false;
        fast.frames.restart();
        slow.restart();
    }

    /** For at most how long the client stood still before this tick. Idle ticks send nothing, but it still answers. */
    private long frozen(PlayerContext player, long nanos, long ack) {
        return player.skipsTicks() ? Math.max(longestFrame, nanos - ack) : Long.MAX_VALUE;
    }

    /**
     * The round trip that TimerA takes half of as certain. A client at 20 fps or less may run a tick a whole tick late,
     * which is the margin, so there half of it must be: the lowest of the last minute. Shorter frames leave room for a
     * line's jitter to lift the lowest one for a while.
     */
    private long certainRtt(long nanos, long room) {
        return room < length.longest ? lowestRtt : Math.min(lowestRtt, rtts.min(nanos));
    }

    /** The client certainly ran no tick between the previous packet and this one. */
    private boolean followsPrevious(PlayerContext player) {
        boolean skips = player.skipsTicks();
        if (skips) {
            extra.flyingSeen(player.latency());
        }
        boolean reset = player.teleportAnswers() != gapAnswers || player.respawns() != gapRespawns;
        gapAnswers = player.teleportAnswers();
        gapRespawns = player.respawns();
        gaps.onTick(skips, player.protocol(), player.self(), 0, reset);
        boolean moved = player.spans().movedEveryTick();
        long uses = player.uses().stillUseRotations();
        if (uses != seenUseTicks) {
            if (!skips && !moved) {
                slow.giveBack((uses - seenUseTicks) * TickRate.NORMAL_NANOS);
            }
            seenUseTicks = uses;
        }
        return !skips || moved || gaps.exactFall() || gaps.adjacentInFreeFall();
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (Protocols.newerThan18(player.protocol())) {
            longestFrame = Math.max(longestFrame, fast.frames.onAnswer(nanos, rttNanos, lowestRtt));
        }
    }

    @Override
    public void onIdlePacket(PlayerContext player, long nanos, boolean onGround) {
        extra.onIdlePacket(player, nanos, onGround);
    }

    @Override
    public void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch) {
        extra.onUseRotation(player, nanos);
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        extra.onItemUse(player, kind == ConnectionEvents.USE_CONSUME || kind == ConnectionEvents.USE_BOW);
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        extra.onItemUse(player, false);
    }

    /**
     * Network thread, right after the flying packet that ran {@link #onClientTick}: true (once) if that tick was one more
     * than the client's real time allows (it failed TimerA). Timer mitigation drops such a packet before the server
     * handles it, so the server runs exactly as many player ticks as real time allows. TimerA already does not count the
     * tick, so a client that then slows down is not judged slow for the dropped ticks.
     */
    public boolean takeExcessTick() {
        boolean excess = fast.excessTick;
        fast.excessTick = false;
        return excess;
    }

    /**
     * Player ticks beyond real time since the session started: each one failed TimerA. Mostly client ticks (which timer
     * mitigation may drop); from a 1.9+ client also packets that are no ticks of its own ({@link ExtraTicks}).
     */
    public long excessTicks() {
        return fast.excessTicks;
    }

    public long evaluatedTicks() {
        return evaluatedTicks;
    }

    /** Largest TimerA lead over real time seen, after catch-up allowance (nanos; negative = always behind). */
    public long maxAheadNanos() {
        return fast.maxAhead;
    }

    /** Largest sustained TimerB balance seen (nanos). */
    public long maxSlowNanos() {
        return slow.maxSlow;
    }
}
