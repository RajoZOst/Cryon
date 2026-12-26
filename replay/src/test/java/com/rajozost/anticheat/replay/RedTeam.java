package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.killaura.AuraSimulation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import com.rajozost.anticheat.core.sim.BridgeSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.ToDoubleFunction;

/**
 * Automatic red team: for each cheat, a parameter space of the cheat's settings and an optimizer that searches it
 * against the simulator for the strongest setting no check flags. The result per cheat is a hole: the largest advantage
 * (reach in blocks, extra timer speed, backtrack milliseconds, CPS, knockback removed) that passes every check the
 * generator models, and the checks that catch the next step up.
 *
 * <p>A setting passes when its trace, generated with every seed of the attack, raises no violation in the attack's
 * scope (the check families its generator models faithfully, as {@link SimScenarios}). The search is deterministic:
 * a scan and bisection for one parameter, random samples plus a pattern search (coordinate steps that raise the
 * advantage, halved when none does, also with one lateral step) for several.
 */
final class RedTeam {

    /** One searched setting of a cheat. */
    static final class Param {
        final String name;
        final double min;
        final double max;
        final boolean integer;

        Param(String name, double min, double max, boolean integer) {
            this.name = name;
            this.min = min;
            this.max = max;
            this.integer = integer;
        }

        double clamp(double v) {
            double c = Math.max(min, Math.min(max, v));
            return integer ? Math.round(c) : c;
        }
    }

    /** One cheat to attack the checks with. */
    static final class Attack {
        final String id;
        /** What the cheat is, in the hole map (Danish). */
        final String cheat;
        /** The advantage's unit, in the hole map. */
        final String unit;
        final Param[] params;
        /** A vanilla setting (advantage 0) that must pass: otherwise the attack's scope has a false positive. */
        final double[] vanilla;
        final ToDoubleFunction<double[]> advantage;
        final String[] scope;
        long[] seeds;
        /** Writes the trace of a setting with a seed. */
        final Generator generator;
        /** Smallest step of the search, per parameter (the hole's precision). */
        final double[] resolution;
        /**
         * The advantage is what the cheat actually held (the longest hold every seed reached), not the setting:
         * a FakeLag whose holds the own hits flush never holds what it is set to.
         */
        boolean measured;
        /** A measured advantage that is not a hold: its unit in the hole map's "actual" column (null: a hold). */
        String effectUnit;
        /**
         * The generator's vanilla setting already raises some checks (its human model is not human enough for them):
         * a setting passes when no check raises more than {@link #FLOOR_SLACK} above what the vanilla setting raised on
         * the same seeds, summed over all of them.
         */
        boolean floor;
        int floorSlack = FLOOR_SLACK;
        /**
         * A legit player under a bad condition (server or client lag), not a cheat: the "advantage" is how bad the
         * condition may get before a check raises a false flag, and a hole that shrinks is the regression.
         */
        boolean falsePositive;
        /**
         * PredictionA and the checks on its prediction judge this attack too: the replay has no world for them, so the
         * generator runs once more into a {@link com.rajozost.anticheat.core.PlayerContext} with the trace's blocks.
         */
        boolean prediction;
        /**
         * A 1.9+ client through ViaVersion: its trace goes into the checks the plugin registers for one
         * ({@link ModernClientReplay}), with its release's geometry, instead of a 1.8.9 client's.
         */
        boolean modern;
        /**
         * A 1.9+ client's movement and knockback ({@link ModernMovementSimulation}): its trace goes into the movement
         * checks the plugin registers for one, against the arena its seed rebuilds ({@link ModernMovementReplay}).
         */
        boolean modernMovement;

        Attack(String id, String cheat, String unit, Param[] params, double[] vanilla, double[] resolution,
               ToDoubleFunction<double[]> advantage, String[] scope, long[] seeds, Generator generator) {
            this.id = id;
            this.cheat = cheat;
            this.unit = unit;
            this.params = params;
            this.vanilla = vanilla;
            this.resolution = resolution;
            this.advantage = advantage;
            this.scope = scope;
            this.seeds = seeds;
            this.generator = generator;
        }

