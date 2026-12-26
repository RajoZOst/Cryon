package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.Arrays;

/**
 * BacktrackF's second rule ({@link BacktrackWaitChecks} owns it and its buffer): the answer to the transaction written
 * right after the other players' moves comes later than the one written right before them, tick after tick. See
 * {@code docs/checks/backtrack-fakelag.md}.
 */
final class SplitHold {

    static final int COMBAT_MS = 2000;
    static final int MAX_GAP_MS = 24;
    static final int MIN_APART_MS = 28;
    static final int SAME_FRAME_MS = 5;
    static final int ON_TIME = 2;
    static final int WITH_TICK = 1;
    static final int EVIDENCE = 15;
    /** The wait for one frame that runs a tick, and for the longest a steady frame rate has. */
    static final int TICK_FRAME_MS = 75;
    static final int LONG_FRAME_MS = 125;
    /** Ticks in a row that came without an answer: the client's frames are short. */
    static final int OWN_FRAMES = 3;
    /** Late pairs that the last such tick speaks for. */
    static final int UNSEEN = 5;
    /** Two failures confirm. */
    static final double WEIGHT = 2.0D;
    private static final int RING = 256;

    private final SubCheck check;

    /** Per sequence (modulo {@link #RING}): the sequence itself when a player moved right after it was written. */
    private final long[] movedAfter = new long[RING];
    private long lastAttack = Stamps.NEVER;
    private long lastSequence = -1L;
    private long lastRtt;
    private long lastAnswer;
    private long lastTick = Long.MIN_VALUE / 2;
    /** The last answer came with a client tick, before or after it. */
    private boolean withTick;
    /** The first tick more than a 40 fps frame after the last answer, 0 before it. */
    private long laterTick;
    /** The last answer came together with the one before it. */
    private boolean together;
    /** The last ticks came without an answer: {@link #OWN_FRAMES} in a row, or one well after the last answer. */
    private int ownFrames;
    /** What is left of {@link #UNSEEN}. */
    private int unseen;

    private int evidence;
    private int maxEvidence;
    private long judged;
    private long late;
    /** Late pairs since the evidence was last 0, and what they lost. */
    private int runLate;
    private long runLost;

    SplitHold(SubCheck check) {
        this.check = check;
        Arrays.fill(movedAfter, -1L);
    }

    void onAttack(long nanos) {
        lastAttack = nanos;
    }

    void onEntityMove(long seqBefore) {
        movedAfter[(int) (seqBefore & RING - 1)] = seqBefore;
    }

    /** A flying packet, or an attack of a client that skips idle ticks. */
    void onClientTick(long nanos) {
        lastTick = nanos;
        long after = nanos - lastAnswer;
        if (after <= SAME_FRAME_MS * MS) {
            withTick = true;
            ownFrames = 0;
            return;
        }
        ownFrames = after > MIN_APART_MS * MS ? OWN_FRAMES : Math.min(OWN_FRAMES, ownFrames + 1);
        unseen = UNSEEN;
        if (laterTick == 0L && after > MIN_APART_MS * MS) {
            laterTick = nanos;
        }
    }

    void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long before = sequence - 1L;
        boolean pair = before == lastSequence && movedAfter[(int) (before & RING - 1)] == before;
        // What the second answer lost to the first: the answers' distance less that of the transactions.
        long lost = rttNanos - lastRtt;
        long apart = nanos - lastAnswer;
        long gap = apart - lost;
        // A tick well between the two answers ran in a frame that had the second transaction.
        boolean ticked = withTick && (laterTick == 0L || nanos - laterTick <= SAME_FRAME_MS * MS);
        boolean noTick = !withTick && lastTick < lastAnswer;
        boolean released = together;
        lastSequence = sequence;
        lastRtt = rttNanos;
        lastAnswer = nanos;
        withTick = nanos - lastTick <= SAME_FRAME_MS * MS;
        laterTick = 0L;
        together = apart <= SAME_FRAME_MS * MS;
        if (!pair || gap > MAX_GAP_MS * MS || lastAttack == Stamps.NEVER || nanos - lastAttack > COMBAT_MS * MS) {
            return;
        }
        judged++;
        boolean behind = lost > gap && apart > MIN_APART_MS * MS;
        if (behind && player.skipsTicks() && (ticked ? apart > TICK_FRAME_MS * MS : noTick && released)) {
            if (apart < LONG_FRAME_MS * MS && !shortFrames(apart)) {
                return;
            }
        } else if (ticked || !behind) {
            takeBack(ticked ? WITH_TICK : released ? 0 : ON_TIME);
            check.pass();
            return;
        }
        late++;
        runLate++;
        runLost += lost;
        maxEvidence = Math.max(maxEvidence, ++evidence);
        if (evidence >= EVIDENCE) {
            double mean = runLost / (double) runLate / MS;
            int of = runLate;
            clear();
            check.failWeighted(player, WEIGHT, mean, String.format(java.util.Locale.ROOT,
                    "answers after the moves of others come %.0f ms behind the ones before them (%d late, %.0f%% of all)",
                    mean, of, 100.0D * late / judged));
        }
    }

    /**
     * A late pair of a client that skips idle ticks, as long frames in step with the server's ticks give it too: each
     * runs a tick, but one that is not sent shows no more than a frame without. The ticks it does send tell, a position
     * every 20th at least: in long frames they come with the answers. Whether the pair counts.
     */
    private boolean shortFrames(long apart) {
        if (ownFrames >= OWN_FRAMES) {
            return --unseen >= 0;
        }
        if (apart <= TICK_FRAME_MS * MS) {
            takeBack(WITH_TICK);
        }
        return false;
    }

    private void takeBack(int points) {
        evidence -= points;
        if (evidence <= 0) {
            clear();
        }
    }

    private void clear() {
        evidence = 0;
        runLate = 0;
        runLost = 0L;
    }

    /** Pairs judged. */
    long judged() {
        return judged;
    }

    /** Highest evidence seen (for the trace statistics). */
    int maxEvidence() {
        return maxEvidence;
    }
}
