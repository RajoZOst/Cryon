package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TimerA for 1.9+ clients: a 1.8.8 server ticks the player for every flying packet, so one that is no tick of the
 * client and that neither the client nor its translator sends is an extra tick.
 */
final class ExtraTicks {

    /**
     * ViaVersion's idle filler comes when no flying packet came for its 50 ms, counted from at most this long ago
     * ({@code MovementTracker}: 20 packets behind).
     */
    private static final long FILLER_LIMIT_NANOS = 1_000_000_000L;
    /** How far the filler's count may run ahead of its arrival: the steps of the clocks ({@code currentTimeMillis}). */
    private static final long FILLER_SLACK_NANOS = 50_000_000L;
    /** One use rotation per right click of a hand: at most 50 per second over the bank (drag clicking). */
    private static final long USE_COST_NANOS = 20_000_000L;
    private static final long USE_BANK_NANOS = 1_000_000_000L;
    /** Use rotations while the client certainly uses an item already: a use of each hand may still have been its start. */
    private static final int USES_AT_START = 2;

    private final FastTicks timer;

    /** When ViaVersion's idle filler may come next, as far as this server saw the flying packets. */
    private long fillerNext;
    private boolean fillerCounted;
    /** Schedule of the use rotations, {@link #USE_COST_NANOS} each. */
    private long useTime = Long.MIN_VALUE;
    private boolean using;
    private long usingSince;
    private int usesWhileUsing;
    /** {@link PlayerContext#teleportAnswers} at the last packet of {@link #ownGround}. */
    private long groundAfterAnswer;

    ExtraTicks(FastTicks timer) {
        this.timer = timer;
    }

    /**
     * A flying packet passed ViaVersion ({@code MovementTracker.incrementIdlePacket}): the client's, a use rotation or
     * the filler itself. It counts from ViaVersion's clock at the packet, which is no earlier than the write of the
     * transaction the client answered last: {@link #fillerNext} is never later than ViaVersion's own, however the path
     * between ViaVersion and this server delays or clumps the packets.
     */
    void flyingSeen(LatencyTracker latency) {
        if (latency.ackedSequence() == 0) {
            return;
        }
        long least = latency.lastAckNanos() - latency.lastRttNanos() - FILLER_LIMIT_NANOS;
        fillerNext = fillerCounted ? Math.max(fillerNext + TickRate.NORMAL_NANOS, least) : least;
        fillerCounted = true;
    }

    /**
     * A status-only packet that left onGround as it was, from a client that skips idle ticks. The client sends none
     * (1.9-1.21.1: only when its ground changed; 1.21.2+: when it begins or stops to touch a wall), and ViaVersion's
     * filler only comes when no flying packet came for its 50 ms.
     */
    void onIdlePacket(PlayerContext player, long nanos, boolean onGround) {
        boolean hidden = player.idleFillerHidden();
        long ahead = fillerCounted ? fillerNext - nanos : 0L;
        if (!hidden && (ahead <= FILLER_SLACK_NANOS || Protocols.sendsTickEnd(player.protocol()))) {
            flyingSeen(player.latency());
        } else if (player.serverProtocol() == Protocols.V1_8 && !ownGround(player, onGround)) {
            timer.fail(player, FastTicks.FULL_WEIGHT_AT_MS, hidden ? "a status-only packet that changes nothing"
                    : String.format("a status-only packet that changes nothing, %.0fms before the translator's",
                            ahead / 1e6));
        }
    }

    /**
     * The client's own after all, once per answer. The first tick after a teleport ends in the same place, in the air as
     * it has no motion yet, and its packet passes for the answer to the next teleport there. The tick after that finds
     * the ground again, which only looks like the one reported before the teleports.
     */
    private boolean ownGround(PlayerContext player, boolean onGround) {
        long answers = player.teleportAnswers();
        if (!onGround || answers == groundAfterAnswer
                || player.teleportAnswerDoubt() != ClientTick.ANSWER_OR_NEXT_TICK) {
            return false;
        }
        groundAfterAnswer = answers;
        return true;
    }

    void onItemUse(PlayerContext player, boolean begins) {
        if (begins && !using) {
            usingSince = player.latency().sentSequence();
            usesWhileUsing = 0;
        }
        using = begins;
    }

    /**
     * 1.17+: the position-and-look packet of a use. A client that is using an item (it has processed everything the
     * server wrote before that use began) starts no other use, and no one clicks more often than
     * {@link #USE_COST_NANOS} allows for long.
     */
    void onUseRotation(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        flyingSeen(latency);
        long acked = latency.ackedSequence();
        if (acked == 0) {
            return;
        }
        long next = Math.max(useTime + USE_COST_NANOS,
                latency.lastAckNanos() - latency.lastRttNanos() - USE_BANK_NANOS);
        boolean busy = using && acked > usingSince && ++usesWhileUsing > USES_AT_START;
        if (!busy && next <= nanos) {
            useTime = next;
        } else if (player.serverProtocol() == Protocols.V1_8) {
            timer.fail(player, 0.0D, busy ? "a use while it is using an item"
                    : String.format("uses %.0fms ahead of 50 per second", (next - nanos) / 1e6));
        }
    }
}
