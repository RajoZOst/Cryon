package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Buffer and counters of one check for one player, with the rules of {@link CheckSettings}: a failure adds its weight
 * ({@code 1 + min(1, magnitude / 0.25)} unless the check gives its own), the buffer is capped at {@code 2 * threshold},
 * a pass removes {@code decay}, every failure is reported (unless it fails quietly) and it is confirmed once the buffer
 * reaches the threshold. Every check keeps its buffers here, so the rules live in one place. Not thread-safe; each
 * instance is used by one thread.
 */
public final class SubCheck {

    /** Magnitude at which a failure gets the full weight of 2. */
    public static final double FULL_WEIGHT_AT = 0.25D;

    public final CheckType type;
    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    /** Events the rule judged, whatever came of it (tests and trace statistics); the rule counts them itself. */
    public long judged;
    private double buffer;
    /** Set by {@link #forget}, taken by the rule's own thread at its next failure. */
    private volatile boolean forgotten;
    private int violations;
    private long failures;
    private int quietConfirmations;

    /** A rule whose family passes the settings and the sink with every call. */
    public SubCheck(CheckType type) {
        this(type, null, null);
    }

    /** A rule that knows its settings and where its violations go. */
    public SubCheck(CheckType type, Supplier<CheckConfig> config, ViolationSink sink) {
        this.type = type;
        this.config = config;
        this.sink = sink;
    }

    static SubCheck[] of(Supplier<CheckConfig> config, ViolationSink sink, CheckType... types) {
        SubCheck[] checks = new SubCheck[types.length];
        for (int i = 0; i < types.length; i++) {
            checks[i] = new SubCheck(types[i], config, sink);
        }
        return checks;
    }

    public CheckSettings settings() {
        return config.get().get(type);
    }

    public void pass() {
        pass(settings());
    }

    /** A failure of a rule that knows its settings; nothing while it is off. */
    public void fail(PlayerContext player, double magnitude, String detail) {
        CheckSettings s = settings();
        if (s.enabled) {
            fail(player, s, sink, magnitude, detail);
        }
    }

    /** As {@link #fail(PlayerContext, double, String)}, with the rule's own weight. */
    public void failWeighted(PlayerContext player, double weight, double magnitude, String detail) {
        CheckSettings s = settings();
        if (s.enabled) {
            failWeighted(player, s, sink, weight, magnitude, detail);
        }
    }

    /** A failure whose report waits, for {@link #report(Violation)} or {@link #drop}. */
    public Violation failDeferred(PlayerContext player, double weight, double magnitude, String detail) {
        return failDeferred(player, settings(), weight, magnitude, detail);
    }

    public void report(Violation v) {
        report(sink, v);
    }

    /**
     * Adds a failure's weight, capped at twice the threshold. A NaN weight (a NaN magnitude, or 0/0 in a check's own
     * math) counts as a full failure (2, the most {@link #fail} gives): added as is it would make the buffer NaN for
     * the rest of the session, and a NaN buffer never reaches the threshold. A negative weight counts as 0: a failure
     * never lowers the buffer (minus infinity would leave it there for the rest of the session).
     */
    private void add(CheckSettings s, double weight) {
        if (forgotten) {
            forgotten = false;
            buffer = 0.0D;
        }
        buffer = Math.min(2.0D * s.threshold, buffer + (weight == weight ? Math.max(0.0D, weight) : 2.0D));
    }

    public void pass(CheckSettings s) {
        buffer = Math.max(0.0D, buffer - s.decay);
    }

    /** {@code events} passes at once (constant time): the buffer loses {@code events * decay}, never below 0. */
    public void pass(CheckSettings s, long events) {
        if (events > 0L) {
            buffer = Math.max(0.0D, buffer - s.decay * events);
        }
    }

    /** A pass that proves less than a whole one: the buffer loses {@code weight} (0-1) of the decay. */
    public void passWeighted(CheckSettings s, double weight) {
        buffer = Math.max(0.0D, buffer - s.decay * weight);
    }

