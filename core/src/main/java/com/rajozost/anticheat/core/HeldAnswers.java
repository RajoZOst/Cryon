package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.HoldRate;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.UplinkClock;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * How far one client's transaction answers are behind its line, and what a client that answers within its window
 * ({@link FreshWindow}) would have shown: at each attack ({@link #date}) and at each tick ({@link #freshSeqAtTick}).
 */
final class HeldAnswers {

    private static final long TICK_NANOS = 50_000_000L;

    private final LatencyTracker latency;
    private final CalmJitter calmJitter = new CalmJitter();
    private final UplinkClock uplink = new UplinkClock();
    /** The attack that just arrived and the latest flying packet, dated by {@link #uplink}. */
    private long arrivalDated;
    private long tickDated;
    /** Ticks on which an answer began to be held beyond the window ({@code AttackResult.heldSerial}). */
    private long heldSerial;
    private boolean heldTick;
    /** Whether pauses come more often in fights than while calm ({@code AttackResult.heldOften}). */
    private final HoldRate holdRate = new HoldRate();
    private boolean pausedTick;

    HeldAnswers(LatencyTracker latency) {
        this.latency = latency;
    }

    /** An attack arrived. {@code everyTick}: a flying packet ends every tick; only such a client keeps the tick clock. */
    void onArrival(long nanos, boolean everyTick) {
        long dated = uplink.onPacketInTick(nanos);
        arrivalDated = everyTick ? dated : nanos;
        if (!everyTick) {
            onSkippingClient(nanos);
        }
    }

    /** An own transaction was answered with this round trip. {@code everyTick}: as in {@link #onArrival}. */
    void onAnswer(long rttNanos, long nanos, boolean everyTick) {
        if (!everyTick && calmJitter.calm(nanos)) {
            // Standing still it sends nothing else: a hold shows when its answers come.
            onWait(nanos, rttNanos, true);
        }
        calmJitter.onAnswer(rttNanos, nanos);
        uplink.onAnswer(nanos, nanos - rttNanos, latency.floorNanos(nanos));
    }

    /** A keep-alive answer arrived: the uplink is not silent. */
    void onUplinkPacket(long nanos) {
        uplink.onPacket(nanos);
    }

    /** A flying packet ended a client tick. */
    void onTick(long nanos) {
        tickDated = uplink.onTick(nanos);
    }

    /** The client hit something it was sent: this second is a fighting one. */
    void onFight(long nanos) {
        calmJitter.onAttack(nanos);
    }

    /** {@link CalmJitter#allowanceNanos}. */
    long calmAllowanceNanos(long nanos, long floor) {
        return calmJitter.allowanceNanos(nanos, floor);
    }

    long heldSerial() {
        return heldSerial;
    }

    boolean heldOften() {
        return holdRate.oftenerThanLine();
    }

    /**
     * The newest own transaction a client that answers within its window had answered by the tick whose flying packet
     * just arrived ({@link #onTick}): at least the acknowledged one.
     */
    long freshSeqAtTick(long nanos) {
        long acked = latency.ackedSequence();
        long fresh = acked;
        long floor = latency.floorNanos(nanos);
        boolean calm = calmJitter.calm(nanos);
        boolean paused = false;
        // Most ticks end here: nothing has waited longer than the smallest window.
        if (floor >= 0 && latency.oldestPendingAgeNanos(nanos) > floor + FreshWindow.freshToleranceNanos) {
            long window = FreshWindow.nanos(latency, calmJitter, nanos, floor);
            long dated = dated(tickDated, nanos, floor + window);
            fresh = Math.max(acked, latency.sequenceSentBy(dated - floor - window));
            // A bad line's window forgets its calm in a long fight and falls back to the unknown one: its calm pauses
            // count from there on, not only those beyond the window it had then.
            paused = fresh > acked || calm && window > FreshWindow.unknownWindowNanos
                    && latency.sequenceSentBy(dated - floor - FreshWindow.unknownWindowNanos) > acked;
        }
        onHold(nanos, calm, fresh > acked, paused);
        return fresh;
    }

    /**
     * A flying packet or an attack of a client that skips idle ticks. No clock tells how many ticks it ran, so nothing
     * is dated, but its holds are counted all the same.
     */
    void onSkippingClient(long nanos) {
        onWait(nanos, latency.oldestPendingAgeNanos(nanos), calmJitter.calm(nanos));
    }

    /** {@link #freshSeqAtTick} without the tick: an answer has waited {@code waited} so far. */
    private void onWait(long nanos, long waited, boolean calm) {
        long floor = latency.floorNanos(nanos);
        boolean held = false;
        boolean paused = false;
        if (floor >= 0 && waited > floor + FreshWindow.freshToleranceNanos) {
            long window = FreshWindow.nanos(latency, calmJitter, nanos, floor);
            held = waited >= floor + window;
            paused = held || calm && window > FreshWindow.unknownWindowNanos
                    && waited >= floor + FreshWindow.unknownWindowNanos;
        }
        onHold(nanos, calm, held, paused);
    }

    private void onHold(long nanos, boolean calm, boolean held, boolean paused) {
        if (held && !heldTick) {
            heldSerial++;
        }
        holdRate.onTick(nanos, calm, paused && !pausedTick);
        pausedTick = paused;
        heldTick = held;
    }

    /**
     * When a packet of the uplink clock's date {@code dated} is judged: at its arrival when the client held an answer
     * beyond {@code allowed} even then, as nothing in the burst shows that it was sent early (a client that holds its
     * answers and leaves out ticks would earn the credit).
     */
    private long dated(long dated, long arrival, long allowed) {
        return dated < arrival && latency.oldestPendingAgeNanos(dated) > allowed ? arrival : dated;
    }

    /**
     * Records in {@code a} how far the client's view was held back when the attack arrived, dated by the uplink clock (a
     * hit that waited in an uplink stall was aimed with the view it had when sent), and where a client with the
     * connection's floor round trip would have shown {@code target} ({@code AttackResult.freshRayDistance}; null: not
     * tracked). Returns the date the attack is judged at.
     */
    long date(PendingAttack a, TrackedPlayer target) {
        a.unknownView();
        long floor = latency.floorNanos(a.nanos);
        a.floor = floor;
        if (floor < 0) {
            return a.nanos;
        }
        long window = FreshWindow.nanos(latency, calmJitter, a.nanos, floor);
        long dated = dated(Math.min(a.nanos, arrivalDated), a.nanos, floor + window);
        a.held = Math.max(0L, latency.oldestPendingAgeNanos(dated) - floor - TICK_NANOS);
        long cutoff = dated - floor - window;
        a.freshSeq = latency.sequenceSentBy(cutoff);
        if (target == null || target.degraded()) {
            return dated;
        }
        a.window = window;
        if (a.freshSeq > a.acked) {
            long oldSeq = latency.sequenceSentBy(cutoff - FreshWindow.interpolationNanos);
            a.freshCount = target.freshView(a.freshSeq, oldSeq, oldSeq <= a.acked, a.fresh,
                    PendingAttack.MAX_FRESH_POINTS);
        }
        return dated;
    }
}