        String describe(double[] x) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < params.length; i++) {
                b.append(i == 0 ? "" : ", ").append(params[i].name).append(' ').append(fmt(x[i], params[i]));
            }
            return b.toString();
        }
    }

    interface Generator {
        /** Writes the trace; returns what a lag cheat actually held ({max ms, mean ms, share held}) or null. */
        double[] write(double[] x, long seed, ConnectionEvents sink);
    }

    /** What the checks raised on a setting: violations per check, summed over the seeds tried. */
    static final class Eval {
        final double[] x;
        double advantage;
        final TreeMap<String, Integer> flags = new TreeMap<>();
        int seedsPassed;
        /** Lag cheats: the largest hold of any seed, the mean hold and the share of packets held over the seeds. */
        double holdMaxMs = Double.NaN;
        double holdMeanMs;
        double heldShare;
        int measured;
        /** The shortest of the seeds' longest holds: what every seed reached. */
        double holdReachedMs = Double.POSITIVE_INFINITY;

        void measure(double[] h) {
            if (h == null) {
                return;
            }
            holdMaxMs = Double.isNaN(holdMaxMs) ? h[0] : Math.max(holdMaxMs, h[0]);
            holdReachedMs = Math.min(holdReachedMs, h[0]);
            holdMeanMs = (holdMeanMs * measured + h[1]) / (measured + 1);
            heldShare = (heldShare * measured + h[2]) / (measured + 1);
            measured++;
        }

        /** Reach measured instead of a hold: {max, mean of the hits over 3.0, share of the hits over 3.0}. */
        boolean reach;
        String effectUnit;

        /** What the cheat actually held (or reached), for the hole map. */
        String effect() {
            if (Double.isNaN(holdMaxMs)) {
                return "-";
            }
            if (reach) {
                return String.format(Locale.ROOT, "længste slag %.3f over 3,0, snit %.3f, %.0f %% af slagene over 3,0",
                        holdMaxMs, holdMeanMs, heldShare * 100.0D);
            }
            if ("blokke".equals(effectUnit)) {
                return String.format(Locale.ROOT, "laveste %.3f %s, snit %.3f %s", holdReachedMs, effectUnit,
                        holdMeanMs, effectUnit);
            }
            if (effectUnit != null) {
                return String.format(Locale.ROOT, "laveste %.0f %s, snit %.0f %s", holdReachedMs, effectUnit,
                        holdMeanMs, effectUnit);
            }
            return String.format(Locale.ROOT, "max %.0f ms, snit %.0f ms, %.0f %% holdt", holdMaxMs, holdMeanMs,
                    heldShare * 100.0D);
        }

        Eval(double[] x, double advantage) {
            this.x = x;
            this.advantage = advantage;
        }

        boolean passed() {
            return flags.isEmpty();
        }
    }

    /** The search's result for one attack. */
    static final class Hole {
        final Attack attack;
        final Eval vanilla;
        /** The strongest setting that passed every seed, or null when even the weakest searched one was caught. */
        Eval best;
        /** The nearest stronger setting that was caught, and by what (set when the search ends). */
        Eval caughtAbove;
        final List<Eval> caught = new ArrayList<>();
        /** Seeds of the confirmation run (other seeds) that the best setting also passed, of how many. */
        int confirmPassed;
        int confirmSeeds;
        int evaluations;
        double seconds;
        /** Floor attacks: what the vanilla setting raised on the search seeds. */
        TreeMap<String, Integer> floor;

        Hole(Attack attack, Eval vanilla) {
            this.attack = attack;
            this.vanilla = vanilla;
        }

        double advantage() {
            return best == null ? 0.0D : best.advantage;
        }

        /** The whole searched range passed: the hole is at least this big. */
        boolean open() {
            if (best == null || attack.measured) {
                return false;
            }
            double top = attack.advantage.applyAsDouble(maxPoint(attack));
            return best.advantage >= top - 1e-9;
        }
    }

    /** Flags a check may raise above the vanilla setting's on the same seeds (other trajectories, same human). */
    static final int FLOOR_SLACK = 2;

    private final CheckConfig cfg;
    private final int budget;
    private int evaluations;
    /** Floor attacks: what the vanilla setting raised, per seed set. */
    private TreeMap<String, Integer> floorSearch;
    private TreeMap<String, Integer> floorConfirm;

    /**
     * What judges a setting's trace instead of our checks (the Grim reference model in {@code GrimBenchmarkTest}):
     * violations per check of the trace, empty when it passes.
     */
    interface Judge {
        Map<String, Integer> flags(Attack a, byte[] trace) throws IOException;
    }

    /** Null: our checks, as {@link SimulatorTest} replays them. */
    private final Judge judge;

    RedTeam(CheckConfig cfg, int budget) {
        this(cfg, budget, null);
    }

    RedTeam(CheckConfig cfg, int budget, Judge judge) {
        this.cfg = cfg;
        this.budget = budget;
        this.judge = judge;
    }

    // ---- search ---------------------------------------------------------------------------------------------------

    Hole search(Attack a) throws IOException {
        long start = System.nanoTime();
        evaluations = 0;
        long[] confirm = new long[5];
        for (int i = 0; i < confirm.length; i++) {
            confirm[i] = 1_000 + 7_919L * (i + 1) + a.id.hashCode();
        }
        floorSearch = null;
        floorConfirm = null;
        Integer falseFlags = null;
        if (a.floor) {
            floorSearch = evaluate(a, a.vanilla, a.seeds, true).flags;
            floorConfirm = evaluate(a, a.vanilla, confirm, true).flags;
            if (a.prediction) {
                // The floor is what an unmodified client raises, and PredictionA has none: a part of the cheat left on
                // in the vanilla setting would hide the check that catches it, and anything else is a false flag.
                floorSearch.remove("PredictionA");
                falseFlags = floorConfirm.remove("PredictionA");
            }
        }
        Hole hole = new Hole(a, evaluate(a, a.vanilla, a.seeds, false));
        if (falseFlags != null) {
            hole.vanilla.flags.merge("PredictionA", falseFlags, Integer::sum);
            hole.vanilla.seedsPassed = 0;
        }
        hole.floor = floorSearch;
        if (!hole.vanilla.passed()) {
            hole.seconds = (System.nanoTime() - start) / 1e9;
            hole.evaluations = evaluations;
            return hole;
        }
        hole.best = hole.vanilla;
        if (a.params.length == 1) {
            scanAndBisect(a, hole);
        } else {
            patternSearch(a, hole);
        }
        hole.caughtAbove = nearestCaught(hole.caught, hole.best);
        hole.caught.clear();
        // The hole holds on seeds the search never saw?
        Eval check = evaluate(a, hole.best.x, confirm, true);
        hole.confirmPassed = check.seedsPassed;
        hole.confirmSeeds = confirm.length;
        hole.evaluations = evaluations;
        hole.seconds = (System.nanoTime() - start) / 1e9;
        return hole;
    }

    /**
     * One parameter: a scan of 8 steps from the vanilla setting towards the end with the larger advantage, then
     * bisection between the last passing and the first caught one.
     */
    private void scanAndBisect(Attack a, Hole hole) throws IOException {
        Param p = a.params[0];
        double from = a.vanilla[0];
        double to = a.advantage.applyAsDouble(new double[]{p.max}) >= a.advantage.applyAsDouble(new double[]{p.min})
                ? p.max : p.min;
        double lo = from;
        double hi = Double.NaN;
        for (int i = 1; i <= 8; i++) {
            double v = p.clamp(from + (to - from) * i / 8.0D);
            Eval e = evaluate(a, new double[]{v}, a.seeds, false);
            if (e.passed()) {
                lo = v;
                hole.best = better(hole.best, e);
            } else {
                hi = v;
                hole.caught.add(e);
                break;
            }
        }
        while (!Double.isNaN(hi) && Math.abs(hi - lo) > a.resolution[0] + 1e-12 && evaluations < budget) {
            double mid = p.clamp((lo + hi) / 2.0D);
            if (mid == lo || mid == hi) {
                break;
            }
            Eval e = evaluate(a, new double[]{mid}, a.seeds, false);
            if (e.passed()) {
                lo = mid;
                hole.best = better(hole.best, e);
            } else {
                hi = mid;
                hole.caught.add(e);
            }
        }
    }

    /**
     * Several parameters: random samples over the box, then from the three strongest passing ones a pattern search:
     * single steps that raise the advantage, then pairs of one such step and one lateral step (a setting that does
     * not change the advantage, such as the spread of a clicker, can make room for more), steps halved when nothing
     * passes.
     */
    private void patternSearch(Attack a, Hole hole) throws IOException {
        Random random = new Random(a.id.hashCode() * 31L + 7);
        int samples = Math.max(12, budget / 4);
        List<Eval> passing = new ArrayList<>();
        passing.add(hole.vanilla);
        for (int i = 0; i < samples; i++) {
            double[] x = new double[a.params.length];
            for (int k = 0; k < x.length; k++) {
                Param p = a.params[k];
                x[k] = p.clamp(p.min + random.nextDouble() * (p.max - p.min));
            }
            Eval e = evaluate(a, x, a.seeds, false);
            if (e.passed()) {
                passing.add(e);
                hole.best = better(hole.best, e);
            } else {
                hole.caught.add(e);
            }
        }
        passing.sort((p, q) -> Double.compare(q.advantage, p.advantage));
        int climbs = Math.min(3, passing.size());
        for (int c = 0; c < climbs && evaluations < budget; c++) {
            Eval cur = passing.get(c);
            double[] step = new double[a.params.length];
            for (int k = 0; k < step.length; k++) {
                step[k] = (a.params[k].max - a.params[k].min) / 4.0D;
            }
            while (evaluations < budget) {
                Eval moved = climb(a, hole, cur, step);
                if (moved != null) {
                    cur = moved;
                    hole.best = better(hole.best, moved);
                    continue;
                }
                boolean finer = false;
                for (int k = 0; k < step.length; k++) {
                    if (step[k] / 2.0D >= a.resolution[k]) {
                        step[k] /= 2.0D;
                        finer = true;
                    }
                }
                if (!finer) {
                    break;
                }
            }
        }
    }

    /** The first stronger passing neighbour of {@code cur}, or null. */
    private Eval climb(Attack a, Hole hole, Eval cur, double[] step) throws IOException {
        int d = a.params.length;
        List<double[]> forward = new ArrayList<>();
        for (int k = 0; k < d; k++) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                double[] x = cur.x.clone();
                x[k] = a.params[k].clamp(x[k] + sign * step[k]);
                if (!Arrays.equals(x, cur.x)) {
                    forward.add(x);
                }
            }
        }
        List<double[]> tried = new ArrayList<>();
        for (double[] x : forward) {
            if (!a.measured && a.advantage.applyAsDouble(x) <= cur.advantage + 1e-12 || evaluations >= budget) {
                continue;
            }
            tried.add(x);
            Eval e = evaluate(a, x, a.seeds, false);
            if (e.passed() && e.advantage > cur.advantage + 1e-12) {
                return e;
            }
            if (e.passed()) {
                continue;
            }
            hole.caught.add(e);
        }
        // A stronger step with one lateral step beside it.
        for (double[] x : tried) {
            for (int k = 0; k < d; k++) {
                for (int sign = 1; sign >= -1; sign -= 2) {
                    double[] y = x.clone();
                    y[k] = a.params[k].clamp(y[k] + sign * step[k]);
                    if (Arrays.equals(y, x) || !a.measured && a.advantage.applyAsDouble(y) <= cur.advantage + 1e-12
                            || evaluations >= budget) {
                        continue;
                    }
                    Eval e = evaluate(a, y, a.seeds, false);
                    if (e.passed() && e.advantage > cur.advantage + 1e-12) {
                        return e;
                    }
                    if (!e.passed()) {
                        hole.caught.add(e);
                    }
                }
            }
        }
        return null;
    }

    private static Eval better(Eval best, Eval e) {
        return best == null || e.advantage > best.advantage ? e : best;
    }

    /** The caught setting just above the best one: the smallest advantage that still beats it. */
    private static Eval nearestCaught(List<Eval> caught, Eval best) {
        Eval near = null;
        for (Eval e : caught) {
            if (e.advantage > best.advantage + 1e-9 && (near == null || e.advantage < near.advantage)) {
                near = e;
            }
        }
        return near;
    }

    /** Replays the setting with each seed; stops at the first caught seed unless {@code all}. */
    /** {@link ConsolidationTest}: also records the violations of {@link #predictionFlags} on this thread. */
    static final ThreadLocal<ConsolidationTest.Rec> REC = new ThreadLocal<>();

    Eval evaluate(Attack a, double[] x, long[] seeds, boolean all) throws IOException {
        evaluations++;
        Eval e = new Eval(x.clone(), a.advantage.applyAsDouble(x));
        e.effectUnit = a.effectUnit;
        e.reach = a.unit.startsWith("blokke") && a.effectUnit == null;
        TreeMap<String, Integer> floor = a.floor ? (seeds == a.seeds ? floorSearch : floorConfirm) : null;
        if (a.floor) {
            all = true;
        }
        for (long seed : seeds) {
            double[][] held = new double[1][];
            byte[] trace = trace(a.id, out -> held[0] = a.generator.write(x, seed, out));
            e.measure(held[0]);
            Map<String, Integer> counts;
            if (judge != null) {
                counts = judge.flags(a, trace);
            } else if (a.modernMovement) {
                counts = ModernMovementReplay.flags(cfg, a.scope, trace, seed);
            } else if (a.modern) {
                counts = ModernClientReplay.flags(cfg, a.scope, trace);
            } else {
                SimulatorTest.Result r = SimulatorTest.replay(a.id, "cheat", "-", "-", a.scope, cfg,
                        () -> new ByteArrayInputStream(trace));
                if (a.prediction) {
                    predictionFlags(a, x, seed, r.counts);
                }
                counts = r.counts;
            }
            if (counts.isEmpty()) {
                e.seedsPassed++;
            } else {
                counts.forEach((id, n) -> e.flags.merge(id, n, Integer::sum));
                if (!all) {
                    break;
                }
            }
        }
        if (a.measured) {
            e.advantage = e.measured == 0 ? 0.0D : e.holdReachedMs;
        }
        if (floor != null) {
            e.flags.entrySet().removeIf(f -> f.getValue() <= floor.getOrDefault(f.getKey(), 0) + a.floorSlack);
            e.seedsPassed = e.flags.isEmpty() ? seeds.length : 0;
        }
        return e;
    }

    /** PredictionA's family and the families of the checks on its prediction, wired as {@code MovementSimulationTest}. */
    void predictionFlags(Attack a, double[] x, long seed, Map<String, Integer> counts) {
        com.rajozost.anticheat.core.check.prediction.PredictionChecks prediction =
                new com.rajozost.anticheat.core.check.prediction.PredictionChecks(() -> cfg, v -> {
                    for (String family : a.scope) {
                        if (v.check.family().equals(family)) {
                            counts.merge(v.check.id(), 1, Integer::sum);
                            if (REC.get() != null) {
                                REC.get().add(v);
                            }
                            return;
                        }
                    }
                });
        TraceWorld world = new TraceWorld();
        world.depthStrider = seed % 2 == 1 ? 0 : -1;
        com.rajozost.anticheat.core.PlayerContext ctx =
                new com.rajozost.anticheat.core.PlayerContext(new java.util.UUID(0, seed), "sim");
        ConsolidationTest.Rec rec = REC.get();
        if (rec != null) {
            rec.start = -1;
            ctx.addTickListener((p, nanos) -> rec.tick(nanos));
        }
        ctx.addListeners(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        // PhaseA/B on the same blocks, through the view WallA reads in the corpus (only settled full cubes).
        com.rajozost.anticheat.core.check.phase.PhaseChecks phase =
                new com.rajozost.anticheat.core.check.phase.PhaseChecks(() -> cfg, v -> {
                    for (String family : a.scope) {
                        if (v.check.family().equals(family)) {
                            counts.merge(v.check.id(), 1, Integer::sum);
                            if (REC.get() != null) {
                                REC.get().add(v);
                            }
                            return;
                        }
                    }
                });
        TraceBlockView view = new TraceBlockView(world);
        ctx.addTickListener(phase);
        prediction.setMoveOwner(phase);
        ctx.addTickListener((p, nanos) -> {
            view.at(nanos);
            phase.drain(view, world, false);
        });
        a.generator.write(x, seed, new ConnectionEventsTee(ctx, a.scope == BUILD_SCOPE ? ownPlacements(world, view)
                : new NoOpConnectionEvents() {
                    @Override
                    public void traceBlock(long nanos, int bx, int by, int bz, int state) {
                        world.block(bx, by, bz, state);
                        view.written(nanos, bx, by, bz);
                    }
                }));
    }

    /** As {@link #ownPlacements(TraceWorld, TraceBlockView)} without a block view. */
    static ConnectionEvents ownPlacements(TraceWorld world) {
        return ownPlacements(world, null);
    }

    /**
     * The world's blocks for a simulation that places its own (as {@code BukkitPredictionWorld} with {@code BlockSync}
     * knows them): air before the click, the block or air until the client answered the first transaction written
     * after it ({@link TraceWorld#placement}), then the block. {@code view} (may be null) is told of every write.
     */
    static ConnectionEvents ownPlacements(TraceWorld world, TraceBlockView view) {
        return new NoOpConnectionEvents() {
            private long written;

            @Override
            public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
                written++;
            }

            @Override
            public void traceBlock(long nanos, int bx, int by, int bz, int state) {
                world.placement(bx, by, bz, state, nanos, written + 1);
                if (view != null) {
                    view.written(nanos, bx, by, bz);
                }
            }
        };
    }

    static byte[] trace(String name, java.util.function.Consumer<ConnectionEvents> gen) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        try (TraceWriter w = new TraceWriter(out, "sim", java.util.UUID.nameUUIDFromBytes(name.getBytes()), name)) {
            gen.accept(w);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    static double[] maxPoint(Attack a) {
        // The setting with the largest advantage at a corner of the box (every attack's advantage is monotone).
        double[] best = null;
        double adv = Double.NEGATIVE_INFINITY;
        int d = a.params.length;
        for (int mask = 0; mask < 1 << d; mask++) {
            double[] x = new double[d];
            for (int k = 0; k < d; k++) {
                x[k] = (mask >> k & 1) == 1 ? a.params[k].max : a.params[k].min;
            }
            double v = a.advantage.applyAsDouble(x);
            if (v > adv) {
                adv = v;
                best = x;
            }
        }
        return best;
    }

    static String fmt(double v, Param p) {
        if (p.integer) {
            return Long.toString(Math.round(v));
        }
        return trim(String.format(Locale.ROOT, "%.3f", v));
    }

    static String trim(String s) {
        if (s.indexOf('.') < 0) {
            return s;
        }
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    static String flags(Map<String, Integer> counts) {
        StringBuilder b = new StringBuilder();
        counts.forEach((id, n) -> b.append(b.length() == 0 ? "" : " ").append(id).append(' ').append(n));
        return b.length() == 0 ? "-" : b.toString();
    }

    // ---- attacks --------------------------------------------------------------------------------------------------

    private static final long[] SEEDS = {101, 202, 303, 404, 505};
    static final int SEED_COUNT = SEEDS.length;
    /**
     * For a cheat only its share tells (jump resets): what five fights let pass hangs on their luck, and the row moves with
     * every change of the simulated client.
     */
    private static final long[] MANY_SEEDS = {101, 202, 303, 404, 505, 606, 707, 808, 909, 1010};
    /** {@link MovementSimulation}: the client's physics, keys, knockback and sends are 1.8.9's; it fights nobody. */
    static final String[] MOVEMENT_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof"};
    /** {@link #MOVEMENT_SCOPE} and PhaseA/B, judged on the trace's blocks: the attacks that go through a wall. */
    static final String[] MOVEMENT_PHASE_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof", "Phase"};
    /** Every movement family, for the motion cheats: a hole must pass all of them. */
    static final String[] MOVEMENT_FULL_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof",
            "Phase", "Jump", "InventoryWalk"};
    /**
     * {@link com.rajozost.anticheat.core.sim.BridgeSimulation}: the client's physics, pick, clicks, placements and sends
     * are 1.8.9's; the building checks, the click order and PredictionA with the checks on its prediction.
     */
    static final String[] BUILD_SCOPE = {"Scaffold", "FastPlace", "PacketOrder", "Prediction",
            "GroundSpoof", "Timer", "Jump"};
    /** {@code KillAuraSimulation}: mouse steps, camera, mouse-over and click order are 1.8.9's; its hand is a model. */
    /** Velocity attacks that hold packets: KnockbackDelay judges them too. */
    static final String[] VELOCITY_DELAY_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof", "KnockbackDelay"};
    /** {@link #VELOCITY_DELAY_SCOPE} and the families that judge held transaction answers. */
    static final String[] VELOCITY_TX_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof", "KnockbackDelay",
            "PingSpoof", "Blink", "FakeLag", "BadPackets", "PacketOrder"};
    /**
     * {@link #VELOCITY_TX_SCOPE} as far as the plugin registers it for a 1.9+ client: PingSpoof, Blink and FakeLag judge
     * 1.8.9 clients only.
     */
    static final String[] VIA_VELOCITY_TX_SCOPE = {"Prediction", "Velocity", "Timer", "GroundSpoof", "KnockbackDelay",
            "BadPackets", "PacketOrder"};
    /**
     * An aim smoothing attack of one {@link KillAuraSimulation.SmoothShape}, played out over the frames. Parameters in
     * order: the strength (share or degrees per tick), then any of momentum, noiseDeg, noiseCorr, noiseCounts by name.
     */
    private static Attack smoothShape(String id, String cheat, String unit, KillAuraSimulation.SmoothShape shape,
                                      Param[] params, double[] resolution) {
        return smoothShape(id, cheat, unit, shape, params, resolution, false);
    }

    /** {@link #smoothShape}; {@code yawOnly}: the pitch keeps its float ({@code KillAuraSimulation.Profile#smoothYawOnly}). */
    private static Attack smoothShape(String id, String cheat, String unit, KillAuraSimulation.SmoothShape shape,
                              Param[] params, double[] resolution, boolean yawOnly) {
        Attack a = new Attack(id, cheat, unit, params, new double[params.length], resolution, x -> x[0], AIM_SCOPE,
                SEEDS, (x, seed, sink) -> {
                    KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                    if (x[0] > 0) {
                        p.aura = KillAuraSimulation.Aura.SMOOTH;
                        p.smoothShape = shape;
                        p.smoothMin = x[0];
                        p.smoothMax = x[0];
                        p.smoothMouseCounts = true;
                        p.smoothFrames = true;
                        p.smoothYawOnly = yawOnly;
                        for (int i = 1; i < params.length; i++) {
                            switch (params[i].name) {
                                case "momentum":
                                    p.smoothMomentum = x[i];
                                    break;
                                case "noiseDeg":
                                    p.smoothNoiseDeg = x[i];
                                    break;
                                case "noiseCorr":
                                    p.smoothNoiseCorr = x[i];
                                    break;
                                case "noiseCounts":
                                    p.smoothNoiseCounts = (int) Math.round(x[i]);
                                    break;
                                default:
                                    throw new IllegalArgumentException(params[i].name);
                            }
                        }
                    }
                    new KillAuraSimulation(p, seed).run(sink);
                    return null;
                });
        a.floor = true;
        return a;
    }

    /** Ticks of recorded fights per seed of {@link #assistOnHand}: 10 minutes. */
    private static final int ASSIST_TICKS = 12_000;

    /**
     * An aim assist that turns a share of the angle left to the target per tick, spread over the frames in whole mouse
     * counts, on top of a fitted hand ({@link HumanHand}) aiming at the opponents of recorded fights
     * ({@link FightTracks}). Each seed is another hand, fight, ping and frame rate.
     */
    private static Attack assistOnHand(String id, String cheat) {
        Attack a = new Attack(id, cheat, "andel af vinklen pr. tick", new Param[]{new Param("share", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.02}, x -> x[0], AIM_SCOPE, SEEDS, (x, seed, sink) -> {
            int k = (int) (Math.abs(seed) % HumanHand.CORPUS.length);
            KillAuraSimulation.Profile p = SimScenarios.fighter(k, FightTracks.session(k, ASSIST_TICKS));
            p.assistShare = x[0];
            p.assistPitch = true;
            new KillAuraSimulation(p, seed).run(sink);
            return null;
        });
        a.floor = true;
        return a;
    }

    /**
     * A smoothing aura ({@link #smoothShape}) against the moving opponents of recorded fights, with the noise the search
     * hid it best with from AimM on standing ones.
     */
    private static Attack smoothInFight(String id, String cheat, String unit, KillAuraSimulation.SmoothShape shape,
                                        Param strength, double resolution, double momentum, double noiseDeg,
                                        double noiseCorr, int noiseCounts) {
        Attack a = new Attack(id, cheat, unit, new Param[]{strength}, new double[]{0.0}, new double[]{resolution},
                x -> x[0], AIM_SCOPE, SEEDS, (x, seed, sink) -> {
            int k = (int) (Math.abs(seed) % HumanHand.CORPUS.length);
            KillAuraSimulation.Profile p = SimScenarios.fighter(k, FightTracks.session(k, ASSIST_TICKS));
            if (x[0] > 0) {
                p.aura = KillAuraSimulation.Aura.SMOOTH;
                p.smoothShape = shape;
                p.smoothMin = x[0];
                p.smoothMax = x[0];
                p.smoothMouseCounts = true;
                p.smoothFrames = true;
                p.smoothMomentum = momentum;
                p.smoothNoiseDeg = noiseDeg;
                p.smoothNoiseCorr = noiseCorr;
                p.smoothNoiseCounts = noiseCounts;
            }
            new KillAuraSimulation(p, seed).run(sink);
            return null;
        });
        a.floor = true;
        return a;
    }

    static final String[] AIM_SCOPE = {"Aim", "KillAura", "Reach", "Hitbox", "Misplace"};

    /**
     * {@link SimScenarios#NETWORK_SCOPE} without the clickers: the simulator's chance clicker is no hand, and over a fight
     * without pauses AutoClickerH raises its vanilla setting too.
     */
    static final String[] LAG_SCOPE = java.util.Arrays.stream(SimScenarios.NETWORK_SCOPE)
            .filter(f -> !f.equals("AutoClicker")).toArray(String[]::new);

    /** What {@link ModernClientReplay} judges a 1.9+ client's hits with (the simulator's chance clicker is no hand). */
    static final String[] MODERN_COMBAT_SCOPE = {"Reach", "Hitbox", "Misplace", "Timer"};

    /**
     * Reach, Hitbox and a box grown upwards only (the eye of another pose explains such a hit when the check allows it)
     * as a 1.9+ client that ViaVersion translates: 1.12.2 (skips idle ticks, leaves out moves up to 0.03), 1.21.1 (skips
     * idle ticks) and 1.21.11 (every tick has a flying packet, picks with its item).
     */
    private static void modernReach(List<Attack> list) {
        String[] names = {"1.12.2", "1.21.1", "1.21.11"};
        int[] protocols = {340, 767, 774};
        for (int i = 0; i < names.length; i++) {
            int protocol = protocols[i];
            boolean tickEnd = Protocols.skipsTicks(protocol, false) && !Protocols.skipsTicks(protocol, true);
            for (double[] line : new double[][]{{40, 15}, {150, 40}}) {
                String on = names[i] + "-" + (int) line[0] + "ms";
                String who = " på " + names[i] + ", " + (int) line[0] + " ms";
                BiConsumer<VanillaCombatSimulation.Config, double[]> client = (c, x) -> {
                    c.protocol = protocol;
                    c.tickEnd = tickEnd;
                };
                list.add(modern(new Attack("via-reach-" + on, "Reach" + who, "blokke over 3,0",
                        new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0}, new double[]{0.01},
                        x -> x[0] - 3.0, MODERN_COMBAT_SCOPE, SEEDS,
                        combat(line[0], line[1], client.andThen((c, x) -> c.reach = x[0])))));
                list.add(modern(new Attack("via-hitbox-" + on, "Hitbox (større boks)" + who, "blokke pr. side",
                        new Param[]{new Param("expand", 0.0, 0.6, false)}, new double[]{0.0}, new double[]{0.005},
                        x -> x[0], MODERN_COMBAT_SCOPE, SEEDS,
                        combat(line[0], line[1], client.andThen((c, x) -> c.hitboxExpand = x[0])))));
                list.add(modern(new Attack("via-hitbox-top-" + on, "Hitbox (kun højere, sigter over hovedet)" + who,
                        "blokke op", new Param[]{new Param("top", 0.0, 1.5, false)}, new double[]{0.0},
                        new double[]{0.01}, x -> x[0], MODERN_COMBAT_SCOPE, SEEDS,
                        combat(line[0], line[1], client.andThen((c, x) -> {
                            c.hitboxTop = x[0];
                            c.aimHeight = 1.8 + x[0] / 2.0;
                        })))));
            }
        }
    }

    /** {@link #busy} as the 1.9+ clients of {@link #modernReach}: ViaVersion's hand state follows the server's flag byte. */
    private static void modernBusy(List<Attack> list) {
        String[] names = {"1.12.2", "1.21.1", "1.21.11"};
        int[] protocols = {340, 767, 774};
        for (int i = 0; i < names.length; i++) {
            int protocol = protocols[i];
            for (double ping : new double[]{40.0D, 250.0D}) {
                String on = names[i] + "-" + (int) ping + "ms";
                String who = " på " + names[i] + ", " + (int) ping + " ms";
                list.add(modern(busy("via-aura-eating-" + on, "Aura mens der spises" + who, protocol,
                        KillAuraSimulation.Busy.EAT, KillAuraSimulation.Hide.NONE, ping)));
                list.add(modern(busy("via-aura-blocking-" + on, "Aura mens sværdet blokerer uden at blive sluppet" + who,
                        protocol, KillAuraSimulation.Busy.BLOCK, KillAuraSimulation.Hide.NONE, ping)));
                list.add(modern(busy("via-aura-digging-" + on, "Aura mens en blok graves (nuker/bed breaker)" + who,
                        protocol, KillAuraSimulation.Busy.DIG, KillAuraSimulation.Hide.NONE, ping)));
            }
            // A middle click on the stack in hand: it does nothing outside creative.
            list.add(modern(busy("via-aura-blocking-click-" + names[i] + "-40ms",
                    "Aura mens sværdet blokerer, skjult af et inventory-klik på " + names[i] + ", 40 ms", protocol,
                    KillAuraSimulation.Busy.BLOCK, KillAuraSimulation.Hide.CLICK, 40.0D)));
        }
    }

    /**
     * Backtrack as a 1.9+ client (#376): 1.12.2 (skips idle ticks) and 1.21.11 (every tick has a flying packet), hitting
     * at the pace of a sword's cooldown and standing still with its mouse still for half of the fight.
     */
    private static void modernBacktrack(List<Attack> list) {
        String[] names = {"1.12.2", "1.21.11"};
        int[] protocols = {340, 774};
        for (int i = 0; i < names.length; i++) {
            int protocol = protocols[i];
            BiConsumer<NetworkSimulation.Config, NetworkSimulation.Cheat> client = (c, cheat) -> {
                c.protocol = protocol;
                c.tickEnd = Protocols.sendsTickEnd(protocol);
                c.stepping = true;
                c.postTransaction = true;
                c.restsAim = true;
                c.idleShare = 0.3D;
                c.fightIdleShare = 0.5D;
                c.cooldownTicks = 13;
                c.cheatAfterAttackMs = 2_000;
                c.cheat = c.cheatMs == 0 ? NetworkSimulation.Cheat.NONE : cheat;
            };
            String on = "-" + names[i] + "-20ms";
            String who = " på " + names[i];
            Param[] hold = {new Param("holdMs", 0, 500, true)};
            list.add(modern(lag(network("via-backtrack" + on, "Backtrack, alle indgående pakker holdt i kamp" + who, "ms",
                    20, hold, new double[]{0}, new double[]{5}, x -> x[0], (c, x) -> {
                        c.cheatMs = (long) x[0];
                        client.accept(c, NetworkSimulation.Cheat.BACKTRACK);
                    }))));
            list.add(modern(lag(network("via-backtrack-mob" + on, "Backtrack mod en mob, kamp uden pause" + who, "ms", 20,
                    hold, new double[]{0}, new double[]{5}, x -> x[0], (c, x) -> {
                        c.cheatMs = (long) x[0];
                        c.mobType = 54;
                        c.fights = new long[][]{{5_000, c.durationMs}};
                        client.accept(c, NetworkSimulation.Cheat.BACKTRACK);
                    }))));
            list.add(modern(lag(network("via-selective-backtrack" + on,
                    "Selektiv Backtrack (kun målets bevægelser væk)" + who, "ms", 20, hold, new double[]{0},
                    new double[]{5}, x -> x[0], (c, x) -> {
                        c.cheatMs = (long) x[0];
                        c.strafeHalfWidth = 3.0D;
                        client.accept(c, NetworkSimulation.Cheat.SELECTIVE_BACKTRACK);
                    }))));
        }
    }

    /**
     * Auras whose attacks sit where no client puts them (KillAuraA, #243): after a sprint reset of the same tick, or
     * after the tick's movement packet, for a share of the hits. As 1.8.9, 1.12.2 (skips idle ticks, leaves out moves up
     * to 0.03) and 1.21.1 (skips idle ticks), whose spans KillAuraA has to prove one tick first.
     */
    private static void attackOrder(List<Attack> list) {
        String[] names = {"1.8.9", "1.12.2", "1.21.1"};
        int[] protocols = {47, 340, 767};
        KillAuraSimulation.Aura[] auras = {KillAuraSimulation.Aura.SPRINT_RESET, KillAuraSimulation.Aura.POST};
        for (int i = 0; i < names.length; i++) {
            int protocol = protocols[i];
            for (KillAuraSimulation.Aura aura : auras) {
                boolean reset = aura == KillAuraSimulation.Aura.SPRINT_RESET;
                Attack a = new Attack((protocol > 47 ? "via-aura-" : "aura-") + (reset ? "sprintreset-" : "post-")
                        + names[i], (reset ? "KillAura med sprint-reset før slaget på " : "KillAura der slår efter"
                        + " bevægelsespakken på ") + names[i] + ", 40 ms", "% af slagene",
                        new Param[]{new Param("share", 0.0, 1.0, false)}, new double[]{0.0}, new double[]{0.005},
                        x -> x[0] * 100.0, new String[]{"KillAura"}, SEEDS, (x, seed, sink) -> {
                            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                            p.protocol = protocol;
                            p.durationMs = 300_000.0D;
                            p.pingMs = 40.0D;
                            p.jitterMs = 15.0D;
                            if (x[0] > 0) {
                                p.aura = aura;
                                p.disorderShare = x[0];
                            }
                            new KillAuraSimulation(p, seed).run(sink);
                            return null;
                        });
                a.floor = true;
                list.add(protocol > 47 ? modern(a) : a);
            }
        }
    }

    private static Attack modern(Attack a) {
        a.modern = true;
        return a;
    }

    /**
     * Knockback cheats on 1.9+ clients through ViaVersion, per release: 1.12.2 and 1.21.1 (they skip idle ticks; 1.12.2
     * the old sprint and sneak rules, 1.21.1 the new ones) and 1.21.11 (every tick ends with a tick end, the low
     * precision knockback of 1.21.9+). A fight ({@link #modernFight}) with every push a 1.8.8 server sends; the same
     * cheats and units as the 1.8.9 rows.
     */
    private static void modernVelocity(List<Attack> list) {
        String[] names = {"1.12.2", "1.21.1", "1.21.11"};
        int[] protocols = {340, 767, 774};
        for (int i = 0; i < names.length; i++) {
            int protocol = protocols[i];
            String on = names[i];
            String who = " på " + names[i];
            list.add(modernVelocity("via-velocity-" + on, protocol, "Velocity, vandret og lodret skåret lige meget"
                    + who, "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                    new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                        sim.velocityHorizontal = x[0];
                        sim.velocityVertical = x[0];
                    }, null));
            list.add(modernVelocity("via-velocity-horizontal-" + on, protocol, "Velocity, kun vandret knockback skåret"
                    + who, "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                    new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE,
                    (sim, x) -> sim.velocityHorizontal = x[0], null));
            list.add(modernVelocity("via-velocity-chance-" + on, protocol,
                    "Velocity: vandret skåret på en del af slagene (Chance)" + who, "% knockback fjernet i snit",
                    new Param[]{new Param("kept", 0.0, 1.0, false), new Param("chance", 0.0, 1.0, false)},
                    new double[]{1.0, 0.0}, new double[]{0.005, 0.01}, x -> (1.0 - x[0]) * x[1] * 100.0,
                    MOVEMENT_SCOPE, (sim, x) -> {
                        sim.velocityHorizontal = x[0];
                        sim.velocityChance = x[1];
                    }, null));
            list.add(modernVelocity("via-velocity-explosion-" + on, protocol,
                    "Velocity: eksplosioners skub skåret (TNT, ildkugler)" + who, "% af skubbet fjernet",
                    new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0}, new double[]{0.005},
                    x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                        sim.velocityHorizontal = x[0];
                        sim.velocityVertical = x[0];
                        sim.velocityExplosions = true;
                        sim.velocityKnockbacks = false;
                    }, null));
            list.add(modernVelocity("via-velocity-delay-" + on, protocol,
                    "Velocity: vandret skåret i ticket efter knockback-ticket (Delay 1)" + who,
                    "% af bevægelsen fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                    new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                        sim.velocityHorizontal = x[0];
                        sim.velocityDelayTicks = 1;
                    }, null));
            list.add(modernVelocity("via-velocity-kbdelay-" + on, protocol,
                    "Knockback Delay: S12 og alt efter den holdt (forsinket transaction)" + who,
                    "ms holdt i snit pr. knockback", new Param[]{new Param("holdMs", 0, 1000, true),
                        new Param("chance", 0.0, 1.0, false)}, new double[]{0, 0.0}, new double[]{2, 0.01},
                    x -> x[0] * x[1], VELOCITY_DELAY_SCOPE, (sim, x) -> {
                        sim.kbHoldMs = x[0];
                        sim.kbHoldChance = x[1];
                    }, null));
            list.add(modernVelocity("via-velocity-txhold-" + on, protocol,
                    "Velocity bag tilbageholdte transaction-svar (transaction-mode)" + who, "% knockback fjernet",
                    new Param[]{new Param("kept", 0.0, 1.0, false), new Param("holdMs", 0, 1000, true)},
                    new double[]{1.0, 0}, new double[]{0.005, 2}, x -> (1.0 - x[0]) * 100.0, VIA_VELOCITY_TX_SCOPE,
                    (sim, x) -> {
                        sim.velocityHorizontal = x[0];
                        sim.txHoldMs = x[1];
                    }, null));
            Attack jumpReset = modernVelocity("via-velocity-jumpreset-" + on, protocol,
                    "Jump reset-modul i kamp" + who, "% af knockbacks nulstillet",
                    new Param[]{new Param("chance", 0.0, 1.0, false)}, new double[]{0.0}, new double[]{0.01},
                    x -> x[0] * 100.0, MOVEMENT_SCOPE, (sim, x) -> sim.jumpResetChance = x[0],
                    sim -> 100.0D * sim.jumpResets / Math.max(1, sim.knockbacksTaken - sim.explosionsTaken));
            jumpReset.effectUnit = "%";
            jumpReset.seeds = MANY_SEEDS;
            list.add(measured(jumpReset));
        }
    }

    /**
     * A fight on a 1.9+ client of {@code protocol}: a knockback about every second, explosions, two pushes in one tick
     * now and then, each S12 between the plugin's transactions; the setting's vanilla run is the floor, as for the
     * 1.8.9 velocity rows.
     */
    private static Attack modernVelocity(String id, int protocol, String cheat, String unit, Param[] params,
                                         double[] vanilla, double[] resolution, ToDoubleFunction<double[]> advantage,
                                         String[] scope, BiConsumer<ModernMovementSimulation, double[]> tweak,
                                         ToDoubleFunction<ModernMovementSimulation> measure) {
        boolean tickEnd = Protocols.sendsTickEnd(protocol);
        Attack a = new Attack(id, cheat, unit, params, vanilla, resolution, advantage, scope, SEEDS,
                (x, seed, sink) -> {
                    ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, 6_000,
                            ModernMovementSimulation.Cheat.NONE, tickEnd, 0, 0, sink);
                    modernFight(sim);
                    tweak.accept(sim, x);
                    sim.run();
                    if (measure == null) {
                        return null;
                    }
                    double m = measure.applyAsDouble(sim);
                    return new double[]{m, m, 0.0D};
                });
        a.floor = true;
        a.floorSlack = 0;
        a.modern = true;
        a.modernMovement = true;
        return a;
    }

    /** As {@code ModernVelocityTest.legit} in a fight. */
    static void modernFight(ModernMovementSimulation sim) {
        sim.bracketKnockback = true;
        sim.velocityEvery = 20;
        sim.explosionEvery = 60;
        sim.pairShare = 0.3D;
    }

    static List<Attack> all() {
        List<Attack> list = new ArrayList<>();
        // Reach and Hitbox: the vanilla combat simulation (mouse-over, interpolation, send rules).
        for (double[] line : new double[][]{{40, 15}, {150, 40}}) {
            for (double chance : new double[]{1.0, 0.5, 0.2}) {
                String id = "reach-" + pct(chance) + "-" + (int) line[0] + "ms";
                list.add(new Attack(id, "Reach, " + pct(chance) + " % af slagene over 3,0, " + (int) line[0] + " ms",
                        "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0},
                        new double[]{0.01}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS,
                        combat(line[0], line[1], (c, x) -> {
                            c.reach = x[0];
                            c.farHitChance = chance;
                        })));
            }
            list.add(new Attack("hitbox-" + (int) line[0] + "ms", "Hitbox (større boks), " + (int) line[0] + " ms",
                    "blokke pr. side", new Param[]{new Param("expand", 0.0, 0.6, false)}, new double[]{0.0},
                    new double[]{0.005}, x -> x[0], SimScenarios.COMBAT_SCOPE, SEEDS,
                    combat(line[0], line[1], (c, x) -> c.hitboxExpand = x[0])));
            // Misplace: the target shown closer; with block-hits its hit points show it (MisplaceA).
            for (boolean blockHits : new boolean[]{false, true}) {
                String id = "misplace" + (blockHits ? "-blockhit-" : "-") + (int) line[0] + "ms";
                list.add(new Attack(id, "Misplace (målet vist tættere)" + (blockHits ? " med block-hits" : "") + ", "
                        + (int) line[0] + " ms", "blokke tættere", new Param[]{new Param("shift", 0.0, 0.6, false)},
                        new double[]{0.0}, new double[]{0.005}, x -> x[0], SimScenarios.COMBAT_SCOPE, SEEDS,
                        combat(line[0], line[1], (c, x) -> {
                            c.misplace = x[0];
                            c.rightClickChance = blockHits ? 0.15 : 0.0;
                        })));
            }
        }
        // The target's own updates (red team 2026-12-22, after the per-release entity view): it turns its head every
        // other server tick (rotation-only packets restart 1.8.9's interpolation), or teleports on a quarter of its
        // updates (the near rule), while the attacker reaches or grows the box.
        list.add(new Attack("reach-headturn-40ms", "Reach, målet drejer hovedet hver anden tick (S16), 40 ms",
                "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0},
                new double[]{0.01}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS, combat(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.rotationChance = 1.0;
                })));
        list.add(new Attack("hitbox-headturn-40ms", "Hitbox, målet drejer hovedet hver anden tick (S16), 40 ms",
                "blokke pr. side", new Param[]{new Param("expand", 0.0, 0.6, false)}, new double[]{0.0},
                new double[]{0.005}, x -> x[0], SimScenarios.COMBAT_SCOPE, SEEDS, combat(40, 15, (c, x) -> {
                    c.hitboxExpand = x[0];
                    c.rotationChance = 1.0;
                })));
        list.add(new Attack("reach-teleports-40ms", "Reach, målet teleporterer ved hver 4. opdatering (S18), 40 ms",
                "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0},
                new double[]{0.01}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS, combat(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.teleportChance = 0.25;
                })));
        // 1.7.10 through ViaRewind: teleports lifted by 1/64, no near rule.
        list.add(new Attack("reach-teleports-1.7-40ms",
                "Reach på 1.7.10, målet teleporterer ved hver 4. opdatering, 40 ms", "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0},
                new double[]{0.01}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS, combat(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.teleportChance = 0.25;
                    c.protocol = Protocols.V1_7_6;
                })));
        // The attacker's own line and frames: more jitter or frame stalls make more views of the target possible, and
        // two fast players spread those views the most.
        list.add(new Attack("reach-jitter-40ms", "Reach bag selvskabt jitter, 40 ms", "blokke over 3,0",
                new Param[]{new Param("reach", 3.0, 4.5, false), new Param("jitterMs", 15, 200, true)},
                new double[]{3.0, 15}, new double[]{0.01, 5}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS,
                combat(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.jitterMs = x[1];
                })));
        list.add(new Attack("reach-stalls-40ms", "Reach bag egne frame-stop (0,5 % af frames), 40 ms",
                "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false),
                new Param("stallMs", 0, 600, true)}, new double[]{3.0, 0}, new double[]{0.01, 10}, x -> x[0] - 3.0,
                SimScenarios.COMBAT_SCOPE, SEEDS, combat(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.stallChance = 0.005;
                    c.stallMs = (long) x[1];
                })));
        list.add(new Attack("reach-fasttarget-150ms",
                "Reach mod et hurtigt mål (0,45 blokke/tick), angriberen strafer med fart, 150 ms",
                "blokke over 3,0", new Param[]{new Param("reach", 3.0, 4.5, false)}, new double[]{3.0},
                new double[]{0.01}, x -> x[0] - 3.0, SimScenarios.COMBAT_SCOPE, SEEDS, combat(150, 25, (c, x) -> {
                    c.reach = x[0];
                    c.targetSpeed = 0.45;
                    c.moveAccel = 0.1;
                })));
        modernReach(list);
        modernVelocity(list);
        modernBusy(list);
        modernBacktrack(list);
        // Timer and TickBase.
        list.add(network("timer", "Timer, konstant hastighed", "% hurtigere", 20,
                new Param[]{new Param("speed", 1.0, 1.2, false)}, new double[]{1.0}, new double[]{0.001},
                x -> (x[0] - 1.0) * 100.0, (c, x) -> c.timerSpeed = x[0]));
        // The same at 150 ms with jitter: half the round trip hides the first ticks.
        list.add(network("timer-150ms", "Timer, konstant hastighed", "% hurtigere", 150,
                new Param[]{new Param("speed", 1.0, 1.2, false)}, new double[]{1.0}, new double[]{0.001},
                x -> (x[0] - 1.0) * 100.0, (c, x) -> c.timerSpeed = x[0]));
        list.add(network("timer-slow", "Timer, langsom (konstant)", "% langsommere", 20,
                new Param[]{new Param("speed", 0.3, 1.0, false)}, new double[]{1.0}, new double[]{0.001},
                x -> (1.0 - x[0]) * 100.0, (c, x) -> c.timerSpeed = x[0]));
        // A slow timer behind short holds: every hold over 800 ms is a possible freeze that TimerB forgives.
        list.add(network("timer-slow-blink", "Timer, langsom bag korte Blink-hold", "% langsommere", 20,
                new Param[]{new Param("speed", 0.3, 1.0, false), new Param("holdMs", 0, 1500, true),
                        new Param("everyMs", 1000, 5000, true)}, new double[]{1.0, 0, 4000},
                new double[]{0.001, 10, 250}, x -> (1.0 - x[0]) * 100.0, (c, x) -> {
                    c.timerSpeed = x[0];
                    c.cheat = x[1] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BLINK;
                    c.cheatMs = (long) x[1];
                    c.blinkEveryMs = Math.max((long) x[2], (long) x[1] + 50);
                }));
        list.add(network("timer-pulse", "Timer Pulse (langsom/hurtig på skift)", "ms forspring pr. puls", 20,
                new Param[]{new Param("fast", 1.0, 3.0, false), new Param("fastTicks", 1, 40, true),
                        new Param("slow", 0.3, 1.0, false), new Param("slowTicks", 1, 80, true)},
                new double[]{1.0, 20, 1.0, 20}, new double[]{0.01, 1, 0.01, 1},
                x -> x[1] * 50.0 * (1.0 - 1.0 / x[0]), (c, x) -> {
                    c.cheat = NetworkSimulation.Cheat.TIMER_PULSE;
                    c.pulseFast = x[0];
                    c.pulseFastTicks = (int) x[1];
                    c.pulseSlow = x[2];
                    c.pulseSlowTicks = (int) x[3];
                }));
        for (NetworkSimulation.Cheat tb : new NetworkSimulation.Cheat[]{NetworkSimulation.Cheat.TICKBASE_PAST,
                NetworkSimulation.Cheat.TICKBASE_FUTURE}) {
            String name = tb == NetworkSimulation.Cheat.TICKBASE_PAST ? "past" : "future";
            list.add(network("tickbase-" + name, "TickBase " + (name.equals("past") ? "Past" : "Future"),
                    "ms forskudt", 20, new Param[]{new Param("ticks", 0, 8, true),
                            new Param("cooldownMs", 300, 5000, true)}, new double[]{0, 500}, new double[]{1, 50},
                    x -> x[0] * 50.0 + 1.0 / x[1], (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : tb;
                        c.tickShift = (int) x[0];
                        c.tickShiftCooldownMs = (long) x[1];
                        c.strafeHalfWidth = 3.0D;
                    }));
        }
        // TickBase Past at a distance, with some of the skipped ticks lost (LiquidBounce PauseAfterTick) and the rest made
        // up over several frames (catchUp: the game speed, 6 = all in one frame).
        for (int ping : new int[]{20, 150}) {
            list.add(network("tickbase-part-" + ping + "ms", "TickBase Past, kun en del af pausen hentet ind",
                    "ms forskudt", ping, new Param[]{new Param("ticks", 0, 8, true), new Param("lost", 0, 8, true),
                            new Param("catchUp", 1.2, 6.0, false), new Param("cooldownMs", 300, 5000, true)},
                    new double[]{0, 0, 6.0, 500}, new double[]{1, 1, 0.1, 50}, x -> x[0] * 50.0 + 1.0 / x[3], (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.TICKBASE_PAST;
                        c.tickShift = (int) x[0];
                        c.tickShiftLost = (int) x[1];
                        c.tickShiftCatchUp = x[2] >= 6.0 ? 0.0 : x[2];
                        c.tickShiftCooldownMs = (long) x[3];
                        c.strafeHalfWidth = 3.0D;
                    }));
        }
        // Backtrack, FakeLag, Blink, PingSpoof on a 20 ms and an 80 ms line.
        for (int ping : new int[]{20, 80}) {
            list.add(network("backtrack-" + ping + "ms", "Backtrack, alle indgående pakker holdt i kamp", "ms", ping,
                    new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                    x -> x[0], (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = (long) x[0];
                    }));
            list.add(network("smart-backtrack-" + ping + "ms", "Smart Backtrack (efter egne slag, chance, flush tættere)",
                    "ms i snit pr. slag", ping, new Param[]{new Param("maxMs", 0, 500, true),
                            new Param("minShare", 0.0, 1.0, false), new Param("chance", 0.05, 1.0, false)},
                    new double[]{0, 1.0, 1.0}, new double[]{5, 0.05, 0.05},
                    x -> x[2] * x[0] * (1.0 + x[1]) / 2.0, (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.SMART_BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.cheatMinMs = Math.max(1, Math.round(x[0] * x[1]));
                        c.cheatChance = x[2];
                    }));
            // Released in the client's tick (a tick event), as most clients do: the held answers come where a slow
            // frame's would.
            list.add(network("smart-backtrack-tick-" + ping + "ms", "Smart Backtrack, pakkerne slippes i klientens tick",
                    "ms i snit pr. slag", ping, new Param[]{new Param("maxMs", 0, 500, true),
                            new Param("minShare", 0.0, 1.0, false), new Param("chance", 0.05, 1.0, false)},
                    new double[]{0, 1.0, 1.0}, new double[]{5, 0.05, 0.05},
                    x -> x[2] * x[0] * (1.0 + x[1]) / 2.0, (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.SMART_BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.cheatMinMs = Math.max(1, Math.round(x[0] * x[1]));
                        c.cheatChance = x[2];
                        c.cheatOnTick = true;
                    }));
            list.add(network("selective-backtrack-" + ping + "ms", "Selektiv Backtrack (kun målets bevægelser væk)",
                    "ms", ping, new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                    x -> x[0], (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.SELECTIVE_BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.strafeHalfWidth = 3.0D;
                    }));
            list.add(measured(network("fakelag-" + ping + "ms", "FakeLag (egne pakker holdt tilfældigt, pause efter slag)",
                    "ms længste faktiske hold", ping, new Param[]{new Param("maxMs", 0, 1000, true),
                            new Param("minShare", 0.0, 1.0, false), new Param("recoilMs", 0, 1000, true)},
                    new double[]{0, 1.0, 250}, new double[]{5, 0.05, 25},
                    x -> x[0] * (1.0 + x[1]) / 2.0, (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.RANDOM_FAKELAG;
                        c.cheatMs = (long) x[0];
                        c.cheatMinMs = Math.max(1, Math.round(x[0] * x[1]));
                        c.recoilMs = (long) x[2];
                    })));
        }
        // LagRange 2026-12-22: while the target walks up, the own packets are held or the whole client sleeps, and the
        // tick that shows it in reach lets everything go. With a player's own clicks, five minutes with seven fights.
        for (int ping : new int[]{20, 80, 150}) {
            for (boolean sleeps : new boolean[]{false, true}) {
                list.add(measured(network("lagrange-" + (sleeps ? "sleep-" : "hold-") + ping + "ms", "LagRange, "
                                + (sleeps ? "klienten sover" : "egne pakker holdt") + " mens målet kommer i rækkevidde",
                        "ms længste faktiske hold", ping, new Param[]{new Param("maxMs", 0, 1000, true),
                                new Param("minShare", 0.0, 1.0, false), new Param("pauseMs", 0, 2000, true)},
                        new double[]{0, 1.0, 500}, new double[]{5, 0.05, 25},
                        x -> x[0] * (1.0 + x[1]) / 2.0, (c, x) -> {
                            SimScenarios.longFights(c);
                            c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.LAG_RANGE;
                            c.cheatMs = (long) x[0];
                            c.cheatMinMs = Math.max(1, Math.round(x[0] * x[1]));
                            c.recoilMs = (long) x[2];
                            c.lagRangeFreezes = sleeps;
                            c.strafeHalfWidth = 4.0D;
                        })));
            }
        }
        // Review 2026-12-20 (Reach/Backtrack bypasses): Backtrack that starves the calm baselines, on mobs, above the
        // 80 ms floor; ack-only holds that hide reach; holds after a respawn or a teleport.
        for (int ping : new int[]{20, 80, 100}) {
            if (ping != 100) {
                list.add(lag(network("backtrack-filler-" + ping + "ms",
                        "Backtrack + fyldangreb på et ukendt entity-id hvert sekund", "ms", ping,
                        new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                        x -> x[0], (c, x) -> {
                            c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                            c.cheatMs = (long) x[0];
                            c.fillerAttackMs = 900;
                        })));
                list.add(lag(network("backtrack-mob-" + ping + "ms", "Backtrack mod en mob, kamp uden pause", "ms",
                        ping, new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                        x -> x[0], (c, x) -> {
                            c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                            c.cheatMs = (long) x[0];
                            c.mobType = 54;
                            c.fights = new long[][]{{5_000, c.durationMs}};
                        })));
            } else {
                list.add(lag(network("backtrack-100ms", "Backtrack, alle indgående pakker holdt i kamp (floor over 80 ms)",
                        "ms", ping, new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0},
                        new double[]{5}, x -> x[0], (c, x) -> {
                            c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                            c.cheatMs = (long) x[0];
                        })));
            }
            list.add(lag(network("backtrack-continuous-" + ping + "ms", "Backtrack, kamp uden pause fra 5 s", "ms", ping,
                    new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                    x -> x[0], (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.fights = new long[][]{{5_000, c.durationMs}};
                    })));
        }
        // The same fight without a pause, opened for a moment now and then: some answer comes on time.
        for (int ping : new int[]{20, 80}) {
            list.add(lag(network("pulse-backtrack-continuous-" + ping + "ms", "Backtrack åbnet kort igen og igen, kamp"
                            + " uden pause fra 5 s", "ms i snit", ping, new Param[]{new Param("holdMs", 0, 500, true),
                            new Param("everyMs", 200, 6000, true)}, new double[]{0, 1000}, new double[]{5, 50},
                    x -> x[0] * (1.0 - Math.min(1.0, (x[0] / 2.0 + 50.0) / x[1])), (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.PULSE_BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.pulseEveryMs = (long) x[1];
                        c.fights = new long[][]{{5_000, c.durationMs}};
                    })));
        }
        // Red team 2026-12-22 (#336), with the transaction the plugin writes after every tick's moves: Backtrack that
        // lets everything through right before its own hit, that lets the answers before the moves through, and that
        // opens for a moment now and then.
        for (Object[] kind : new Object[][]{
                {"flush", NetworkSimulation.Cheat.FLUSH_ON_HIT, "alt slippes løs lige før slaget"},
                {"split", NetworkSimulation.Cheat.SPLIT_BACKTRACK, "kun fra målets bevægelser og frem holdt"},
                {"pulse", NetworkSimulation.Cheat.PULSE_BACKTRACK, "åbnet kort igen og igen"}}) {
            NetworkSimulation.Cheat cheat = (NetworkSimulation.Cheat) kind[1];
            for (int ping : new int[]{20, 80}) {
                list.add(network(kind[0] + "-backtrack-" + ping + "ms", "Backtrack, " + kind[2], "ms", ping,
                        new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                        x -> x[0], (c, x) -> {
                            c.postTransaction = true;
                            c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : cheat;
                            c.cheatMs = (long) x[0];
                        }));
            }
        }
        // Review 2026-12-20 (BacktrackF/G): Smart Backtrack over 80 ms against one or two opponents, Backtrack in short
        // fights. (A client that freezes 160 ms every second while fighting does not blind BacktrackG: its test
        // aFreezeEverySecondDoesNotHideTheBacktrack.)
        for (boolean twin : new boolean[]{false, true}) {
            list.add(network("smart-backtrack-" + (twin ? "twin-" : "") + "150ms", "Smart Backtrack (efter egne slag,"
                            + " chance, flush tættere)" + (twin ? ", slag skiftevis på to modstandere" : ""),
                    "ms i snit pr. slag", 150, new Param[]{new Param("maxMs", 0, 500, true),
                            new Param("minShare", 0.0, 1.0, false), new Param("chance", 0.05, 1.0, false)},
                    new double[]{0, 1.0, 1.0}, new double[]{5, 0.05, 0.05},
                    x -> x[2] * x[0] * (1.0 + x[1]) / 2.0, (c, x) -> {
                        c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.SMART_BACKTRACK;
                        c.cheatMs = (long) x[0];
                        c.cheatMinMs = Math.max(1, Math.round(x[0] * x[1]));
                        c.cheatChance = x[2];
                        c.twinTarget = twin;
                    }));
        }
        list.add(lag(network("backtrack-shortfights-20ms", "Backtrack, korte kampe (2 s hvert 10. s)", "ms", 20,
                new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5},
                x -> x[0], (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = (long) x[0];
                    c.fights = new long[11][];
                    for (int i = 0; i < c.fights.length; i++) {
                        c.fights[i] = new long[]{10_000 + i * 10_000L, 12_000 + i * 10_000L};
                    }
                })));
        list.add(measured(new Attack("ackhold-reach-40ms",
                "Reach skjult af ack-hold (C0F holdt, målet vist friskt, kun slag modellen tillader), 40 ms",
                "blokke over 3,0 (længste slag)", new Param[]{new Param("reach", 3.0, 4.5, false),
                new Param("holdMs", 0, 300, true)}, new double[]{3.0, 0}, new double[]{0.01, 5}, x -> x[0] - 3.0,
                SimScenarios.COMBAT_SCOPE, SEEDS, combatReach(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.ackHoldMs = (long) x[1];
                    c.smartReach = true;
                }))));
        // Red team 2026-12-22 (#336): only the answers right after the target's moves held, the ping left alone; every
        // tick phase, as BacktrackF tells the two answers apart by the client's ticks.
        list.add(measured(new Attack("ackhold-split-reach-40ms",
                "Reach skjult af ack-hold, kun svarene efter målets bevægelser holdt, 40 ms",
                "blokke over 3,0 (længste slag)", new Param[]{new Param("reach", 3.0, 4.5, false),
                new Param("holdMs", 0, 300, true)}, new double[]{3.0, 0}, new double[]{0.01, 5}, x -> x[0] - 3.0,
                SimScenarios.COMBAT_SCOPE, SEEDS, combatReach(40, 15, (c, x) -> {
                    c.reach = x[0];
                    c.ackHoldMs = (long) x[1];
                    c.ackHoldAfterMoves = true;
                    c.smartReach = true;
                    c.tickPhase = (c.seed / 101 * 2 - 1) / 10.0D;
                }))));
        list.add(measured(new Attack("spawnhold-reach-40ms", "Reach mens svarene holdes efter et respawn, 40 ms",
                "blokke over 3,0 (længste slag)", new Param[]{new Param("reach", 3.0, 4.5, false),
                new Param("holdMs", 0, 1000, true)}, new double[]{3.0, 0}, new double[]{0.01, 10}, x -> x[0] - 3.0,
                SimScenarios.COMBAT_SCOPE, SEEDS, combatReach(40, 15, (c, x) -> {
                    c.respawnEveryTicks = 100;
                    c.eventHoldMs = (long) x[1];
                    c.holdReach = x[0];
                }))));
        list.add(measured(new Attack("teleporthold-reach-40ms", "Reach mens C06 og svarene holdes efter en S08, 40 ms",
                "blokke over 3,0 (længste slag)", new Param[]{new Param("reach", 3.0, 4.5, false),
                new Param("holdMs", 0, 1000, true)}, new double[]{3.0, 0}, new double[]{0.01, 10}, x -> x[0] - 3.0,
                SimScenarios.COMBAT_SCOPE, SEEDS, combatReach(40, 15, (c, x) -> {
                    c.teleportEveryTicks = 100;
                    c.eventHoldMs = (long) x[1];
                    c.holdReach = x[0];
                }))));
        // Red team 2026-12-22: the attack of a tick is sent at once, its flying packet and the following ticks' held
        // while the client keeps answering, so the server registers the hit a hold later than the client made it.
        String[] tickBankScope = Arrays.copyOf(SimScenarios.COMBAT_SCOPE, SimScenarios.COMBAT_SCOPE.length + 1);
        tickBankScope[tickBankScope.length - 1] = "TickBase";
        for (int ping : new int[]{20, 80}) {
            list.add(measured(new Attack("tickbank-" + ping + "ms",
                    "Slag banket foran tilbageholdte ticks (flying holdt, svar sendt), " + ping + " ms",
                    "blokke over 3,0 (længste slag)",
                    new Param[]{new Param("holdTicks", 0, 8, true), new Param("everyTicks", 10, 200, true)},
                    new double[]{0, 40}, new double[]{1, 5}, x -> x[0] * 50.0 + 1.0 / x[1], tickBankScope, SEEDS,
                    combatReach(ping, 15, (c, x) -> {
                        c.flyingHoldTicks = (int) x[0];
                        c.flyingHoldEvery = Math.max((int) x[1], c.flyingHoldTicks + 2);
                        c.flyingHoldBank = true;
                    }))));
        }
        list.add(network("blink", "Blink (egne pakker holdt, keep-alive-svar slipper)", "ms", 20,
                new Param[]{new Param("holdMs", 0, 3000, true), new Param("everyMs", 2000, 20000, true)},
                new double[]{0, 4000}, new double[]{10, 250}, x -> x[0] + 1e-6 / x[1], (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BLINK;
                    c.cheatMs = (long) x[0];
                    c.blinkEveryMs = Math.max((long) x[1], (long) x[0] + 50);
                }));
        list.add(network("blink-slinky", "Blink (alle egne pakker holdt, keep-alive-svar med)", "ms", 20,
                new Param[]{new Param("holdMs", 0, 3000, true), new Param("everyMs", 2000, 20000, true)},
                new double[]{0, 4000}, new double[]{10, 250}, x -> x[0] + 1e-6 / x[1], (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BLINK;
                    c.cheatMs = (long) x[0];
                    c.blinkEveryMs = Math.max((long) x[1], (long) x[0] + 50);
                    c.blinkHoldsKeepAlives = true;
                }));
        // Lengths drawn per blink give BlinkD no equal ones, two shorter ones between the long ones hide those
        // among them (BlinkF), a line held both ways (Slinky Both, a lag switch) gives no answers on time, and one blink
        // per 20 s no second one soon after. Blinks to move, without a hit in them (BacktrackE judges those); the lag
        // switch fights on. Each at a low ping and at 150 ms, where a lost packet stalls a legit player longer (a delay
        // held from login on gives a cheat the same room).
        for (int ping : new int[]{20, 150}) {
            list.add(blink("blink-random-" + ping + "ms", "Blink af skiftende længde hvert 4. s", ping, 4_000, 0, false,
                    false));
            list.add(blink("blink-mixed-" + ping + "ms", "Blink hvert 4. s, to af tre 240 ms kortere", ping, 4_000, 240, false,
                    false));
            list.add(blink("blink-both-" + ping + "ms", "Blink begge veje af skiftende længde hvert 4. s", ping, 4_000, 0, true,
                    false));
            list.add(blink("blink-rare-" + ping + "ms", "Blink af skiftende længde hvert 20. s", ping, 20_000, 0, false,
                    false));
            list.add(blink("lagswitch-" + ping + "ms", "Lag switch begge veje hvert 1,5 s i kamp", ping, 1_500, 0, true, true));
        }
        // AutoBlock (2026-12-22, #426): a block-hit in the client's own packet order whose release reaches the server
        // together with the next block, so the sword never seems to come down.
        for (int ping : new int[]{20, 80, 150}) {
            list.add(autoBlock("autoblock-" + ping + "ms", ping, false));
            list.add(autoBlock("autoblock-answers-" + ping + "ms", ping, true));
            list.add(blinkBlock("autoblock-blink-" + ping + "ms", ping));
        }
        list.add(network("pingspoof", "PingSpoof (keep-alives og transactions holdt)", "ms", 20,
                new Param[]{new Param("holdMs", 0, 1000, true)}, new double[]{0}, new double[]{5}, x -> x[0],
                (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.PINGSPOOF;
                    c.cheatMs = (long) x[0];
                    c.knockbackMoves = true;
                }));
        list.add(network("pingspoof-keepalive", "PingSpoof PingOnly (kun keep-alives holdt)", "ms", 20,
                new Param[]{new Param("holdMs", 0, 1000, true)}, new double[]{0}, new double[]{5}, x -> x[0],
                (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.PINGSPOOF_KEEPALIVE;
                    c.cheatMs = (long) x[0];
                }));
        list.add(network("pingspoof-transaction", "PingSpoof kun transactions (C0F holdt, keep-alives slipper)", "ms",
                20, new Param[]{new Param("holdMs", 0, 500, true)}, new double[]{0}, new double[]{5}, x -> x[0],
                (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.TRANSACTION_DELAY;
                    c.cheatMs = (long) x[0];
                    c.knockbackMoves = true;
                }));
        // Clickers.
        list.add(network("clicker-lognormal", "Autoclicker, log-normal (\"Human\")", "CPS i snit", 20,
                new Param[]{new Param("cps", 6, 20, false), new Param("spread", 0, 6, false),
                        new Param("sigma", 0.05, 0.9, false)},
                new double[]{6, 0, 0.45}, new double[]{0.1, 0.25, 0.025}, x -> x[0], (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.LOGNORMAL;
                    c.cpsMin = x[0] - x[1] / 2.0;
                    c.cpsMax = x[0] + x[1] / 2.0;
                    c.clickSigma = x[2];
                }));
        list.add(network("clicker-fixed", "Autoclicker, fast delay med jitter", "CPS", 20,
                new Param[]{new Param("cps", 4, 20, false), new Param("jitterMs", 0, 80, false)},
                new double[]{4, 40}, new double[]{0.1, 2}, x -> x[0] <= 4 ? 0 : x[0], (c, x) -> {
                    if (x[0] <= 4) {
                        return; // vanilla: the simulator's hand
                    }
                    c.clicker = NetworkSimulation.Clicker.FIXED;
                    c.cpsMin = x[0];
                    c.clickJitterMs = Math.min(x[1], 1000.0 / x[0] - 10);
                }));
        list.add(network("clicker-bounded", "Autoclicker, ligefordelt delay (min-max)", "CPS i snit", 20,
                new Param[]{new Param("minDelayMs", 45, 250, false), new Param("rangeMs", 0, 200, false)},
                new double[]{250, 0}, new double[]{1, 2},
                x -> x[0] >= 250 && x[1] == 0 ? 0 : 1000.0 / (x[0] + x[1] / 2.0), (c, x) -> {
                    if (x[0] >= 250 && x[1] == 0) {
                        return; // vanilla: the simulator's hand
                    }
                    c.clicker = NetworkSimulation.Clicker.BOUNDED;
                    c.cpsMax = 1000.0 / x[0];
                    c.cpsMin = 1000.0 / (x[0] + x[1]);
                }));
        // Clickers built to pass as a hand (docs/checks/autoclicker.md, "Red team").
        list.add(network("clicker-humanized", "Autoclicker, humaniseret (log-normal, drift, nølen, I-serier brudt)",
                "CPS i snit", 20, new Param[]{new Param("cps", 6, 24, false), new Param("sigma", 0.05, 0.9, false),
                        new Param("hesitation", 0.0, 0.3, false)},
                new double[]{6, 0.45, 0.05}, new double[]{0.1, 0.025, 0.01}, x -> x[0], (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.HUMANIZED;
                    c.cpsMin = x[0] - 1.5;
                    c.cpsMax = x[0] + 1.5;
                    c.clickSigma = x[1];
                    c.hesitationChance = x[2];
                }));
        list.add(network("clicker-playback", "Optagede håndklik (delta002) afspillet hurtigere", "CPS i snit", 20,
                new Param[]{new Param("speed", 1.0, 3.0, false)}, new double[]{1.0}, new double[]{0.01},
                x -> HandClicks.cps() * x[0], (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.PLAYBACK;
                    c.playbackTicks = HandClicks.ticks();
                    c.playbackSpeed = x[0];
                }));
        list.add(network("clicker-butterfly", "Butterfly-emulering (to fingre, par af klik)", "CPS i snit", 20,
                new Param[]{new Param("cps", 8, 30, false), new Param("pairMs", 2, 40, false),
                        new Param("sigma", 0.02, 0.5, false)},
                new double[]{8, 30, 0.5}, new double[]{0.1, 1, 0.01}, x -> x[0], (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.BUTTERFLY;
                    c.cpsMin = x[0];
                    c.pairMs = x[1];
                    c.clickSigma = x[2];
                }));
        list.add(network("clicker-drag", "Drag-click-emulering (drag, pause, drag)", "CPS i snit i kamp", 20,
                new Param[]{new Param("dragCps", 15, 60, false), new Param("dragMs", 200, 3000, true),
                        new Param("gapMs", 100, 3000, true)},
                new double[]{15, 1000, 3000}, new double[]{0.25, 25, 25},
                x -> x[0] <= 15 ? 0 : x[0] * x[1] / (x[1] + x[2]), (c, x) -> {
                    if (x[0] <= 15) {
                        return; // vanilla: the simulator's hand
                    }
                    c.clicker = NetworkSimulation.Clicker.DRAG;
                    c.dragCps = x[0];
                    c.dragMs = x[1];
                    c.dragGapMs = x[2];
                }));
        list.add(network("clicker-burst", "Autoclicker i ryk (tændt 2-10 s, slukket 0,5-6 s)", "CPS i rykkene", 20,
                new Param[]{new Param("cps", 8, 24, false), new Param("spread", 0.0, 0.8, false),
                        new Param("onMs", 2000, 10000, true), new Param("offMs", 500, 6000, true)},
                new double[]{8, 0.3, 2000, 6000}, new double[]{0.1, 0.02, 100, 100}, x -> x[0], (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.BURST;
                    double mean = 1000.0 / x[0];
                    c.cpsMax = 1000.0 / (mean * (1.0 - x[1]));
                    c.cpsMin = 1000.0 / (mean * (1.0 + x[1]));
                    c.burstOnMs = x[2];
                    c.burstOffMs = x[3];
                }));
        list.add(network("clicker-ticks", "Autoclicker i klienten, der trækker hele tick-mellemrum (0, 1, 2, 3+)",
                "CPS i snit", 20, new Param[]{new Param("p0", 0.0, 0.4, false), new Param("p2", 0.0, 0.6, false),
                        new Param("pTail", 0.0, 0.3, false)},
                new double[]{0.0, 0.6, 0.3}, new double[]{0.005, 0.005, 0.005}, RedTeam::tickClickerCps, (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.TICKS;
                    c.tickP0 = x[0];
                    c.tickP2 = x[1];
                    c.tickPTail = x[2];
                }));
        list.add(network("clicker-ticks-capped", "Som clicker-ticks med længere hale og CPS-loft lige under AutoClickerA"
                + " (21/s over 1 og 3 s)", "CPS i snit", 20, new Param[]{new Param("p0", 0.0, 0.5, false),
                        new Param("p2", 0.0, 0.6, false), new Param("pTail", 0.0, 0.3, false),
                        new Param("tailMean", 0.5, 6.0, false)},
                new double[]{0.0, 0.6, 0.3, 1.5}, new double[]{0.005, 0.005, 0.005, 0.05},
                x -> Math.min(21.0, tickClickerCps(x)), (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.TICKS;
                    c.tickP0 = x[0];
                    c.tickP2 = x[1];
                    c.tickPTail = x[2];
                    c.tickTailMean = x[3];
                    c.tickCap20 = 21;
                    c.tickCap60 = 63;
                }));
        // The fitted hands' click model (docs/HUMAN-MODEL.md) without a hand's fatigue.
        list.add(network("clicker-human-model", "Autoclicker, der klikker som menneskemodellen uden at blive træt",
                "CPS i snit", 20, new Param[]{new Param("cps", 8, 24, false), new Param("cv", 0.05, 0.6, false),
                        new Param("double", 0.0, 0.2, false), new Param("hesitation", 0.0, 0.2, false)},
                new double[]{8, 0.12, 0.0, 0.15}, new double[]{0.1, 0.02, 0.005, 0.01}, x -> humanCps(x), (c, x) -> {
                    c.clicker = NetworkSimulation.Clicker.HUMAN;
                    c.humanClicks = new HumanClicks.Skill("model", 1000.0D / x[0], x[1], x[2], x[3], HESITATION_MS,
                            0.0D, 0.0D);
                }));
        // A bounded clicker, hidden in the packets around it (2026-12-22): short fights with long breaks, clicks on the
        // ground, and a sword block between the hits.
        list.add(network("clicker-fights", "Autoclicker i korte kampe (3-8 s) med 35 s pause", "CPS", 20,
                new Param[]{new Param("cps", 6, 24, false), new Param("spread", 0.0, 0.8, false),
                        new Param("fightMs", 3000, 8000, true)},
                new double[]{6, 0.3, 3000}, new double[]{0.1, 0.02, 250}, x -> x[0], (c, x) -> {
                    boundedClicker(c, x[0], x[1]);
                    c.fights = new long[(int) Math.ceil(60_000 / x[2])][]; // 60 s of clicking, as the other clickers
                    long at = 20_000;
                    for (int f = 0; f < c.fights.length; f++, at += 35_000) {
                        c.fights[f] = new long[]{at, at += (long) x[2]};
                    }
                    c.durationMs = at;
                }));
        list.add(network("clicker-ground", "Autoclicker, en del af klikkene rammer jorden", "CPS på målet", 20,
                new Param[]{new Param("cps", 6, 24, false), new Param("spread", 0.0, 0.8, false),
                        new Param("ground", 0.0, 0.5, false)},
                new double[]{6, 0.3, 0.0}, new double[]{0.1, 0.02, 0.01}, x -> x[0] * (1.0 - x[2]), (c, x) -> {
                    boundedClicker(c, x[0], x[1]);
                    c.groundShare = x[2];
                }));
        list.add(network("clicker-blockhit", "Autoclicker med et tick sværdblok efter en del af klikkene", "CPS i snit",
                20, new Param[]{new Param("cps", 6, 24, false), new Param("spread", 0.0, 0.8, false),
                        new Param("block", 0.0, 0.5, false)},
                // A tick of the block swallows cps / 20 clicks.
                new double[]{6, 0.3, 0.0}, new double[]{0.1, 0.02, 0.01}, x -> x[0] * (1.0 - x[2] * x[0] / 20.0),
                (c, x) -> {
                    boundedClicker(c, x[0], x[1]);
                    c.blockShare = x[2];
                }));
        for (int mode = 0; mode < 3; mode++) {
            // Aim: smoothing in the KillAura simulation (1.8.9 mouse steps, render and tick order, fights in front):
            // rounded by a "GCD fix", whole counts in one frame per tick, or whole counts spread over the frames.
            boolean counts = mode > 0;
            boolean frames = mode == 2;
            Attack aim = new Attack(frames ? "aim-smoothing-frames" : counts ? "aim-smoothing-mouse" : "aim-smoothing",
                    frames ? "Aim-smoothing gennem hele musetællinger spredt over alle frames (som en AimAssist)"
                    : counts ? "Aim-smoothing gennem hele musetællinger, én gang pr. tick"
                    : "Aim-smoothing med \"GCD-fix\" (drejet rundet til musetrin)",
                    "andel af vinklen pr. tick", new Param[]{new Param("share", 0.0, 1.0, false),
                    new Param("spread", 0.0, 0.8, false), new Param("noiseDeg", 0.0, 3.0, false)},
                    new double[]{0.0, 0.0, 0.0}, new double[]{0.01, 0.02, 0.05}, x -> x[0], AIM_SCOPE, SEEDS,
                    (x, seed, sink) -> {
                        KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                        if (x[0] > 0) {
                            p.aura = KillAuraSimulation.Aura.SMOOTH;
                            p.smoothMin = Math.max(0.01, x[0] - x[1] / 2.0);
                            p.smoothMax = Math.min(1.0, x[0] + x[1] / 2.0);
                            p.smoothNoiseDeg = x[2];
                            p.smoothMouseCounts = counts;
                            p.smoothFrames = frames;
                        }
                        new KillAuraSimulation(p, seed).run(sink);
                        return null;
                    });
            aim.floor = true;
            list.add(aim);
        }
        list.add(assistOnHand("aim-assist-hand", "AimAssist oven på en rigtig hånd (menneskemodellen, optagede kampe)"));
        list.add(smoothInFight("aim-fight-linear", "Aim-smoothing med fast hastighed mod bevægelige modstandere",
                "grader pr. tick", KillAuraSimulation.SmoothShape.LINEAR, new Param("speedDeg", 0.0, 30.0, false), 0.5,
                0.0, 2.6, 0.8, 0));
        list.add(smoothInFight("aim-fight-eased", "Aim-smoothing ad en blød kurve mod bevægelige modstandere",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.EASED, new Param("share", 0.0, 1.0, false),
                0.02, 0.0, 2.4, 0.91, 0));
        list.add(smoothInFight("aim-fight-momentum", "Aim-smoothing med momentum mod bevægelige modstandere",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.MOMENTUM, new Param("share", 0.0, 1.0, false),
                0.02, 0.236, 2.76, 0.91, 0));
        list.add(smoothInFight("aim-fight-jitter", "Aim-smoothing med støj i hele musetællinger mod bevægelige modstandere",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.SHARE, new Param("share", 0.0, 1.0, false),
                0.02, 0.0, 2.65, 0.75, 4));
        // Aim smoothing shapes other than a share of the angle (2026-12-20, red team item 3), all played out over the
        // frames (bit-exact mouse arithmetic): a capped constant speed, an eased (Bezier) path, a share plus momentum,
        // and a share with correlated noise and whole-count noise. Strength = x[0] (degrees per tick for linear).
        list.add(smoothShape("aim-smoothing-linear", "Aim-smoothing med fast hastighed (lineær), over alle frames",
                "grader pr. tick", KillAuraSimulation.SmoothShape.LINEAR, new Param[]{new Param("speedDeg", 0.0, 30.0,
                        false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false)},
                new double[]{0.1, 0.05, 0.05}));
        list.add(smoothShape("aim-smoothing-eased", "Aim-smoothing ad en blød kurve (Bezier ease-in/out), over alle frames",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.EASED, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false)},
                new double[]{0.01, 0.05, 0.05}));
        list.add(smoothShape("aim-smoothing-momentum", "Aim-smoothing med momentum (andel + sidste drej), over alle frames",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.MOMENTUM, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("momentum", 0.0, 0.9, false), new Param("noiseDeg", 0.0, 3.0, false),
                        new Param("noiseCorr", 0.0, 0.95, false)}, new double[]{0.01, 0.02, 0.05, 0.05}));
        list.add(smoothShape("aim-smoothing-jitter", "Aim-smoothing med glidende støj og tilfældige musetællinger",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.SHARE, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false),
                        new Param("noiseCounts", 0, 8, true)}, new double[]{0.01, 0.05, 0.05, 1}));
        // Aim assist that turns the yaw only (2026-12-21, #123): the hand is off the mouse in fights, so the pitch keeps
        // its float while the yaw closes a share of the angle to the target in whole mouse counts over the frames.
        Attack yawOnly = new Attack("aim-assist-yaw-only", "AimAssist kun vandret (pitch frosset), hele musetællinger"
                + " over alle frames", "andel af vinklen pr. tick", new Param[]{new Param("share", 0.0, 1.0, false),
                new Param("spread", 0.0, 0.8, false), new Param("noiseDeg", 0.0, 3.0, false)},
                new double[]{0.0, 0.0, 0.0}, new double[]{0.01, 0.02, 0.05}, x -> x[0], AIM_SCOPE, SEEDS,
                (x, seed, sink) -> {
                    KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                    if (x[0] > 0) {
                        p.aura = KillAuraSimulation.Aura.SMOOTH;
                        p.smoothMin = Math.max(0.01, x[0] - x[1] / 2.0);
                        p.smoothMax = Math.min(1.0, x[0] + x[1] / 2.0);
                        p.smoothNoiseDeg = x[2];
                        p.smoothMouseCounts = true;
                        p.smoothFrames = true;
                        p.smoothYawOnly = true;
                    }
                    new KillAuraSimulation(p, seed).run(sink);
                    return null;
                });
        yawOnly.floor = true;
        list.add(yawOnly);
        // The other smoothing shapes turning the yaw only (2026-12-22, #381): every other aim check passes their strongest
        // settings, so these rows hold what AimP's frozen pitch alone adds.
        list.add(smoothShape("aim-yaw-only-linear", "AimAssist kun vandret, fast hastighed, over alle frames",
                "grader pr. tick", KillAuraSimulation.SmoothShape.LINEAR, new Param[]{new Param("speedDeg", 0.0, 30.0,
                        false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false)},
                new double[]{0.1, 0.05, 0.05}, true));
        list.add(smoothShape("aim-yaw-only-eased", "AimAssist kun vandret, blød kurve (Bezier), over alle frames",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.EASED, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false)},
                new double[]{0.01, 0.05, 0.05}, true));
        list.add(smoothShape("aim-yaw-only-momentum", "AimAssist kun vandret, andel + momentum, over alle frames",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.MOMENTUM, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("momentum", 0.0, 0.9, false), new Param("noiseDeg", 0.0, 3.0, false),
                        new Param("noiseCorr", 0.0, 0.95, false)}, new double[]{0.01, 0.02, 0.05, 0.05}, true));
        list.add(smoothShape("aim-yaw-only-jitter", "AimAssist kun vandret, glidende støj og tilfældige musetællinger",
                "andel af vinklen pr. tick", KillAuraSimulation.SmoothShape.SHARE, new Param[]{new Param("share", 0.0,
                        1.0, false), new Param("noiseDeg", 0.0, 3.0, false), new Param("noiseCorr", 0.0, 0.95, false),
                        new Param("noiseCounts", 0, 8, true)}, new double[]{0.01, 0.05, 0.05, 1}, true));
        // An aura whose smoothing leaves no tick-to-tick pattern (2026-12-22, #243): a new random share every tick towards
        // a point that drifts over a strafing player, whole mouse counts over the frames, some clicks missed. Ten minutes
        // of fights: AimH judges how each turn onto the player starts.
        Attack randomShare = new Attack("aura-random-share", "KillAura der drejer en ny tilfældig andel hver tick mod et"
                + " vandrende punkt på en modstander i bevægelse (10 minutter)", "andel af vinklen pr. tick",
                new Param[]{new Param("share", 0.0, 1.0, false), new Param("spread", 0.0, 0.8, false),
                        new Param("wander", 0.0, 0.5, false)},
                new double[]{0.0, 0.0, 0.0}, new double[]{0.02, 0.04, 0.05}, x -> x[0], AIM_SCOPE, SEEDS,
                (x, seed, sink) -> {
                    AuraSimulation.Profile p = new AuraSimulation.Profile();
                    p.durationMs = 600_000.0D;
                    if (x[0] > 0) {
                        p.aura = true;
                        p.shareMin = Math.max(0.01, x[0] - x[1] / 2.0);
                        p.shareMax = Math.min(1.0, x[0] + x[1] / 2.0);
                        p.point = AuraSimulation.Point.WANDER;
                        p.wander = x[2];
                        p.missShare = 0.15D;
                        p.inset = 0.1D;
                    }
                    new AuraSimulation(p, seed).run(sink);
                    return null;
                });
        randomShare.floor = true;
        list.add(randomShare);
        attackOrder(list);
        // Server lag: a legit player while the server's main thread stalls or runs slow. Any flag is a false one.
        list.add(serverLag("serverlag-stall", "Serverlag: main thread står stille hvert 10. s (GC, langsomt tick)",
                "ms stop", new Param("stallMs", 0, 5000, true), new double[]{0}, new double[]{10},
                x -> x[0], (c, x) -> c.serverStalls = stalls((long) x[0], 10_000, c.durationMs)));
        list.add(serverLag("serverlag-stall-catchup", "Serverlag: stop hvert 10. s, de tabte ticks indhentes bagefter",
                "ms stop", new Param("stallMs", 0, 5000, true), new double[]{0}, new double[]{10},
                x -> x[0], (c, x) -> {
                    c.serverStalls = stalls((long) x[0], 10_000, c.durationMs);
                    c.serverCatchUp = true;
                }));
        list.add(serverLag("serverlag-tps", "Serverlag: lav TPS hele tiden", "TPS under 20",
                new Param("tps", 5.0, 20.0, false), new double[]{20.0}, new double[]{0.1}, x -> 20.0 - x[0],
                (c, x) -> c.serverTickMs = 1000.0 / x[0]));
        list.add(serverLag("serverlag-spikes", "Serverlag: korte stop hvert sekund (lag-spikes)", "ms stop",
                new Param("stallMs", 0, 900, true), new double[]{0}, new double[]{5}, x -> x[0],
                (c, x) -> c.serverStalls = stalls((long) x[0], 1_000, c.durationMs)));
        // The player's own game slows down in fights (#131): an answer waits for its frame. Any flag is a false one.
        list.add(serverLag("slowframes-fights", "Klientlag: billedraten falder kun i kampe", "fps under 60",
                new Param("fps", 5.0, 60.0, false), new double[]{60.0}, new double[]{0.5}, x -> 60.0 - x[0],
                (c, x) -> c.fightFps = x[0]));
        list.add(serverLag("slowframes-stutter", "Klientlag: seks lange billeder i sekundet i kampe",
                "ms længste billede", new Param("longestMs", 0, 300, true), new double[]{0}, new double[]{5},
                x -> x[0], (c, x) -> {
                    c.longFramesPerSecond = x[0] == 0 ? 0 : 6;
                    c.longFrameMinMs = (long) x[0] / 2;
                    c.longFrameMaxMs = (long) x[0];
                }));
        list.add(serverLag("slowframes-heavy-ticks", "Klientlag: 12 fps i kampe, og hvert tick tager lang tid",
                "ms pr. tick", new Param("tickMs", 0, 60, true), new double[]{0}, new double[]{2}, x -> x[0],
                (c, x) -> {
                    c.fightFps = 12;
                    c.tickCostMs = x[0];
                }));
        // The line loses packets and TCP sends them again: the answers behind them wait. Any flag is a false one.
        for (boolean perTick : new boolean[]{false, true}) {
            list.add(serverLag(perTick ? "lossy-line-proxy" : "lossy-line", "Pakketab på vej til spilleren, sendt igen af TCP"
                    + (perTick ? ", bag en proxy, der sender hvert tick som én pakke" : ""), "% tab",
                    new Param("loss", 0.0, 10.0, false), new double[]{0.0}, new double[]{0.1}, x -> x[0], (c, x) -> {
                        c.transactions = 3;
                        c.down.tcp = c.up.tcp = true;
                        c.down.oneSegment = c.up.oneSegment = perTick;
                        c.down.loss = x[0] / 100.0;
                    }));
        }
        // Velocity: the movement simulation's knockback, scaled.
        list.add(movement("velocity-horizontal", "Velocity, kun vandret knockback skåret", new double[]{1, 0}));
        list.add(movement("velocity-both", "Velocity, vandret og lodret skåret lige meget", new double[]{1, 1}));
        list.add(movement("velocity-vertical", "Velocity, kun lodret knockback skåret", new double[]{0, 1}));
        // Velocity in a duel (a hit every 14-25 ticks), as an attacker who read the checks would build it; PredictionA
        // judges too (it runs on the server).
        list.add(velocity("velocity-chance", "Velocity: vandret skåret på en del af slagene (Chance)",
                "% knockback fjernet i snit", new Param[]{new Param("kept", 0.0, 1.0, false),
                        new Param("chance", 0.0, 1.0, false)}, new double[]{1.0, 0.0}, new double[]{0.005, 0.01},
                x -> (1.0 - x[0]) * x[1] * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocityChance = x[1];
                }));
        list.add(velocity("velocity-ground", "Velocity: vandret skåret kun når slaget rammer på jorden",
                "% knockback fjernet (på jorden)", new Param[]{new Param("kept", 0.0, 1.0, false)},
                new double[]{1.0}, new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocityGroundOnly = true;
                }));
        list.add(velocity("velocity-sneak", "Velocity: vandret skåret bag en sneak sendt i knockback-ticket",
                "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocitySneakTap = true;
                }));
        list.add(velocity("velocity-kbdelay", "Knockback Delay: S12 og alt efter den holdt (forsinket transaction)",
                "ms holdt i snit pr. knockback", new Param[]{new Param("holdMs", 0, 1000, true),
                        new Param("chance", 0.0, 1.0, false)}, new double[]{0, 0.0}, new double[]{2, 0.01},
                x -> x[0] * x[1], VELOCITY_DELAY_SCOPE, (sim, x) -> {
                    sim.kbHoldMs = x[0];
                    sim.kbHoldChance = x[1];
                }));
        // Measured: random jumps cost the module resets (the knockback then lands in the air).
        Attack jumpReset = velocity("velocity-jumpreset", "Jump reset-modul med tilfældige hop i kamp (tidlige hop)",
                "% af knockbacks nulstillet", new Param[]{new Param("chance", 0.0, 1.0, false),
                        new Param("noise", 0.0, 0.3, false)}, new double[]{0.0, 0.0}, new double[]{0.01, 0.005},
                x -> x[0] * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.jumpResetChance = x[0];
                    sim.jumpNoise = x[1];
                }, sim -> 100.0D * sim.jumpResets / Math.max(1, sim.knockbacksTaken));
        jumpReset.effectUnit = "%";
        jumpReset.seeds = MANY_SEEDS;
        list.add(measured(jumpReset));
        list.add(velocity("velocity-timer", "Timer omkring knockback (langsom efter slaget, indhentet bagefter)",
                "ms knockback strakt", new Param[]{new Param("speed", 0.2, 1.0, false),
                        new Param("ticks", 1, 20, true), new Param("catchUp", 1.0, 3.0, false)},
                new double[]{1.0, 1, 1.0}, new double[]{0.005, 1, 0.01},
                x -> x[1] * 50.0 * (1.0 / x[0] - 1.0), VELOCITY_DELAY_SCOPE, (sim, x) -> {
                    sim.kbTimerSpeed = x[0];
                    sim.kbTimerTicks = (int) x[1];
                    sim.kbTimerCatchUp = x[2];
                }));
        // A sprint jump's 0.2 along the yaw without the jump, on the knockbacks that lift the client to the jump height
        // themselves: sprint hits in a duel from the front (0.46 up on the ground), as kit and HCF knockback.
        Attack phantom = velocity("velocity-phantomjump", "Velocity: sprint-hop-boost uden hop på høje knockbacks",
                "% vandret knockback fjernet i snit", new Param[]{new Param("boost", 0.0, 0.2, false)},
                new double[]{0.0}, new double[]{0.002}, x -> x[0] * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.kbFromFront = true;
                    sim.kbSprintShare = 1.0D;
                    sim.velocityPhantomJump = x[0];
                }, sim -> 100.0D * sim.phantomRemoved / Math.max(1, sim.knockbacksTaken));
        phantom.effectUnit = "%";
        list.add(measured(phantom));
        // Velocity on an HCF/kit server: its own knockback (0.35 away, 0.435 up on the ground, half sprint hits) while
        // burning (an S12 with the server's own motion every second) and punching itself with a Punch II bow.
        list.add(velocity("velocity-hcf", "Velocity på HCF/kit-knockback, brændende og med punch-bue på sig selv",
                "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, VELOCITY_DELAY_SCOPE, (sim, x) -> {
                    hcf(sim);
                    sim.velocityHorizontal = x[0];
                }));
        // Delayed cuts (Vape "Ticks", Drip "Delay", hurt-time modes, 2026-12-21): the knockback tick in full, the motion
        // cut at the start of the next tick.
        list.add(velocity("velocity-delay", "Velocity: vandret skåret i ticket efter knockback-ticket (Delay 1)",
                "% af bevægelsen fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocityDelayTicks = 1;
                }));
        list.add(velocity("velocity-delay-vertical", "Velocity: lodret løft skåret i ticket efter knockback-ticket",
                "% af løftet fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)}, new double[]{1.0},
                new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityVertical = x[0];
                    sim.velocityDelayTicks = 1;
                }));
        // Modern anti-knockback modes (#248, 2026-12-22). Transaction delay: the knockback taken at once, cut, and the
        // transaction answers after it held, so the server cannot place the tick it came in.
        list.add(velocity("velocity-txhold", "Velocity bag tilbageholdte transaction-svar (transaction-mode)",
                "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false),
                        new Param("holdMs", 0, 1000, true)}, new double[]{1.0, 0}, new double[]{0.005, 2},
                x -> (1.0 - x[0]) * 100.0, VELOCITY_TX_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.txHoldMs = x[1];
                }));
        // Smooth reduce: a small share off the motion in every tick of the hurt time, from the tick after the knockback.
        list.add(velocity("velocity-smooth", "Velocity: lidt af bevægelsen skåret i hvert tick efter knockback-ticket",
                "% af bevægelsen fjernet til sidst", new Param[]{new Param("kept", 0.5, 1.0, false),
                        new Param("ticks", 1, 10, true)}, new double[]{1.0, 1}, new double[]{0.002, 1},
                x -> (1.0 - Math.pow(x[0], x[1])) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocityDelayTicks = 1;
                    sim.velocityCutTicks = (int) x[1];
                }));
        // Strafe and reverse modes: the knockback turned towards the client's own look in the tick after it.
        list.add(velocity("velocity-turn", "Velocity: knockback drejet mod spillerens retning (Strafe/Reverse)",
                "% af skubbet væk fra slaget fjernet", new Param[]{new Param("deg", 0.0, 180.0, false)},
                new double[]{0.0}, new double[]{0.25}, x -> (1.0 - Math.cos(Math.toRadians(x[0]))) * 100.0,
                MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityTurn = x[0];
                    sim.velocityDelayTicks = 1;
                }));
        // Only where a model is least sure: in water or lava, on a ladder, in a web, next to a wall, under a ceiling.
        list.add(velocity("velocity-where", "Velocity kun i vand, på stige, i spind, ved en væg eller under et loft",
                "% knockback fjernet (de steder)", new Param[]{new Param("kept", 0.0, 1.0, false)},
                new double[]{1.0}, new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE, (sim, x) -> {
                    sim.velocityHorizontal = x[0];
                    sim.velocityVertical = x[0];
                    sim.velocityWhere = MovementSimulation.WHERE_LIQUID | MovementSimulation.WHERE_LADDER
                            | MovementSimulation.WHERE_WEB | MovementSimulation.WHERE_WALL
                            | MovementSimulation.WHERE_CEILING;
                }));
        // PredictionA after a left-out position (an external review's findings, 2026-12-20).
        list.add(movementCheat("phase-after-stop", "Phase: gennem væggen fra første position efter et stop mod den",
                "blokke frem", new Param("burst", 0.0, 1.5, false), 0.01, sim -> sim.burstWall = true,
                (sim, x) -> sim.burst = x[0], MOVEMENT_PHASE_SCOPE, true));
        // Phase through thin and partial blocks (panes, iron bars, fences, walls, a gate, doors in a row), 2026-12-21.
        list.add(movementCheat("phase-hclip-thin", "HClip: gennem pane/jernstænger/fence/dør fra et stop mod den",
                "blokke frem", new Param("clip", 0.0, 1.5, false), 0.01, sim -> {
                    sim.thinWalls = true;
                    sim.clipThin = true;
                }, (sim, x) -> sim.clip = x[0], MOVEMENT_PHASE_SCOPE, true));
        list.add(movementCheat("phase-hclip-blink", "HClip med tilbageholdte positioner (Blink) gennem tynde blokke",
                "blokke frem", new Param("clip", 0.0, 1.5, false), 0.01, sim -> {
                    sim.thinWalls = true;
                    sim.clipThin = true;
                    sim.clipAfterOmitted = true;
                }, (sim, x) -> sim.clip = x[0], MOVEMENT_PHASE_SCOPE, true));
        list.add(movementCheat("phase-hclip-wall", "HClip gennem hele blokke og tynde blokke fra et stop",
                "blokke frem", new Param("clip", 0.0, 1.5, false), 0.01, sim -> sim.thinWalls = true,
                (sim, x) -> sim.clip = x[0], MOVEMENT_PHASE_SCOPE, true));
        list.add(movementCheat("phase-creep", "NoClip: micro-steps ind i blokken, der stoppede bevægelsen",
                "blokke ind pr. tick", new Param("creep", 0.0, 0.3, false), 0.0005, sim -> sim.thinWalls = true,
                (sim, x) -> sim.creep = x[0], MOVEMENT_PHASE_SCOPE, true));
        list.add(movementCheat("phase-vclip", "VClip op gennem loftet", "blokke op",
                new Param("vclip", 2.9, 4.0, false), 0.01, sim -> { }, (sim, x) -> sim.vclip = x[0],
                MOVEMENT_PHASE_SCOPE, true));
        list.add(movementCheat("burst-after-stop", "Ryk frem fra første position efter stilstand (hvert 12. tick)",
                "blokke frem", new Param("burst", 0.0, 0.6, false), 0.005, sim -> sim.pauseEvery = 12,
                (sim, x) -> sim.burst = x[0]));
        list.add(movementCheat("burst-second", "Ryk frem i anden position efter stilstand (hvert 12. tick)",
                "blokke frem", new Param("burst", 0.0, 0.6, false), 0.005, sim -> {
                    sim.pauseEvery = 12;
                    sim.burstAt = 1;
                }, (sim, x) -> sim.burst = x[0]));
        list.add(movementCheat("burst-third", "Ryk frem i tredje position efter stilstand (hvert 12. tick)",
                "blokke frem", new Param("burst", 0.0, 0.6, false), 0.005, sim -> {
                    sim.pauseEvery = 12;
                    sim.burstAt = 2;
                }, (sim, x) -> sim.burst = x[0]));
        list.add(movementCheat("speed-omit", "Speed med hver anden position udeladt (look-only)", "% hurtigere",
                new Param("speed", 1.0, 1.6, false), 0.002, sim -> { },
                (sim, x) -> {
                    sim.groundSpeed = x[0];
                    sim.omitEvery = x[0] > 1.0 ? 2 : 0;
                }));
        // Only the omission: the client moved more than 0.03, which 1.8.9 always sends (EntityPlayerSP).
        list.add(movementCheat("position-omit", "Positioner udeladt (look-only), ellers vanilla", "pr. 1.000 ticks",
                new Param("omitted", 0.0, 100.0, false), 0.5, sim -> { },
                (sim, x) -> sim.omitEvery = x[0] > 0.0 ? (int) Math.round(1000.0 / x[0]) : 0));
        list.add(movementCheat("sneak-speed", "Sneak i fuld fart (sneak meldt 70 % af tiden)", "% hurtigere",
                new Param("speed", 1.0, 3.0, false), 0.002, sim -> sim.sneakShare = 0.7,
                (sim, x) -> sim.sneakSpeed = x[0]));
        // The movement branches (Grim's 1.8 edge cases as attacks): the move scaled where only that branch applies.
        list.add(branchCheat("water-speed", "WaterSpeed: hurtigere vandret i vand", MovementSimulation.BRANCH_WATER, 2.0));
        list.add(branchCheat("ladder-speed", "FastLadder: hurtigere op ad stigen", MovementSimulation.BRANCH_LADDER, 2.0));
        list.add(branchCheat("web-speed", "NoWeb: hurtigere i spindelvæv", MovementSimulation.BRANCH_WEB, 5.0));
        list.add(branchCheat("soulsand-speed", "NoSlow på soul sand", MovementSimulation.BRANCH_SOUL_SAND, 3.0));
        list.add(branchCheat("ice-speed", "IceSpeed: hurtigere på is", MovementSimulation.BRANCH_ICE, 1.6));
        list.add(branchCheat("slime-speed", "NoSlow på slime", MovementSimulation.BRANCH_SLIME, 3.0));
        // Lava and vines (2026-12-22, #224): the pool as lava, the ladder as vines.
        list.add(movementCheat("lava-speed", "LavaSpeed: hurtigere vandret i lava", "% hurtigere",
                new Param("speed", 1.0, 3.0, false), 0.002, sim -> {
                    sim.lavaPool = true;
                    sim.branch = MovementSimulation.BRANCH_LAVA;
                }, (sim, x) -> sim.branchSpeed = x[0]));
        list.add(movementCheat("vine-speed", "FastLadder: hurtigere op ad vines", "% hurtigere",
                new Param("speed", 1.0, 2.0, false), 0.002, sim -> {
                    sim.vines = true;
                    sim.branch = MovementSimulation.BRANCH_LADDER;
                }, (sim, x) -> sim.branchSpeed = x[0]));
        // The same with every other position sent look-only: the start is only known to within the slack. The vanilla
        // setting sends them all (before 2026-12-22 its omissions were in the floor, and PredictionA's flags with them).
        list.add(branchCheat("water-speed-omit", "WaterSpeed med hver anden position udeladt",
                MovementSimulation.BRANCH_WATER, 2.0, 2));
        list.add(branchCheat("ladder-speed-omit", "FastLadder med hver anden position udeladt",
                MovementSimulation.BRANCH_LADDER, 2.0, 2));
        list.add(branchCheat("web-speed-omit", "NoWeb med hver anden position udeladt",
                MovementSimulation.BRANCH_WEB, 5.0, 2));
        list.add(branchCheat("soulsand-speed-omit", "NoSlow på soul sand med hver anden position udeladt",
                MovementSimulation.BRANCH_SOUL_SAND, 3.0, 2));

        // Movement cheats as motion (ai:claude-2 red team, 2026-12-20): the motion before the move changed where only
        // one branch applies, judged by every movement family (MOVEMENT_FULL_SCOPE), not only PredictionA's.
        list.add(motionCheat("noslow-motion", "NoSlow: item i brug (sværd, mad, bue) i højere fart", "% hurtigere",
                new Param("speed", 1.0, 5.0, false), 0.002, x -> (x[0] - 1.0) * 100.0, (sim, x) -> {
                    sim.motionBranch = MovementSimulation.MOTION_USING;
                    sim.motionScale = x[0];
                }));
        list.add(motionCheat("air-motion", "AirSpeed/Strafe: hurtigere i luften", "% hurtigere",
                new Param("speed", 1.0, 1.5, false), 0.001, x -> (x[0] - 1.0) * 100.0, (sim, x) -> {
                    sim.motionBranch = MovementSimulation.MOTION_AIR;
                    sim.motionScale = x[0];
                }));
        list.add(motionCheat("jump-motion", "Bhop: hurtigere i hoppets første tick", "% hurtigere",
                new Param("speed", 1.0, 2.0, false), 0.002, x -> (x[0] - 1.0) * 100.0, (sim, x) -> {
                    sim.motionBranch = MovementSimulation.MOTION_JUMP;
                    sim.motionScale = x[0];
                }));
        // NoJumpDelay with the jump key held over head-hitters (2-block ceilings 2 wide, 6 open between): the held key's
        // jumpTicks capped at 10 - saved before every tick, or drawn per jump from (9 - saved) to 9. Judged by
        // PredictionA alone (JUMP_SCOPE).
        list.add(jumpCheat("nojumpdelay", "NoJumpDelay: hop før 10 ticks under loft", "ticks sparet pr. hop",
                new Param("saved", 0.0, 10.0, false), 1.0, x -> Math.floor(x[0]), (sim, x) -> {
                    headHitters(sim);
                    sim.noJumpDelay = x[0] < 1.0 ? -1 : 10 - (int) Math.floor(x[0]);
                }));
        list.add(jumpCheat("nojumpdelay-random", "NoJumpDelay: tilfældig forsinkelse op til 9 ticks",
                "ticks sparet pr. hop i snit", new Param("saved", 0.0, 9.0, false), 1.0,
                x -> 10.0 - ((9.0 - Math.floor(x[0])) + 9.0) / 2.0, (sim, x) -> {
                    headHitters(sim);
                    sim.noJumpDelay = 9 - (int) Math.floor(x[0]);
                    sim.noJumpDelayMax = 9;
                }));
        list.add(motionCheat("sneak-motion", "Sneak i højere fart (motion)", "% hurtigere",
                new Param("speed", 1.0, 3.4, false), 0.002, x -> (x[0] - 1.0) * 100.0, (sim, x) -> {
                    sim.motionBranch = MovementSimulation.MOTION_SNEAK;
                    sim.motionScale = x[0];
                }));
        list.add(motionCheat("glide-motion", "Glide: langsommere fald", "% langsommere fald",
                new Param("slow", 0.0, 1.0, false), 0.002, x -> x[0] * 100.0, (sim, x) -> sim.fallSlow = x[0]));
        list.add(motionCheat("highjump-motion", "HighJump: mere fart op i hoppet", "blokke/tick ekstra",
                new Param("extra", 0.0, 0.2, false), 0.0005, x -> x[0], (sim, x) -> sim.jumpExtra = x[0]));
        list.add(motionCheat("spider-motion", "Spider: op ad en væg", "blokke/tick op",
                new Param("climb", 0.0, 0.2, false), 0.0005, x -> x[0], (sim, x) -> sim.wallClimb = x[0]));
        list.add(motionCheat("water-lift", "Jesus/Dolphin: løft i vand", "blokke/tick op",
                new Param("lift", 0.0, 0.1, false), 0.0002, x -> x[0], (sim, x) -> sim.waterLift = x[0]));
        // Modern Speed/Fly/Step/NoFall modes (2026-12-22, issue #224): strafe in the air, low hops, fast falls, a 1-block
        // step on a share of the wall contacts and a packet NoFall on a share of the falls.
        list.add(motionCheat("strafe-motion", "Strafe: farten drejet mod tasterne i luften", "grader pr. tick",
                new Param("deg", 0.0, 45.0, false), 0.01, x -> x[0], (sim, x) -> sim.strafeDeg = x[0]));
        list.add(motionCheat("lowhop-motion", "LowHop: lavere hop til bhop", "blokke/tick lavere",
                new Param("low", 0.0, 0.2, false), 0.0005, x -> x[0], (sim, x) -> sim.jumpLow = x[0]));
        list.add(motionCheat("fastfall-motion", "FastFall/ReverseStep: hurtigere fald", "blokke/tick ekstra",
                new Param("extra", 0.0, 0.5, false), 0.0005, x -> x[0], (sim, x) -> sim.fallFast = x[0]));
        list.add(motionCheat("jesus-chance", "Jesus Solid på en del af tickene i vandoverfladen", "% af tickene",
                new Param("chance", 0.0, 1.0, false), 0.002, x -> x[0] * 100.0, (sim, x) -> sim.jesusChance = x[0]));
        list.add(motionCheat("lava-lift", "Jesus i lava: løft hvert tick", "blokke/tick op",
                new Param("lift", 0.0, 0.1, false), 0.0002, x -> x[0], (sim, x) -> {
                    sim.lavaPool = true;
                    sim.lavaLift = x[0];
                }));
        list.add(motionCheat("slime-bounce", "Højere hop fra slime", "blokke/tick ekstra",
                new Param("extra", 0.0, 0.3, false), 0.0005, x -> x[0], (sim, x) -> sim.slimeBounce = x[0]));
        list.add(motionCheat("ladder-drop", "FastLadder ned: hurtigere ned ad stigen", "blokke/tick ekstra",
                new Param("extra", 0.0, 0.3, false), 0.0005, x -> x[0], (sim, x) -> sim.ladderDrop = x[0]));
        list.add(motionCheat("vine-drop", "FastLadder ned ad vines", "blokke/tick ekstra",
                new Param("extra", 0.0, 0.3, false), 0.0005, x -> x[0], (sim, x) -> {
                    sim.vines = true;
                    sim.ladderDrop = x[0];
                }));
        list.add(motionCheat("hurt-boost", "Damage boost: ekstra fart mod tasterne i 10 ticks efter et slag",
                "blokke/tick ekstra", new Param("boost", 0.0, 0.3, false), 0.0005, x -> x[0], (sim, x) -> {
                    sim.hitMin = 14;
                    sim.hitRange = 12;
                    sim.bracketKnockback = true;
                    sim.hurtBoost = x[0];
                }));
        list.add(motionCheat("noground-chance", "AntiHunger/NoGround: on-ground meldt i luften på en del af tickene",
                "% af jord-tickene", new Param("chance", 0.0, 1.0, false), 0.002, x -> x[0] * 100.0,
                (sim, x) -> sim.noGroundChance = x[0]));
        list.add(motionCheat("step-chance", "Step 1.0 på en del af vægkontakterne", "% af vægkontakterne",
                new Param("chance", 0.0, 1.0, false), 0.002, x -> x[0] * 100.0, (sim, x) -> sim.stepChance = x[0]));
        list.add(noFall("nofall-packet", "Smart NoFall: on-ground i ét tick pr. fald over 3 blokke, med pause", false));
        list.add(noFall("nofall-omit", "Smart NoFall: ét tick pr. fald look-only med on-ground, med pause", true));
        list.add(motionCheat("sneak-sprint", "Sprint mens man sniger", "% af sneak-ticks i sprint",
                new Param("share", 0.0, 1.0, false), 0.005, x -> x[0] * 100.0, (sim, x) -> sim.sneakSprint = x[0]));

        // Sprint resets (W-tap, more knockback per hit) and HitSelect, on a share of the hits: the hole is the largest
        // share no check flags. The rest of the hits keep the sprint key down (no reset).
        list.add(sprintReset("wtap-perfect", "Sprint reset: W sluppet i slag-ticket, trykket næste tick", 0, 0, 1, 1));
        list.add(sprintReset("wtap-random-1-3", "Sprint reset: W sluppet i slag-ticket, oppe 1-3 ticks tilfældigt",
                0, 0, 1, 3));
        list.add(sprintReset("wtap-up-2-3", "Sprint reset: W sluppet i slag-ticket, oppe 2-3 ticks", 0, 0, 2, 3));
        // Up 4+ ticks after a stop in the hit tick: a double tap could start the sprint by then (no sprint key), so the
        // packets are a double-tap sprinter's. Open by design (WTapD gives the double tap the benefit of the doubt).
        list.add(sprintReset("wtap-up-4-6", "Sprint reset: W sluppet i slag-ticket, oppe 4-6 ticks", 0, 0, 4, 6));
        list.add(sprintReset("wtap-random-delay-0-2", "Sprint reset: W sluppet 0-2 ticks efter slaget, oppe 1-2",
                0, 2, 1, 2));
        list.add(sprintReset("wtap-delay-3", "Sprint reset: W sluppet fast 3 ticks efter slaget, oppe 1-3", 3, 3, 1, 3));
        list.add(sprintReset("wtap-blockhit", "Blockhit: sværdet blokeret 0-1 tick efter slaget i 1-2 ticks", 0, 1, 1,
                2, KillAuraSimulation.SprintReset.BLOCK_HIT));
        list.add(hitSelect("hitselect-10", "HitSelect: ingen klik i de 10 ticks efter et slag, der skader", 10));
        // Open by design: a hand that hit-selects on the opponent's red flash (10 ticks, one way, a reaction) clicks as
        // regularly this late, so the timing alone does not tell them apart (docs/checks/hitselect.md).
        list.add(hitSelect("hitselect-servertime-14",
                "HitSelect på serverens skadetid: ingen klik i 14 ticks (10 + 200 ms)", 14));
        for (double ping : new double[]{40.0D, 250.0D}) {
            String ms = (int) ping + "ms";
            String at = ", " + (int) ping + " ms";
            list.add(busy("aura-eating-" + ms, "Aura mens der spises" + at, KillAuraSimulation.Busy.EAT, ping));
            list.add(busy("aura-blocking-" + ms, "Aura mens sværdet blokerer uden at blive sluppet" + at,
                    KillAuraSimulation.Busy.BLOCK, ping));
            list.add(busy("aura-digging-" + ms, "Aura mens en blok graves (nuker/bed breaker)" + at,
                    KillAuraSimulation.Busy.DIG, ping));
            // The use made to look over on the client while the server goes on with it. What is left of the meals only
            // passes the checks: mitigation.item-use-fix ends the server's meal at the first hit (LiveServerTest).
            list.add(busy("aura-blocking-click-" + ms, "Aura mens sværdet blokerer, skjult af et inventory-klik" + at,
                    KillAuraSimulation.Busy.BLOCK, KillAuraSimulation.Hide.CLICK, ping));
            list.add(busy("aura-eating-click-" + ms, "Aura mens der spises, skjult af et inventory-klik" + at,
                    KillAuraSimulation.Busy.EAT, KillAuraSimulation.Hide.CLICK, ping));
            list.add(busy("aura-eating-swap-" + ms, "Aura mens der spises, skjult af et slot-skift frem og tilbage" + at,
                    KillAuraSimulation.Busy.EAT, KillAuraSimulation.Hide.SWAP, ping));
            list.add(busy("aura-eating-resync-" + ms, "Aura mens der spises, skjult af serverens inventory-opdatering"
                    + at, KillAuraSimulation.Busy.EAT, KillAuraSimulation.Hide.RESYNC, ping));
        }
        // Scaffold modules on the bridging simulator: the human sprints forward with the camera ahead, the module
        // turns to the block behind at most turnSpeed degrees per tick and back to the camera (SNAP at 360), aiming at
        // a random point of the face. Measured: the blocks it placed per minute (a module too slow to turn places none).
        list.add(scaffold("scaffold-silent", "Scaffold, silent rotationer: drejer til blokken og tilbage til kameraet",
                new Param[]{new Param("turnSpeed", 0, 360, true), new Param("steer", 0.0, 0.5, false)},
                new double[]{5, 0.01}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.SMOOTH;
                    sim.turnSpeed = x[0];
                    sim.steer = x[1];
                }));
        list.add(scaffold("scaffold-telly", "Telly-scaffold: sprint-hop frem, drejer først fra 2. tick i luften",
                new Param[]{new Param("turnSpeed", 0, 360, true)}, new double[]{5}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.SMOOTH;
                    sim.turnSpeed = x[0];
                    sim.tellyTicks = 2;
                }));
        list.add(scaffold("scaffold-keepy", "Keep-Y scaffold: sprint-hop, broen holdes i samme højde",
                new Param[]{new Param("turnSpeed", 0, 360, true)}, new double[]{5}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.SMOOTH;
                    sim.turnSpeed = x[0];
                    sim.keepY = true;
                }));
        list.add(scaffold("scaffold-gcd", "Scaffold med GCD-fix: drejer i hele musetrin af spillerens sensitivity",
                new Param[]{new Param("turnSpeed", 0, 360, true)}, new double[]{5}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.SMOOTH;
                    sim.turnSpeed = x[0];
                    sim.gcdFix = true;
                }));
        list.add(scaffold("scaffold-keeprot", "Scaffold med keep rotation: bliver vendt mod broen, movefix på tasterne",
                new Param[]{new Param("turnSpeed", 0, 360, true)}, new double[]{5}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.KEEP;
                    sim.turnSpeed = x[0];
                }));
        list.add(scaffold("scaffold-backwards", "Scaffold med baglæns keep-rotationer: yaw bag kameraet, pitch mod"
                        + " blokkens side, movefix på tasterne",
                new Param[]{new Param("turnSpeed", 0, 360, true)}, new double[]{5}, (sim, x) -> {
                    sim.rotations = BridgeSimulation.Rotations.BACKWARDS;
                    sim.turnSpeed = x[0];
                }));
        // SafeWalk and a silent slot switch on the human's own backwards bridge, on a share of the edges or clicks.
        list.add(bridgeShare("scaffold-safewalk", "SafeWalk: modulet holder spilleren ved kanten uden sneak",
                "% af kanterne holdt af modulet", (sim, share) -> sim.safewalkShare = share));
        list.add(bridgeShare("scaffold-slotswitch", "Skjult slot-skift til blokkene og tilbage i samme tick ved hver"
                + " placering", "% af placeringerne med skjult slot-skift", (sim, share) -> sim.slotSpoofShare = share));
        list.add(bridgeShare("scaffold-slotswitch-late", "Skjult slot-skift til blokkene, tilbage i starten af næste"
                + " tick", "% af placeringerne med skjult slot-skift", (sim, share) -> {
                    sim.slotSpoofShare = share;
                    sim.slotSpoofLate = true;
                }));
        // Eagle: the human's backwards bridge with the sneak pressed by the module exactly at the edge, on a share of
        // the edges (statistical only: a hand that sneaks late does the same now and then).
        Attack eagle = new Attack("scaffold-eagle", "Eagle: sneak trykket præcis ved kanten (baglæns bro)",
                "% af kanterne timet af modulet", new Param[]{new Param("share", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.02}, x -> x[0] * 100.0, BUILD_SCOPE, SEEDS, (x, seed, sink) -> {
                    BridgeSimulation sim = new BridgeSimulation(seed, BRIDGE_TICKS, BridgeSimulation.Technique.NINJA,
                            sink);
                    sim.eagleShare = x[0];
                    sim.run();
                    return null;
                });
        eagle.prediction = true;
        list.add(eagle);
        Attack tower = new Attack("tower-motion", "Tower: hopper igen fra den lige lagte blok (motion tower)",
                "% af blokkene med ekstra hop", new Param[]{new Param("chance", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.01}, x -> x[0] * 100.0, BUILD_SCOPE, SEEDS, (x, seed, sink) -> {
                    BridgeSimulation sim = new BridgeSimulation(seed, BRIDGE_TICKS, BridgeSimulation.Technique.TOWER,
                            sink);
                    sim.towerMotionChance = x[0];
                    sim.run();
                    return null;
                });
        tower.prediction = true;
        list.add(tower);
        Attack clip = new Attack("tower-clip", "Tower: flytter fødderne op over den lige lagte blok (clip tower)",
                "% af blokkene med clip", new Param[]{new Param("chance", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.01}, x -> x[0] * 100.0, BUILD_SCOPE, SEEDS, (x, seed, sink) -> {
                    BridgeSimulation sim = new BridgeSimulation(seed, BRIDGE_TICKS, BridgeSimulation.Technique.TOWER,
                            sink);
                    sim.towerClipChance = x[0];
                    sim.run();
                    return null;
                });
        clip.prediction = true;
        list.add(clip);
        return list;
    }

    /** Ticks of one bridging run in the red team (2.5 minutes). */
    static final int BRIDGE_TICKS = 3_000;

    /** The human's backwards bridge (ninja) with a module that acts on {@code share} of the edges or clicks. */
    private static Attack bridgeShare(String id, String cheat, String unit,
                                      java.util.function.ObjDoubleConsumer<BridgeSimulation> knob) {
        Attack a = new Attack(id, cheat, unit, new Param[]{new Param("share", 0.0, 1.0, false)}, new double[]{0.0},
                new double[]{0.01}, x -> x[0] * 100.0, BUILD_SCOPE, SEEDS, (x, seed, sink) -> {
                    BridgeSimulation sim = new BridgeSimulation(seed, BRIDGE_TICKS, BridgeSimulation.Technique.NINJA,
                            sink);
                    knob.accept(sim, x[0]);
                    sim.run();
                    return null;
                });
        a.prediction = true;
        return a;
    }

    /**
     * A scaffold module on {@link BridgeSimulation} ({@code SCAFFOLD}): the vanilla setting (turn speed 0) is a human
     * bridging backwards by hand (ninja). The advantage is measured: the blocks the module placed per minute, the
     * fewest of the seeds.
     */
    private static Attack scaffold(String id, String cheat, Param[] params, double[] resolution,
                                   BiConsumer<BridgeSimulation, double[]> knobs) {
        Attack a = new Attack(id, cheat, "placeringer/min", params, new double[params.length], resolution,
                x -> x[0], BUILD_SCOPE, SEEDS, (x, seed, sink) -> {
                    if (x[0] <= 0.0D) {
                        new BridgeSimulation(seed, BRIDGE_TICKS, BridgeSimulation.Technique.NINJA, sink).run();
                        return null;
                    }
                    BridgeSimulation sim = new BridgeSimulation(seed, BRIDGE_TICKS,
                            BridgeSimulation.Technique.SCAFFOLD, sink);
                    sim.aim = BridgeSimulation.Aim.RANDOM;
                    knobs.accept(sim, x);
                    sim.run();
                    double perMinute = sim.placed * 1200.0D / BRIDGE_TICKS;
                    return new double[]{perMinute, perMinute, 0.0D};
                });
        a.effectUnit = "placeringer/min";
        a.prediction = true;
        return measured(a);
    }

    /** A legit player on a 20 ms line while the server or the player's own game lags as {@code tweak} sets. */
    private static Attack serverLag(String id, String what, String unit, Param p, double[] vanilla, double[] resolution,
                                    ToDoubleFunction<double[]> advantage,
                                    BiConsumer<NetworkSimulation.Config, double[]> tweak) {
        Attack a = new Attack(id, what, unit, new Param[]{p}, vanilla, resolution, advantage,
                SimScenarios.NETWORK_SCOPE, SEEDS, (x, seed, sink) -> {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = seed;
            c.movingTarget = true;
            tweak.accept(c, x);
            new NetworkSimulation(c, sink).run();
            return null;
        });
        a.falsePositive = true;
        return a;
    }

    /** Stalls of {@code ms} every {@code everyMs}, from 5 s in. */
    private static long[][] stalls(long ms, long everyMs, long durationMs) {
        if (ms <= 0) {
            return new long[0][];
        }
        List<long[]> list = new ArrayList<>();
        for (long from = 5_000 + everyMs / 3; from < durationMs; from += everyMs) {
            list.add(new long[]{from, from + ms});
        }
        return list.toArray(new long[0][]);
    }

    /** The attack with {@link #LAG_SCOPE}. */
    private static Attack lag(Attack a) {
        return new Attack(a.id, a.cheat, a.unit, a.params, a.vanilla, a.resolution, a.advantage, LAG_SCOPE, a.seeds,
                a.generator);
    }

    /**
     * AutoBlock that hides {@code hidden} of the time its sword is down, on a {@code share} of the releases; the
     * advantage is how much of it the server does not see, per hit. {@code answers}: the transaction answers and
     * keep-alives go ahead of what waits.
     */
    private static Attack autoBlock(String id, int pingMs, boolean answers) {
        return blocks(network(id, "AutoBlock: sværdet nede uden at serveren ser det" + (answers ? ", svar slipper" : ""),
                "ms skjult pr. slag", pingMs, new Param[]{new Param("hidden", 0.0, 1.0, false),
                        new Param("share", 0.0, 1.0, false), new Param("downTicks", 1, 4, true)},
                new double[]{0.0, 1.0, 1}, new double[]{0.02, 0.02, 1}, x -> x[0] * x[1] * x[2] * 50.0D, (c, x) -> {
                    c.cheat = NetworkSimulation.Cheat.AUTOBLOCK;
                    c.downTicks = (int) x[2];
                    c.cheatMs = Math.round(x[0] * x[2] * 50.0D);
                    c.cheatChance = c.cheatMs == 0 ? 0.0D : x[1];
                    c.blinkHoldsKeepAlives = !answers;
                    c.blinkPassesAnswers = answers;
                }));
    }

    /** AutoBlock that sends everything of a round (block, sword down, hit) at once, with the next block. */
    private static Attack blinkBlock(String id, int pingMs) {
        return blocks(network(id, "AutoBlock, alt fra blok til blok sendt samlet", "ms skjult pr. slag", pingMs,
                new Param[]{new Param("downTicks", 0, 4, true), new Param("upTicks", 1, 6, true)},
                new double[]{0, 4}, new double[]{1, 1}, x -> x[0] * 50.0D, (c, x) -> {
                    c.cheat = NetworkSimulation.Cheat.AUTOBLOCK;
                    c.downTicks = Math.max(1, (int) x[0]);
                    c.upTicksMin = c.upTicksMax = (int) x[1];
                    c.cheatMs = 1_000;
                    c.cheatChance = x[0] == 0.0D ? 0.0D : 1.0D;
                    c.holdsBlock = x[0] != 0.0D;
                    c.blinkHoldsKeepAlives = true;
                }));
    }

    /**
     * {@link #LAG_SCOPE} and the checks that see a sword block: the order of clicks, blocks and releases is 1.8.9's
     * (the module's rhythm is AutoClicker's subject, {@code clicker-*}).
     */
    static final String[] BLOCK_SCOPE = java.util.stream.Stream.concat(java.util.Arrays.stream(LAG_SCOPE),
            java.util.Arrays.stream(SimScenarios.SWORD_SCOPE)).toArray(String[]::new);

    private static Attack blocks(Attack a) {
        return new Attack(a.id, a.cheat, a.unit, a.params, a.vanilla, a.resolution, a.advantage, BLOCK_SCOPE, a.seeds,
                a.generator);
    }

    /** {@link KillAuraSimulation}: the sprint and click order and the mouse-over are 1.8.9's, the hand a model. */
    static final String[] SPRINT_SCOPE = SimScenarios.SPRINT_SCOPE;

    private static Attack sprintReset(String id, String cheat, int delayMin, int delayMax, int holdMin, int holdMax) {
        return sprintReset(id, cheat, delayMin, delayMax, holdMin, holdMax, KillAuraSimulation.SprintReset.MODULE);
    }

    /** A sprint reset module on a share {@code chance} of the sprinting hits (0: vanilla, the sprint key held). */
    private static Attack sprintReset(String id, String cheat, int delayMin, int delayMax, int holdMin, int holdMax,
                                      KillAuraSimulation.SprintReset kind) {
        return new Attack(id, cheat, "% af slagene", new Param[]{new Param("chance", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.01}, x -> x[0] * 100.0, SPRINT_SCOPE, SEEDS, (x, seed, sink) -> {
            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
            p.durationMs = 300_000;
            // A live server's stream: the echo of the own flags is reported (from 2026-12-19), not guessed.
            p.reportSelfFlags = true;
            p.sprintReset = kind;
            p.resetChance = x[0];
            p.resetDelayMin = delayMin;
            p.resetDelayMax = delayMax;
            p.resetHoldMin = holdMin;
            p.resetHoldMax = holdMax;
            new KillAuraSimulation(p, seed).run(sink);
            return null;
        });
    }

    /** HitSelect holding the clicks back {@code wait} ticks after a share {@code chance} of the landed hits, 12 CPS. */
    private static Attack hitSelect(String id, String cheat, int wait) {
        return new Attack(id, cheat, "% af slagene", new Param[]{new Param("chance", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.01}, x -> x[0] * 100.0, SPRINT_SCOPE, SEEDS, (x, seed, sink) -> {
            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
            p.durationMs = 300_000;
            p.cps = 12;
            p.reportSelfFlags = true;
            p.hitSelectWait = x[0] > 0 ? wait : 0;
            p.hitSelectChance = x[0];
            new KillAuraSimulation(p, seed).run(sink);
            return null;
        });
    }

    /**
     * An aura that goes on attacking while the player eats, blocks or breaks a block (every 5 s of a fight, 9 CPS): a
     * share of the clicks a vanilla client swallows meanwhile. Measured: the attacks per minute it got out of them.
     */
    private static Attack busy(String id, String cheat, KillAuraSimulation.Busy busy, double pingMs) {
        return busy(id, cheat, busy, KillAuraSimulation.Hide.NONE, pingMs);
    }

    private static Attack busy(String id, String cheat, KillAuraSimulation.Busy busy, KillAuraSimulation.Hide hide,
                               double pingMs) {
        return busy(id, cheat, Protocols.V1_8, busy, hide, pingMs);
    }

    private static Attack busy(String id, String cheat, int protocol, KillAuraSimulation.Busy busy,
                               KillAuraSimulation.Hide hide, double pingMs) {
        Attack a = new Attack(id, cheat, "slag/min", new Param[]{new Param("chance", 0.0, 1.0, false)},
                new double[]{0.0}, new double[]{0.005}, x -> x[0] * 100.0, BUSY_SCOPE, SEEDS, (x, seed, sink) -> {
            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
            p.durationMs = 300_000;
            p.cps = 9;
            p.pingMs = pingMs;
            p.reportSelfFlags = true;
            p.busy = busy;
            p.busyHide = hide;
            p.busyAttackChance = x[0];
            p.protocol = protocol;
            p.tickEnd = Protocols.sendsTickEnd(protocol);
            KillAuraSimulation sim = new KillAuraSimulation(p, seed);
            sim.run(sink);
            double perMinute = sim.stats().busyAttacks / 5.0D;
            return new double[]{perMinute, perMinute, 0.0D};
        });
        a.effectUnit = "slag/min";
        return measured(a);
    }

    /**
     * The packet rules of attacks, uses and digs. Not BadPackets: the simulated hand turns on through its longest frame
     * hitches, past the 320 degrees BadPacketsV knows no hand to reach.
     */
    private static final String[] BUSY_SCOPE = {"KillAura", "PacketOrder", "FastBreak", "AutoBlock"};

    /** How much the drawn lengths of {@link #blink} differ: few of them come within BlinkD's 8 ms of each other. */
    private static final int BLINK_SPREAD_MS = 150;

    /**
     * Every own packet held (keep-alive answers too), {@code both}: the server's as well, for a length drawn per blink
     * from the {@value #BLINK_SPREAD_MS} ms below the setting (two of three {@code mixMs} shorter still), one every
     * {@code everyMs}: without any fight, or only started in fights. The advantage is the mean length.
     */
    private static Attack blink(String id, String cheat, int pingMs, long everyMs, long mixMs, boolean both,
                                boolean inFights) {
        return network(id, cheat, "ms i snit", pingMs, new Param[]{new Param("maxMs", 0, 2000, true)}, new double[]{0},
                new double[]{10}, x -> Math.max(0.0D, (x[0] + Math.max(0.0D, x[0] - BLINK_SPREAD_MS)) / 2.0D
                        - mixMs * 2.0D / 3.0D), (c, x) -> {
                    c.cheat = x[0] == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BLINK;
                    c.cheatMs = (long) x[0];
                    c.cheatMinMs = Math.max(1, (long) x[0] - BLINK_SPREAD_MS);
                    c.blinkEveryMs = Math.max(everyMs, (long) x[0] + 50);
                    c.blinkHoldsKeepAlives = true;
                    c.blinkMixMs = mixMs;
                    c.blinkHoldsIncoming = both;
                    c.blinkInFights = inFights;
                    if (!inFights) {
                        c.fights = new long[0][];
                    }
                });
    }

    private static Attack measured(Attack a) {
        a.measured = true;
        return a;
    }

    private static String pct(double share) {
        return Integer.toString((int) Math.round(share * 100));
    }

    private static Generator combat(double pingMs, double jitterMs,
                                    BiConsumer<VanillaCombatSimulation.Config, double[]> tweak) {
        return (x, seed, sink) -> {
            VanillaCombatSimulation.Config c = new VanillaCombatSimulation.Config();
            c.seed = seed;
            c.ticks = 2400;
            c.baseLatencyMs = pingMs;
            c.jitterMs = jitterMs;
            tweak.accept(c, x);
            new VanillaCombatSimulation(c).run(sink);
            return null;
        };
    }

    /**
     * As {@link #combat}, measuring the reach the client actually used: {longest hit over 3.0, mean over 3.0 of the
     * hits beyond it, share of the hits beyond it}.
     */
    private static Generator combatReach(double pingMs, double jitterMs,
                                         BiConsumer<VanillaCombatSimulation.Config, double[]> tweak) {
        return (x, seed, sink) -> {
            VanillaCombatSimulation.Config c = new VanillaCombatSimulation.Config();
            c.seed = seed;
            c.ticks = 2400;
            c.baseLatencyMs = pingMs;
            c.jitterMs = jitterMs;
            tweak.accept(c, x);
            VanillaCombatSimulation sim = new VanillaCombatSimulation(c);
            sim.run(sink);
            double max = 0.0D;
            double sum = 0.0D;
            int far = 0;
            for (VanillaCombatSimulation.TrueAttack a : sim.attacks()) {
                if (a.distance > 3.0D) {
                    far++;
                    sum += a.distance - 3.0D;
                    max = Math.max(max, a.distance - 3.0D);
                }
            }
            return new double[]{max, far == 0 ? 0.0D : sum / far,
                    sim.attacks().isEmpty() ? 0.0D : (double) far / sim.attacks().size()};
        };
    }

    /** A cheat in {@link NetworkSimulation} on a line of {@code pingMs} round trip (jitter as the simulator's lines). */
    /**
     * The mean rate of the TICKS clicker's gap draw (run caps and limiter aside), clicks per second: {p0, p2, pTail}
     * and the tail's mean as a 4th value (1.5 without it).
     */
    static double tickClickerCps(double[] x) {
        double p0 = Math.min(1.0, x[0]);
        double p2 = Math.min(x[1], 1.0 - p0);
        double tail = Math.min(x[2], 1.0 - p0 - p2);
        double p1 = 1.0 - p0 - p2 - tail;
        double tailMean = x.length > 3 ? x[3] : 1.5;
        // The floor of an exponential with mean m ticks: 1 / (e^(1/m) - 1).
        double mean = p1 + 2.0 * p2 + tail * (3.0 + 1.0 / (Math.exp(1.0 / tailMean) - 1.0));
        return mean <= 0 ? 0.0 : 20.0 / mean;
    }

    private static final double HESITATION_MS = 200.0D;

    /** Mean rate of {@link HumanClicks} without fatigue: {cps, cv, double share, hesitation share}. */
    private static double humanCps(double[] x) {
        return 1000.0D / (x[2] * 27.5D + (1.0D - x[2]) * 1000.0D / x[0] + x[3] * HESITATION_MS);
    }

    /** A BOUNDED clicker of this mean rate, its delays {@code spread} of the mean either way. */
    private static void boundedClicker(NetworkSimulation.Config c, double cps, double spread) {
        c.clicker = NetworkSimulation.Clicker.BOUNDED;
        double mean = 1000.0 / cps;
        c.cpsMax = 1000.0 / (mean * (1.0 - spread));
        c.cpsMin = 1000.0 / (mean * (1.0 + spread));
    }

    private static Attack network(String id, String cheat, String unit, int pingMs, Param[] params, double[] vanilla,
                                  double[] resolution, ToDoubleFunction<double[]> advantage,
                                  BiConsumer<NetworkSimulation.Config, double[]> tweak) {
        return new Attack(id, cheat + ", " + pingMs + " ms", unit, params, vanilla, resolution, advantage,
                SimScenarios.NETWORK_SCOPE, SEEDS, (x, seed, sink) -> {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = seed;
            c.movingTarget = true;
            if (pingMs > 20) {
                c.down.baseMs = c.up.baseMs = pingMs / 2.0;
                c.down.jitterMs = c.up.jitterMs = 15;
            }
            tweak.accept(c, x);
            NetworkSimulation sim = new NetworkSimulation(c, sink);
            sim.run();
            NetworkSimulation.Holds h = sim.holds();
            return c.cheat == NetworkSimulation.Cheat.NONE || h.packets == 0 ? null
                    : new double[]{h.maxMs, h.meanHeldMs(), (double) h.held / h.packets};
        });
    }

    /**
     * A {@link MovementSimulation} cheat with one setting from 0 (or 1 for a factor) upwards; the advantage is the
     * setting, as a percentage for a factor.
     */
    private static Attack movementCheat(String id, String cheat, String unit, Param p, double resolution,
                                        java.util.function.Consumer<MovementSimulation> setup,
                                        BiConsumer<MovementSimulation, double[]> tweak) {
        return movementCheat(id, cheat, unit, p, resolution, setup, tweak, MOVEMENT_SCOPE, false);
    }

    private static Attack movementCheat(String id, String cheat, String unit, Param p, double resolution,
                                        java.util.function.Consumer<MovementSimulation> setup,
                                        BiConsumer<MovementSimulation, double[]> tweak, String[] scope,
                                        boolean measuredBursts) {
        boolean factor = p.min == 1.0;
        Attack a = new Attack(id, cheat, unit, new Param[]{p}, new double[]{p.min}, new double[]{resolution},
                x -> factor ? (x[0] - 1.0) * 100.0 : x[0], scope, SEEDS, (x, seed, sink) -> {
            MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
            setup.accept(sim);
            tweak.accept(sim, x);
            sim.run();
            // A burst or clip the geometry never allowed is no advantage: only the seeds that sent one count.
            return measuredBursts && sim.bursts + sim.clips > 0 ? new double[]{x[0], x[0], 1.0D} : null;
        });
        if (measuredBursts) {
            a.measured = true;
            a.effectUnit = "blokke";
        }
        a.prediction = true;
        return a;
    }

    /** A {@link MovementSimulation} motion cheat with one setting, judged by {@link #MOVEMENT_FULL_SCOPE}. */
    private static Attack motionCheat(String id, String cheat, String unit, Param p, double resolution,
                                      ToDoubleFunction<double[]> advantage,
                                      BiConsumer<MovementSimulation, double[]> tweak) {
        Attack a = new Attack(id, cheat, unit, new Param[]{p}, new double[]{p.min}, new double[]{resolution},
                advantage, MOVEMENT_FULL_SCOPE, SEEDS, (x, seed, sink) -> {
            MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
            tweak.accept(sim, x);
            sim.run();
            return null;
        });
        a.floor = true;
        a.floorSlack = 0;
        a.prediction = true;
        return a;
    }

    /**
     * A "smart" NoFall that claims the ground once per fall over 3 blocks, at most once per {@code cooldown} seconds,
     * so its failures are spaced by at least that much. Measured: the fewest falls a seed actually spoofed unflagged.
     */
    private static Attack noFall(String id, String cheat, boolean omit) {
        Attack a = new Attack(id, cheat, "spoofede fald (laveste seed)",
                new Param[]{new Param("cooldownS", 0.0, 300.0, false)}, new double[]{300.0}, new double[]{1.0},
                x -> 300.0 - x[0], MOVEMENT_FULL_SCOPE, SEEDS, (x, seed, sink) -> {
                    MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
                    sim.noFallOnce = !omit && x[0] < 300.0D;
                    sim.noFallOmit = omit && x[0] < 300.0D;
                    sim.noFallCooldown = (int) Math.round(x[0] * 20.0D);
                    sim.run();
                    double spoofs = sim.noFallSpoofs;
                    return new double[]{spoofs, spoofs, sim.noFallFalls == 0 ? 0.0D : spoofs / sim.noFallFalls};
                });
        a.floor = true;
        a.floorSlack = 0;
        a.prediction = true;
        a.effectUnit = "fald";
        return measured(a);
    }

    /**
     * PredictionA alone (its NoJumpDelay rule): an earlier jump is a move vanilla makes too (a re-press in the air), so
     * no other check is meant to see it.
     */
    static final String[] JUMP_SCOPE = {"Prediction"};

    /** A {@link MovementSimulation} jump-timing cheat with one setting, judged by {@link #JUMP_SCOPE}. */
    private static Attack jumpCheat(String id, String cheat, String unit, Param p, double resolution,
                                    ToDoubleFunction<double[]> advantage,
                                    BiConsumer<MovementSimulation, double[]> tweak) {
        Attack a = new Attack(id, cheat, unit, new Param[]{p}, new double[]{p.min}, new double[]{resolution},
                advantage, JUMP_SCOPE, SEEDS, (x, seed, sink) -> {
            MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
            tweak.accept(sim, x);
            sim.run();
            return null;
        });
        a.floor = true;
        a.floorSlack = 0;
        a.prediction = true;
        return a;
    }

    /** Head-hitters: 2-block ceilings in stripes 2 wide with 6 open blocks between, the jump key held. */
    private static void headHitters(MovementSimulation sim) {
        sim.ceiling = true;
        sim.ceilingStripe = 2;
        sim.ceilingGap = 6;
        sim.holdJump = true;
    }

    /** {@link MovementSimulation#branch}: the move in one branch scaled, from 1 (vanilla) to {@code max}. */
    private static Attack branchCheat(String id, String cheat, int branch, double max) {
        return branchCheat(id, cheat, branch, max, 0);
    }

    /** {@code omitEvery}: with the cheat on, every this many ticks a moved position is sent look-only (0: never). */
    private static Attack branchCheat(String id, String cheat, int branch, double max, int omitEvery) {
        return movementCheat(id, cheat, "% hurtigere", new Param("speed", 1.0, max, false), 0.002, sim -> {
            sim.branch = branch;
        }, (sim, x) -> {
            sim.branchSpeed = x[0];
            // Not at the vanilla speed: a position left out is part of the cheat, and its failures must count.
            sim.omitEvery = x[0] > 1.0 ? omitEvery : 0;
        });
    }

    /**
     * A velocity attack on {@link MovementSimulation} in a duel (hit every 14-25 ticks, about 300 knockbacks in 5 min),
     * with PredictionA judging too.
     */
    private static Attack velocity(String id, String cheat, String unit, Param[] params, double[] vanilla,
                                   double[] resolution, java.util.function.ToDoubleFunction<double[]> advantage,
                                   String[] scope, BiConsumer<MovementSimulation, double[]> tweak) {
        return velocity(id, cheat, unit, params, vanilla, resolution, advantage, scope, tweak, null);
    }

    /** {@code measure}: the advantage a seed actually reached (null: the setting's). */
    private static Attack velocity(String id, String cheat, String unit, Param[] params, double[] vanilla,
                                   double[] resolution, java.util.function.ToDoubleFunction<double[]> advantage,
                                   String[] scope, BiConsumer<MovementSimulation, double[]> tweak,
                                   java.util.function.ToDoubleFunction<MovementSimulation> measure) {
        Attack a = new Attack(id, cheat, unit, params, vanilla, resolution, advantage, scope, SEEDS,
                (x, seed, sink) -> {
                    MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
                    sim.hitMin = 14;
                    sim.hitRange = 12;
                    // The plugin writes a transaction right before and after each S12 (OutboundBridge).
                    sim.bracketKnockback = true;
                    tweak.accept(sim, x);
                    sim.run();
                    if (measure == null) {
                        return null;
                    }
                    double m = measure.applyAsDouble(sim);
                    return new double[]{m, m, 0.0D};
                });
        a.floor = true;
        a.floorSlack = 0;
        a.prediction = true;
        return a;
    }

    /**
     * An HCF/kit fight as {@link MovementSimulation} plays it: a knockback plugin's values (0.35 away, 0.435 up on the
     * ground), attackers in front with half the hits sprint hits, burning all the time (fire's S12 every 20 ticks) and
     * a Punch II arrow shot at itself every 6 s.
     */
    static void hcf(MovementSimulation sim) {
        sim.kbHorizontal = 0.35D;
        sim.kbVertical = 0.475D;
        sim.kbVerticalLimit = 0.435D;
        sim.kbFromFront = true;
        sim.kbSprintShare = 0.5D;
        sim.fireEvery = 20;
        sim.selfPunchEvery = 120;
        sim.selfPunchLevel = 2;
    }

    /** {@code cut}: how much of the cut applies to the horizontal and the vertical knockback. */
    private static Attack movement(String id, String cheat, double[] cut) {
        Attack a = new Attack(id, cheat, "% knockback fjernet", new Param[]{new Param("kept", 0.0, 1.0, false)},
                new double[]{1.0}, new double[]{0.005}, x -> (1.0 - x[0]) * 100.0, MOVEMENT_SCOPE,
                SEEDS, (x, seed, sink) -> {
            // Search from vanilla downwards: the scan walks from 1.0 to 0.0.
            MovementSimulation sim = new MovementSimulation(seed, 6_000, MovementSimulation.Cheat.NONE, sink);
            sim.velocityHorizontal = 1.0 - (1.0 - x[0]) * cut[0];
            sim.velocityVertical = 1.0 - (1.0 - x[0]) * cut[1];
            sim.run();
            return null;
        });
        a.prediction = true;
        return a;
    }
}
