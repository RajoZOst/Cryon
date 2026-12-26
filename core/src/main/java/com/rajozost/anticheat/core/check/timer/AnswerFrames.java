package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.util.MinWindow;

/**
 * What the client's transaction answers tell about its frames: a client answers at the start of a frame, before the
 * frame's ticks. {@link #floor}: how late a tick can be because it waits for the next frame. {@link #longest}: the
 * longest frame that may just have ended.
 */
final class AnswerFrames {

    /** The frames of a client are judged over this much arrival time. */
    static final long WINDOW_NANOS = 8_000_000_000L;
    /**
     * An answer this close before the next tick may have come in the frame that ran that tick and says nothing about
     * the frame interval (a 1.7 client answers inside the tick).
     */
    static final long SAME_FRAME_NANOS = 15_000_000L;
    /** A tick gap (arrival) this long is a stall: what the frames showed before it says nothing about them after it. */
    private static final long STALL_NANOS = 400_000_000L;
    /** The frame interval is at most the shortest of this many latest answer-to-tick gaps. */
    private static final int GAPS = 32;
    /**
     * No answer-to-tick gap for this long without a stall, and at least so many answers: every frame runs a tick (20
     * fps or less), or the frames are phase-locked to the server's ticks. Either way the room is a whole tick.
     */
    private static final long TICK_FRAME_NANOS = 2_000_000_000L;
    private static final int TICK_FRAME_ANSWERS = 10;
    /** How much later than its interval a frame may come. */
    private static final long JITTER_NANOS = 10_000_000L;
    /** Answers looked back for the frame that catches up. */
    private static final int ANSWERS = 64;
    /** A frame this many server ticks long is remembered on its own: its answers may not fit in {@link #ANSWERS}. */
    private static final long LONG_FRAME_TICKS = 20;
    /**
     * Answers this close together share a place in {@link #ANSWERS}, which so hold a second of them however many a frame
     * answers: every knockback has two transactions of its own, and {@code /tick rate} makes a modern server ask often.
     */
    private static final long SAME_ANSWERS_NANOS = 16_000_000L;

    private final TickLength length;

    /** The latest answer-to-tick gaps over {@link #SAME_FRAME_NANOS} (ring). */
    private final long[] gaps = new long[GAPS];
    private int gapsSeen;
    /** Start of the current run of answers right before a tick, and its length. */
    private long tickFrameSince;
    private int tickFrameAnswers;
    /** Minus the room of the frame phase, after each answer. */
    private final MinWindow rooms = new MinWindow(WINDOW_NANOS);

    /** Arrival gap before each of the last answers, as a bound of the frame it may have ended (ring). */
    private final long[] bounds = new long[ANSWERS];
    private long answers;
    private long answerNanos;
    private long answerRtt;
    /** When the first answer of the newest place in {@link #bounds} came. */
    private long placeNanos;
    /** The latest bound over {@link #LONG_FRAME_TICKS}, and the answer after it. */
    private long longFrame;
    private long longFrameAnswer;

    AnswerFrames(TickLength length) {
        this.length = length;
    }

    void restart() {
        gapsSeen = 0;
        tickFrameAnswers = 0;
        rooms.restart(length.scaled(WINDOW_NANOS));
    }

    /**
     * The first tick after a new answer, {@code gap} after it. An answer from a frame that ran no tick is at least one
     * frame interval older than the next tick. An answer right before a tick that came in a clump (ticks held by the
     * network arrive together with the answers) says nothing about the frames.
     */
    void onFirstTick(long nanos, long gap, long tickGap) {
        if (gap > SAME_FRAME_NANOS) {
            gaps[gapsSeen++ % GAPS] = gap;
            tickFrameSince = nanos;
            tickFrameAnswers = 0;
        } else if (tickGap < SAME_FRAME_NANOS) {
            return;
        } else if (tickGap > STALL_NANOS) {
            // The run has to show itself again after a stall.
            tickFrameSince = nanos;
            tickFrameAnswers = 0;
        } else if (tickFrameAnswers < TICK_FRAME_ANSWERS) {
            tickFrameAnswers++;
        } else if (nanos - tickFrameSince >= TICK_FRAME_NANOS) {
            // Every frame runs a tick now: older gaps are from a faster frame rate.
            gapsSeen = 0;
        }
        long interval = length.longest;
        for (int i = Math.min(gapsSeen, GAPS) - 1; i >= 0; i--) {
            interval = Math.min(interval, gaps[i]);
        }
        rooms.add(nanos, -interval);
    }

    /**
     * The smallest margin this client can be held to, whatever is configured (adaptive strictness): the longest frame
     * interval of the last {@link #WINDOW_NANOS} and its jitter; at most a tick, and a tick while no frame is known.
     */
    long floor(long nanos) {
        long lowest = rooms.min(nanos);
        return lowest >= 0L ? length.longest : Math.min(length.longest, JITTER_NANOS - lowest);
    }

    /**
     * How far apart the client's frames were, from the arrival gap before each answer: a frame answers everything that
     * waited, and the answer before the gap may have come late by as much as its round trip was above the lowest.
     * Returns that bound for this answer.
     */
    long onAnswer(long nanos, long rtt, long lowestRtt) {
        long bound = answers == 0 ? length.scaled(FastTicks.CATCH_UP_NANOS)
                : nanos - answerNanos + Math.max(0L, answerRtt - lowestRtt);
        if (answers == 0 || nanos - placeNanos > SAME_ANSWERS_NANOS) {
            placeNanos = nanos;
            bounds[(int) (++answers % ANSWERS)] = bound;
        } else {
            int place = (int) (answers % ANSWERS);
            bounds[place] = Math.max(bounds[place], bound);
        }
        if (bound > LONG_FRAME_TICKS * length.shortest) {
            longFrame = bound;
            longFrameAnswer = answers;
        }
        answerNanos = nanos;
        answerRtt = rtt;
        return bound;
    }

    /**
     * 1.9+: the longest frame that may have ended with the current ticks, at most the catch-up time. Idle ticks send
     * nothing, so a pause between flying packets is no stall for such a client; its answers show the frames that ran
     * meanwhile. After a frame of {@code n} transactions the next one catches up, and answers the {@code n} that arrived
     * during it first.
     */
    long longest() {
        long most = length.scaled(FastTicks.CATCH_UP_NANOS);
        if (answers == 0 || longFrameAnswer > 0 && recent(longFrame, answers - longFrameAnswer)) {
            return most;
        }
        long longest = 0L;
        for (int back = 0; back < Math.min(answers, ANSWERS) && longest < most; back++) {
            long bound = bounds[(int) ((answers - back) % ANSWERS)];
            if (bound > longest && recent(bound, back)) {
                longest = bound;
            }
        }
        return longest;
    }

    private boolean recent(long bound, long back) {
        return back <= 2L * bound / length.shortest + 4L;
    }
}
