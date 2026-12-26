package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.FreezeDip;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TimerB: the client runs fewer ticks than its own time asks for. {@code balance} gains the progress of the clock its
 * answers prove and loses a tick and a small leak per tick. The time between two ticks counts at most
 * {@link #CREDIT_NANOS}, so a gap without any tick (death screen, world loading, a frozen window) adds at most two
 * ticks' worth.
 *
 * <p>Answers waiting on the line (a queue, a stall, server lag) hold the clock back: the balance falls by what waits and
 * rises by exactly that when the queue empties. {@code waiting} is the most that can be, how much later than ever before
 * the tick came after the clock, and the balance's floor lies that much deeper. The rule judges the lowest balance over
 * the last {@link #WINDOW_NANOS}: a jump of the clock that the ticks run meanwhile cancel in the same moment is not a
 * slow client.
 *
 * <p>A client that skips idle ticks is judged in stretches of ticks that certainly followed each other, whose losses add
 * up ({@link #stretchEnds}).
 *
 * <p>After a gap that may be a freeze of over 1 s the vanilla timer runs slow for a while ({@link TimerDip}), and the
 * margin is the whole setting; otherwise a share of it ({@link #marginShare}).
 */
final class SlowTicks {

    /** Most time credited between two ticks. */
    private static final long CREDIT_NANOS = 150_000_000L;
    /** Balance removed per tick: tolerates a client up to 1% slow. */
    private static final long LEAK_NANOS = 500_000L;
    /** Lowest balance on a line without a queue. One frame of a client at 5 to 7 fps moves the balance by 150 ms. */
    private static final long FLOOR_NANOS = -150_000_000L;
    /** A legitimate spike of the balance is gone within this much arrival time; a slow client stays up. */
    private static final long WINDOW_NANOS = 150_000_000L;
    /** Share of the margin without a recent freeze. */
    private static final double CALM_MARGIN_SHARE = 0.1D;
    /** The same while a gap is that recent, if the client's timer does not dip ({@link Protocols#steadyTimer}). */
    private static final double NO_DIP_MARGIN_SHARE = 1.0D / 3.0D;
    /** Always for such a client that skips idle ticks: a frame is taken off each of its stretches instead. */
    private static final double STRETCH_MARGIN_SHARE = 0.0D;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_MS = 50.0D;

    private final SubCheck rule;
    private final TickLength length;
    private final TimerDip dip = new TimerDip();

    private long balance;
    private long lastClock;
    /** The least a tick arrived behind the client's clock on this connection: the line without a queue. */
    private long lowestLag;
    /** How much more than {@link #lowestLag} the last tick was behind: the most that waits on the line. */
    private long waiting;
    /** Time before the last read's first tick that was over the credit and may still prove to be an uplink stall. */
    private long uncredited;
    /** The part of {@code waiting} that came with the last tick: it may have been late itself, not only the answers. */
    private long late;
    /** What the client had answered at the last tick: the clock then, and its transaction. */
    private long seenClock;
    private long seenAnswer;
    /** The first tick of this frame was proven, so the balance holds the frame's time and each of its ticks takes one. */
    private boolean frameCounted;
    /** The balance where the current stretch began. */
    private long stretchStart;
    /** The balance before the last proven frame, if it may have run more ticks than the ones that moved. */
    private long beforeFrame = Long.MAX_VALUE;
    private final MinWindow lowest = new MinWindow(WINDOW_NANOS);
    /** Clients that skip idle ticks: how much later than the clock it proves a tick arrives, lowest over 8 s. */
    private final MinWindow lags = new MinWindow(AnswerFrames.WINDOW_NANOS);
    long maxSlow = Long.MIN_VALUE;

    SlowTicks(SubCheck rule, TickLength length) {
        this.rule = rule;
        this.length = length;
    }

    void restart() {
        lowest.restart(WINDOW_NANOS);
        lags.restart(length.scaled(AnswerFrames.WINDOW_NANOS));
    }

    void start(int protocol, long nanos, long clock) {
        lastClock = clock;
        lowestLag = nanos - clock;
        balance = floor();
        stretchStart = balance;
        beforeFrame = Long.MAX_VALUE;
        dip.afterGap(protocol, nanos);
    }

    /** A tick that sent no packet of its own. */
    void giveBack(long nanos) {
        balance = Math.max(floor(), balance - nanos);
    }

    /** What waits on the line comes back into the balance, so it is no slack: a floor that cut it off would lose it. */
    private long floor() {
        return length.scaled(FLOOR_NANOS) - waiting - uncredited;
    }

    /**
     * {@code frozen}: for at most how long the client can have stood still in {@code gap}. {@code room}: how late a tick
     * can be because it waits for the next frame. {@code proven}: the tick came right after the previous packet's.
     */
    void onTick(PlayerContext player, long nanos, long gap, long frozen, long clock, long room, boolean proven) {
        // How much of the last tick's own lateness this one no longer has: time the client spent too.
        long returned = Math.min(late, Math.max(0L, waiting - Math.max(0L, nanos - clock - lowestLag)));
        if (Math.min(gap + returned, frozen) > FreezeDip.GAP_NANOS) {
            dip.afterGap(player.protocol(), nanos);
        }
        lowestLag = Math.min(lowestLag, nanos - clock);
        if (Protocols.newerThan18(player.protocol())) {
            lags.add(nanos, nanos - clock);
        }
        boolean sameFrame = gap <= AnswerFrames.SAME_FRAME_NANOS && clock == seenClock;
        seenClock = clock;
        long answered = seenAnswer;
        seenAnswer = player.latency().ackedSequence();
        if (!sameFrame) {
            frameCounted = proven;
            if (proven) {
                beforeFrame = room >= length.longest ? balance : Long.MAX_VALUE;
            }
        }
        if (!proven) {
            stretchEnds(nanos, clock, room);
            return;
        }
        long progress = Math.max(0L, clock - lastClock);
        long waited = waiting;
        lastClock = player.skipsTicks() ? Math.max(lastClock, clock) : clock;
        waiting = Math.max(0L, nanos - lastClock - lowestLag);
        // The clock's progress is the time since the last tick, less what waits on the line more than before. Only the
        // time is limited: answers that waited come back in full, however many ticks they take.
        long credit = credit(gap, returned, progress, waited);
        if (player.camera().cameraAwayThisTick() || player.lastRespawnSeq() >= answered) {
            // Since the previous tick the camera may have been on another entity (S43), or the client dead or without
            // its new world (S07), and then it sends no flying packets (client reference M1): only this tick is proven,
            // not the time before it.
            credit = Math.min(credit, length.longest);
            uncredited = 0;
            late = 0;
        }
        balance = Math.max(floor(), balance + credit + waited - waiting - length.longest - length.scaled(LEAK_NANOS));
        // Behind a queue the loss shows first when its answers come, and the allowance may have ended by then.
        balance -= dip.absorbs(nanos, gap, waiting > length.scaled(CREDIT_NANOS) ? balance + waiting : balance);
        judge(player, nanos);
    }

    /**
     * Ticks may have been skipped since the previous packet (idle: nothing to send), so the time before this tick proves
     * nothing. What the proven stretches before it lost stays, and the next one starts from the latest the client's
     * clock can have been here, so a stretch never counts time from before it. But it is a tick, and in the frame of a
     * proven one, whose time is counted, it takes its own: a client below 20 fps runs its ticks in such frames.
     *
     * <p>A stretch gains up to {@code room} from a client that is not slow: its first tick ran at once, its last one
     * waited for the next frame. That is no matter of chance at a steady frame rate (at 30 fps every jump of 12 ticks
     * takes 18 frames and begins and ends alike), so that much of a stretch's gain never counts. Nor does its last frame
     * at 20 fps or less: the client may have landed in the frame's first tick and stood still in the others.
     */
    private void stretchEnds(long nanos, long clock, long room) {
        lastClock = Math.max(lastClock, Math.max(clock, nanos - lags.min(nanos)));
        waiting = Math.max(0L, nanos - lastClock - lowestLag);
        uncredited = 0;
        late = 0;
        if (frameCounted) {
            balance -= length.longest;
        }
        if (balance > beforeFrame) {
            balance = beforeFrame;
            frameCounted = false;
        }
        balance = Math.max(floor(), Math.min(balance, Math.max(stretchStart, balance - room)));
        stretchStart = balance;
        lowest.hold(nanos);
        lowest.add(nanos, balance);
        if (rule.settings().enabled) {
            rule.pass();
        }
    }

    private long credit(long gap, long returned, long progress, long waited) {
        long most = length.scaled(CREDIT_NANOS);
        if (gap > AnswerFrames.SAME_FRAME_NANOS) {
            long credit = Math.min(gap, most);
            // The last tick was late on the way, so the client stood still longer than between the two arrivals: the
            // limit holds for both together. What it kept back before the last tick is proven to be the way's now.
            long over = credit + returned - most - uncredited;
            uncredited = Math.min(gap - credit, waiting);
            late = Math.max(0L, waiting - waited);
            return credit - Math.max(0L, over);
        }
        // Ticks in one read with their own answers between them were late on the way: the client did not stand still.
        long proven = Math.min(uncredited, progress);
        uncredited -= proven;
        late -= returned;
        return gap + Math.min(proven, most);
    }

    private double marginShare(PlayerContext player, long nanos) {
        if (!Protocols.steadyTimer(player.protocol())) {
            return dip.over(nanos) ? CALM_MARGIN_SHARE : 1.0D;
        }
        return player.skipsTicks() ? STRETCH_MARGIN_SHARE : dip.over(nanos) ? CALM_MARGIN_SHARE : NO_DIP_MARGIN_SHARE;
    }

    private void judge(PlayerContext player, long nanos) {
        // A balance holds until the next tick: after a longer gap the one from before it still counts, since of the
        // ticks that catch up only the first has come.
        lowest.hold(nanos);
        lowest.add(nanos, balance);
        long behind = lowest.min(nanos);
        maxSlow = Math.max(maxSlow, behind);
        CheckSettings s = rule.settings();
        if (!s.enabled) {
            return;
        }
        long margin = Math.round(s.margin * 1e6 * marginShare(player, nanos));
        if (behind <= margin) {
            rule.pass(s);
            return;
        }
        // Count the missing tick as sent, so every missing tick fails exactly once.
        balance -= length.longest;
        stretchStart -= length.longest;
        beforeFrame -= length.longest;
        lowest.shift(-length.longest);
        double magnitude = (behind - margin) / 1e6;
        rule.failWeighted(player, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT_MS), magnitude,
                String.format("ticks %.0fms behind the client's clock", behind / 1e6));
    }
}