    public void fail(PlayerContext player, CheckSettings s, ViolationSink sink, double magnitude, String detail) {
        fail(player.uuid(), player.name(), player.latency().medianRttNanos(), s, sink, magnitude, detail);
    }

    /** As above, for a thread that must not read the player's context: identity and ping captured beforehand. */
    public void fail(UUID player, String name, long pingNanos, CheckSettings s, ViolationSink sink, double magnitude,
                     String detail) {
        failWeighted(player, name, pingNanos, s, sink, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude,
                detail);
    }

    /** A failure with the check's own weight. */
    public void failWeighted(PlayerContext player, CheckSettings s, ViolationSink sink, double weight, double magnitude,
                             String detail) {
        failWeighted(player.uuid(), player.name(), player.latency().medianRttNanos(), s, sink, weight, magnitude,
                detail);
    }

    /** A failure with the check's own weight, for a thread that must not read the player's context. */
    public void failWeighted(UUID player, String name, long pingNanos, CheckSettings s, ViolationSink sink,
                             double weight, double magnitude, String detail) {
        failWeighted(player, name, pingNanos, s, sink, weight, magnitude, detail, true);
    }

    /** As above; {@code setsBack}: {@link Violation#setsBack}. */
    public void failWeighted(UUID player, String name, long pingNanos, CheckSettings s, ViolationSink sink,
                             double weight, double magnitude, String detail, boolean setsBack) {
        failures++;
        add(s, weight);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(type, player, name, (int) failures, confirmed, buffer, magnitude, detail,
                pingNanos, setsBack));
    }

    /** Before a failure that also counts in a buffer of its own: this one holds at least what that one does. */
    public void atLeast(SubCheck other) {
        double held = Math.max(buffer(), other.buffer());
        forgotten = false;
        buffer = held;
    }

    /**
     * What the rule counted so far was no failure of this client's release ({@link LateVersion}): the next one counts
     * from an empty buffer. From any thread.
     */
    public void forget() {
        forgotten = true;
    }

    /**
     * A failure another check already reports under its own name (the same hit, the cheat that explains it): the buffer
     * and the failure count move as for {@link #failWeighted}, nothing is reported and no violation is counted, so the
     * check confirms at once if it has to report on its own later. Returns whether the buffer is at the threshold.
     */
    public boolean failQuietly(CheckSettings s, double weight) {
        failures++;
        add(s, weight);
        if (buffer >= s.threshold) {
            quietConfirmations++;
            return true;
        }
        return false;
    }

    /**
     * A failure whose report waits until it is clear which check names the cheat: the buffer and the failure count move
     * as for {@link #failWeighted}; the report is returned, for {@link #report} or to be dropped (then it was another
     * check's to report, as {@link #failQuietly}).
     */
    public Violation failDeferred(PlayerContext player, CheckSettings s, double weight, double magnitude,
                                  String detail) {
        failures++;
        add(s, weight);
        return new Violation(type, player.uuid(), player.name(), (int) failures, buffer >= s.threshold, buffer,
                magnitude, detail, player.latency().medianRttNanos());
    }

    /** Reports a failure {@link #failDeferred} held back. */
    public void report(ViolationSink sink, Violation v) {
        if (v.confirmed) {
            violations++;
        }
        sink.onViolation(v);
    }

    /** Drops a failure {@link #failDeferred} held back: another check reported the cheat ({@link #failQuietly}). */
    public void drop(Violation v) {
        if (v.confirmed) {
            quietConfirmations++;
        }
    }

    /** True if the rule is on and its buffer is at the threshold; for a rule that knows its settings. */
    public boolean confirmed() {
        CheckSettings s = settings();
        return s.enabled && buffer() >= s.threshold;
    }

    public double buffer() {
        return forgotten ? 0.0D : buffer;
    }

    public int violations() {
        return violations;
    }

    /** Failures that left the buffer at the threshold but were not reported (another check named the cheat). */
    public int quietConfirmations() {
        return quietConfirmations;
    }

    public long failures() {
        return failures;
    }
}
