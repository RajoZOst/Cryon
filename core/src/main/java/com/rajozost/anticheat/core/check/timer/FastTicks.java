package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TimerA: the client has run more ticks than its own time allows. {@code tickTime} advances a tick (less
 * {@link #DRIFT_ALLOWANCE}) per tick and is never below {@code clock}, the latest time the client's answers prove: a
 * client cannot bank time by lagging. Vanilla ({@code Minecraft.Timer}) runs no more than one tick per 50 ms of its own
 * clock, but after a stall it catches up at most 10 ticks in one frame, which first answers the queued transactions. So
 * the time the floor gave back may be spent by that frame's ticks when they would otherwise fail, and what is left then
 * lowers the frame's last tick to the clock the frame proved. A legitimate client's {@code tickTime} is never beyond the
 * tick's arrival; one further ahead than the margin fails and is not counted, so every extra tick fails once.
 */
final class FastTicks {

    /** Ten catch-up ticks plus the fraction the vanilla timer carries over. */
    static final long CATCH_UP_NANOS = 550_000_000L;
    /** {@code Minecraft.Timer} runs at most this many ticks in a frame. */
    private static final int CATCH_UP_TICKS = 10;
    /** Share of each tick forgiven for client clock drift. */
    private static final double DRIFT_ALLOWANCE = 0.001D;
    /**
     * Share of the lowest recent round trip taken off the margin: a legitimate tick arrives at least one uplink after it
     * ran, and the clock lags it by at least one downlink. Half of the round trip is taken as certain.
     */
    private static final double RTT_SHARE = 0.5D;
    /**
     * Added to the margin for the server's read and write timestamps, and for a client that reads its clock for the
     * frame before it handles the packets: a pause in between lets them prove a later time than the ticks have.
     */
    private static final long TIMING_NOISE_NANOS = 3_000_000L;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    static final double FULL_WEIGHT_AT_MS = 50.0D;

    private final SubCheck rule;
    private final TickLength length;
    final AnswerFrames frames;

    private long tickTime;
    /** What the frame that answered transaction {@link #frame} may still catch up, the clock it proved, its ticks. */
    private long catchUp;
    private long frame;
    private long frameClock;
    private int frameTicks;
    /** The last tick failed; see {@link TimerChecks#takeExcessTick}. */
    boolean excessTick;
    long excessTicks;
    long maxAhead = Long.MIN_VALUE;

    FastTicks(SubCheck rule, TickLength length) {
        this.rule = rule;
        this.length = length;
        this.frames = new AnswerFrames(length);
    }

    /** Joining is a stall like any other: the first frame may catch up. */
    void start(long clock, long answer) {
        tickTime = clock;
        frameProves(clock, answer, length.scaled(CATCH_UP_NANOS));
    }

    private void frameProves(long clock, long answer, long lost) {
        catchUp = lost;
        frame = answer;
        frameClock = clock;
        frameTicks = 0;
    }

    /** {@code room}: how late a tick can be because it waits for the next frame ({@link AnswerFrames#floor}). */
    void onTick(PlayerContext player, long nanos, long clock, long lowestRtt, long room) {
        long cost = Math.round(length.shortest * (1.0D - DRIFT_ALLOWANCE));
        long answer = player.latency().ackedSequence();
        long next = tickTime + cost;
        if (answer != frame || ++frameTicks >= CATCH_UP_TICKS) {
            // The frame that caught up is over. Ticks that did not need the grant (high ping) may have left tickTime
            // above the client's clock: down to the one that frame proved; the current tick is not one of its ticks.
            next -= Math.min(catchUp, Math.max(0L, next - frameClock - cost));
            catchUp = 0L;
        }
        if (clock > next) {
            // Behind what its answers prove: the lost time is gone, but for this frame's catch-up ticks.
            long most = Protocols.newerThan18(player.protocol()) ? frames.longest() : length.scaled(CATCH_UP_NANOS);
            frameProves(clock, answer, Math.min(most, clock - next));
            next = clock;
        }
        CheckSettings s = rule.settings();
        // In ticks: a frame can run a tick up to a whole tick late, and the next frame the next one on time.
        long margin = Math.max(length.scaled(Math.round(s.margin * 1e6)), room)
                - Math.round(lowestRtt * RTT_SHARE) + TIMING_NOISE_NANOS;
        if (next - nanos > margin) {
            long use = Math.min(catchUp, next - clock);
            next -= use;
            catchUp -= use;
        }
        tickTime = next;
        long ahead = next - nanos;
        maxAhead = Math.max(maxAhead, ahead);
        if (!s.enabled) {
            return;
        }
        if (ahead > margin) {
            tickTime -= cost;
            excessTick = true;
            fail(player, (ahead - margin) / 1e6, String.format("tick %.0fms ahead of real time", ahead / 1e6));
        } else {
            rule.pass(s);
        }
    }

    void fail(PlayerContext player, double magnitudeMs, String detail) {
        if (rule.settings().enabled) {
            excessTicks++;
            rule.failWeighted(player, 1.0D + Math.min(1.0D, magnitudeMs / FULL_WEIGHT_AT_MS), magnitudeMs, detail);
        }
    }
}
