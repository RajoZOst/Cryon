package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Deterministic packet fuzzing (docs/FUZZ.md): {@link PacketFuzzer} streams through every replayable check, wired as
 * {@link CorpusTest#run} wires them (the trace writer and reader included).
 * <ul>
 *   <li>{@link #vanilla}: what an unmodified 1.8.9 client sends may raise no violation in the checks the model covers.</li>
 *   <li>{@link #chaos}: protocol-valid noise may raise anything, but nothing may throw.</li>
 *   <li>{@link #trackedViewHoldsWhatTheClientShows}: the entity tracker never loses where the client shows a player.</li>
 *   <li>{@link #memory}: under chaos, what the context and its checks hold stops growing.</li>
 *   <li>{@link #versions}, {@link #versionsChaos}, {@link #versionsMemory}: the same for 1.7.10 (ViaRewind) and the
 *       1.9-1.21 releases (ViaVersion, {@link #VERSIONS}), wired as the plugin wires each.</li>
 *   <li>{@link #filled}: the 1.9-1.21.1 releases with ViaVersion on the proxy, which fills their idle ticks.</li>
 *   <li>{@link #proxied}: the 1.9-1.21 releases with ViaVersion on a proxy, which names the version after the join; the
 *       checks {@link LateVersion} counts then.</li>
 *   <li>{@link #modernServer}, {@link #modernServerChaos}, {@link #modernServerMemory}: the same for a modern server
 *       and its 1.20.5+ clients ({@link #MODERN}), with the checks {@code CheckRegistry.attachModern} registers.</li>
 * </ul>
 * Besides {@link CorpusTest#run}'s checks, every run carries the ones it leaves out ({@link #EXTRA}): PredictionA and
 * its relatives, Phase, Inventory and Client.
 * {@code -Dfuzz.seeds=N} sets the number of seeds (default 24), {@code -Dfuzz.seed=S} runs one seed, {@code
 * -Dfuzz.ticks=T} the ticks per seed. A failing seed writes its trace to {@code build/fuzz/} for {@code
 * :replay:traceSummary}; {@code build/fuzz-report.md} lists every run.
 */
class PacketFuzzTest {

    static final File OUT = new File("build/fuzz");
    static final File REPORT = new File("build/fuzz-report.md");

    /**
     * Checks whose verdicts are statistics of a person, not facts about what the client can send: the aim checks, the
     * combat score built on them and KillAuraG's snap onto the target and back judge how a hand moves a mouse, and the fuzzer's mouse is
     * a controller with tremor (vanilla-valid steps, M5, but no human). A flag there says nothing about the client model
     * and is not counted. Every other check must stay at 0 (or at its {@link #KNOWN} false positive).
     */
    static boolean notModelled(CheckType t) {
        return t.family().equals("Aim") || t.family().equals("CombatScore") || t == CheckType.KILLAURA_G;
    }

    /**
     * An open false positive the fuzzer found: reported, not failed, until its fix lands, but capped. On CI's run
     * (the default seeds, {@link #CI_SEEDS} of them) more than {@code maxSeeds} flagged seeds fail the test, so a known
     * false positive cannot quietly grow.
     */
    static final class Known {
        final int maxSeeds;
        final String why;

        Known(int maxSeeds, String why) {
            this.maxSeeds = maxSeeds;
            this.why = why;
        }

        @Override
        public String toString() {
            return why;
        }
    }

    /** The number of vanilla and chaos seeds CI runs ({@code :replay:fuzz}); the {@link Known} caps are for it. */
    static final int CI_SEEDS = 300;

    /** Open false positives the fuzzer found, by check id (see {@link Known}). */
    static final Map<String, Known> KNOWN = new TreeMap<>();

    static {
        KNOWN.put("BacktrackF", new Known(1, "an uplink stall while the target turns: one failure, nothing confirmed"));
        KNOWN.put("HitSelectB", new Known(1, "#469: clicks at random came within a tick of being hit in 3 engagements in a row:"
                + " one failure, nothing confirmed"));
    }

    /**
     * A client version: its protocol, for 1.21.2+ whether ViaVersion 5.13+ ends its ticks, for one that skips idle ticks
     * whether ViaVersion on the proxy fills them, and the server it is on; with {@link #teleports}, one the server
     * teleports all the time and how it answers.
     */
    static final class Client {
        final int protocol;
        final boolean tickEnd;
        final boolean fills;
        /** {@link PacketFuzzer#namedAfter}: above 0 for a client whose version the proxy names after the join. */
        final long namedAfter;
        final PacketFuzzer.TeleportAnswer teleports;
        /** {@link PacketFuzzer#worldEvents}. */
        boolean worldEvents;
        /** {@link PacketFuzzer#rough}. */
        boolean rough;
        final int server;
        final String name;
        /** {@link PacketFuzzer#tickCommands}. */
        final boolean tickCommands;

        Client(int protocol, boolean tickEnd) {
            this(protocol, tickEnd, false);
        }

        Client(int protocol, boolean tickEnd, boolean fills) {
            this(protocol, tickEnd, fills, 0L, null);
        }

        Client(int protocol, boolean tickEnd, boolean fills, long namedAfter) {
            this(protocol, tickEnd, fills, namedAfter, null);
        }

        private Client(int protocol, boolean tickEnd, boolean fills, long namedAfter,
                       PacketFuzzer.TeleportAnswer teleports) {
            this.protocol = protocol;
            this.tickEnd = tickEnd;
            this.fills = fills;
            this.namedAfter = namedAfter;
            this.teleports = teleports;
            this.server = Protocols.V1_8;
            this.tickCommands = false;
            this.name = Protocols.name(protocol).replace(' ', '_') + (tickEnd ? "+tickend" : "")
                    + (fills ? "+filled" : "") + (namedAfter > 0L ? "+late" : "")
                    + (teleports == null ? "" : "+teleports-" + teleports.name().toLowerCase(Locale.ROOT));
        }

        /** On a modern server: a 1.21.2+ one sees each tick end of a 1.21.2+ client. */
        Client(int protocol, int server) {
            this(protocol, server, false);
        }

        Client(int protocol, int server, boolean tickCommands) {
            this.protocol = protocol;
            this.tickEnd = Protocols.sendsTickEnd(protocol) && Protocols.sendsTickEnd(server);
            this.fills = false;
            this.namedAfter = 0L;
            this.teleports = null;
            this.server = server;
            this.tickCommands = tickCommands;
            this.name = Protocols.name(protocol).replace(' ', '_') + "-on-" + Protocols.name(server).replace(' ', '_')
                    + (tickCommands ? "+tick" : "");
        }

        boolean modernServer() {
            return server != Protocols.V1_8;
        }

        boolean counts(CheckType t) {
            return namedAfter > 0L ? LateVersion.judged(t)
                    : modernServer() || !via() || CorpusTest.registeredForVia(t);
        }

        Client withWorldEvents() {
            Client c = copy();
            c.worldEvents = true;
            return c;
        }

        /** The same player on a slow PC and a bad line. */
        Client onSlowPc() {
            Client c = copy();
            c.rough = true;
            return c;
        }

        private Client copy() {
            Client c = modernServer() ? new Client(protocol, server, tickCommands)
                    : new Client(protocol, tickEnd, fills, namedAfter, teleports);
            c.worldEvents = worldEvents;
            c.rough = rough;
            return c;
        }

        Client teleported(PacketFuzzer.TeleportAnswer answer) {
            return new Client(protocol, tickEnd, fills, 0L, answer);
        }

        boolean via() {
            return Protocols.newerThan18(protocol);
        }

        @Override
        public String toString() {
            return rough ? name + "+slow" : name;
        }
    }

    static final Client V1_8 = new Client(Protocols.V1_8, false);

    /**
     * The versions {@link #versions} cycles through by seed: 1.7.10 and one release per step in the 1.9+ facts
     * ({@code docs/CLIENT-1.9.md}: pick yaw 1.11, look 1.13, eye 1.14, threshold 1.18.2, use rotation 1.21, tick end
     * 1.21.2 with and without ViaVersion 5.13, cutoff 1.21.5, sine 1.21.11), and {@link #NEWEST}.
     */
    static final Client[] VERSIONS = {
            new Client(Protocols.V1_7_6, false), new Client(Protocols.V1_9, false), new Client(340, false),
            new Client(404, false), new Client(498, false), new Client(754, false), new Client(756, false),
            new Client(Protocols.V1_18_2, false), new Client(763, false), new Client(Protocols.V1_21, false),
            new Client(Protocols.V1_21_2, true), new Client(Protocols.V1_21_2, false),
            new Client(Protocols.V1_21_5, true), new Client(Protocols.V1_21_11, true)};

    /** Every 15th seed instead, so the other seeds keep their release: the queue of 26.3 and the steps of 26.4. */
    static final Client[] NEWEST = {new Client(Protocols.V26_3, true), new Client(Protocols.V26_4, true)};

    /** Those of them whose ticks ViaVersion ends, but for the ones after a teleport's answer. */
    private static final Client[] ENDS_TICKS = Stream.concat(Arrays.stream(VERSIONS), Arrays.stream(NEWEST))
            .filter(c -> c.tickEnd).toArray(Client[]::new);

    static Client version(long seed) {
        if (seed % 15 == 0) {
            return NEWEST[(int) (seed / 15 % NEWEST.length)];
        }
        return VERSIONS[(int) Math.floorMod(seed, (long) VERSIONS.length)];
    }

    /**
     * Modern servers with their own release's client, and the newest clients on one (ViaVersion on the server): every
     * release whose movement packets, ticks, keys, reach attributes, rotations or interpolation differ.
     */
    static final Client[] MODERN = {
            new Client(Protocols.V1_20_5, Protocols.V1_20_5), new Client(Protocols.V1_21, Protocols.V1_21),
            new Client(Protocols.V1_21_2, Protocols.V1_21_2), new Client(Protocols.V1_21_5, Protocols.V1_21_5),
            new Client(Protocols.V1_21_6, Protocols.V1_21_6), new Client(Protocols.V1_21_9, Protocols.V1_21_9),
            new Client(Protocols.V1_21_11, Protocols.V1_21_11), new Client(Protocols.V26_1, Protocols.V26_1),
            new Client(Protocols.V26_3, Protocols.V1_21_11), new Client(Protocols.V26_4, Protocols.V1_21_11),
            new Client(Protocols.V1_21, Protocols.V1_20_5), new Client(Protocols.V1_21_11, Protocols.V1_20_5),
            new Client(Protocols.V26_4, Protocols.V1_21), new Client(Protocols.V1_21_6, Protocols.V1_21_5),
            new Client(Protocols.V26_1, Protocols.V1_21_11), new Client(Protocols.V26_4, Protocols.V26_1),
            new Client(Protocols.V26_3, Protocols.V26_3), new Client(Protocols.V26_4, Protocols.V26_3)};

    static Client modern(long seed) {
        return MODERN[(int) Math.floorMod(seed, (long) MODERN.length)];
    }

    /** Open false positives of {@link #modernServer}, as {@link #KNOWN}. */
    static final Map<String, Known> KNOWN_MODERN = new TreeMap<>();

    /** The releases {@link #filled} cycles through: those whose idle ticks ViaVersion on the proxy fills. */
    static final Client[] FILLED = {
            new Client(Protocols.V1_9, false, true), new Client(340, false, true), new Client(404, false, true),
            new Client(498, false, true), new Client(754, false, true), new Client(756, false, true),
            new Client(Protocols.V1_18_2, false, true), new Client(763, false, true),
            new Client(Protocols.V1_21, false, true)};

    static Client filled(long seed) {
        return FILLED[(int) Math.floorMod(seed, (long) FILLED.length)];
    }

    /** Open false positives of the version runs ({@link #versions}), as {@link #KNOWN}, capped on CI's run. */
    static final Map<String, Known> KNOWN_VERSIONS = new TreeMap<>();

    /** Those of {@link #filled}: {@link #KNOWN_VERSIONS}' and its own. */
    static final Map<String, Known> KNOWN_FILLED = new TreeMap<>(KNOWN_VERSIONS);

    /** The same for {@link #proxied}. */
    static final Map<String, Known> KNOWN_PROXIED = new TreeMap<>();

    /** Those of {@link #worlds}: {@link #KNOWN_VERSIONS}' and its own. */
    static final Map<String, Known> KNOWN_WORLDS = new TreeMap<>(KNOWN_VERSIONS);

    /** Those of {@link #teleports}. */
    static final Map<String, Known> KNOWN_TELEPORTS = new TreeMap<>();

    /**
     * True for a flag a version run expects by design: ClientE reports every 1.9+ client once at the join ("joined as
     * 1.12.2 through ViaVersion").
     */
    static boolean byDesign(CheckType t, Client c) {
        return t == CheckType.CLIENT_E && c.via();
    }

    static final class Run {
        final long seed;
        final PacketFuzzer.Mode mode;
        Client client = V1_8;
        /** Violations of checks the plugin does not register for this client's version (1.9+), by check id. */
        final TreeMap<String, Integer> unregistered = new TreeMap<>();
        final TreeMap<String, Integer> flags = new TreeMap<>();
        final TreeMap<String, Integer> confirmed = new TreeMap<>();
        final TreeMap<String, Long> firstAt = new TreeMap<>();
        final TreeMap<String, String> firstDetail = new TreeMap<>();
        final List<long[]> memory = new ArrayList<>();
        final List<String> memoryTop = new ArrayList<>();
        int[] counts;
        java.util.List<long[]> conditions = new ArrayList<>();
        int frameRateChanges;
        int serverLagSpikes;
        /** {@link PacketFuzzer#stateErrors}, {@link PacketFuzzer#stateKnown}. */
        int stateErrors;
        String firstStateError;
        int stateKnown;
        /** Teleports answered wrongly ({@link PacketFuzzer.TeleportAnswer}). */
        int wrongAnswers;
        byte[] trace;
        Throwable failure;
        boolean hung;
        double seconds;
        Run(long seed, PacketFuzzer.Mode mode) {
            this.seed = seed;
            this.mode = mode;
        }

        String id() {
            return mode.name().toLowerCase(Locale.ROOT) + "-" + seed + (client == V1_8 ? "" : "-" + client);
        }
    }

    static byte[] trace(long seed, PacketFuzzer.Mode mode, int ticks, Run into) {
        return trace(seed, mode, V1_8, ticks, into);
    }

    static byte[] trace(long seed, PacketFuzzer.Mode mode, Client client, int ticks, Run into) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        String name = "fuzz-" + mode.name().toLowerCase(Locale.ROOT) + "-" + seed;
        try (TraceWriter w = new TraceWriter(out, "fuzz", UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)),
                name)) {
            PacketFuzzer f = new PacketFuzzer(seed, mode, ticks, client.protocol, client.tickEnd, client.fills,
                    client.namedAfter, client.server);
            f.worldEvents = client.worldEvents;
            f.tickCommands = client.tickCommands;
            f.rough = client.rough;
            if (client.teleports != null) {
                f.teleports(client.teleports);
            }
            f.run(w);
            if (into != null) {
                System.arraycopy(f.counts, 0, into.counts, 0, into.counts.length);
                into.frameRateChanges = f.frameRateChanges;
                into.serverLagSpikes = f.serverLagSpikes;
                into.stateErrors = f.stateErrors;
                into.firstStateError = f.firstStateError;
                into.stateKnown = f.stateKnown;
                into.conditions = f.conditions;
                into.wrongAnswers = f.cheated;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Seconds one seed may take before it counts as a hang (a check looping on what the stream sent). */
    static final int BUDGET_SECONDS = Integer.getInteger("fuzz.budget", 60);

    /**
     * {@link #runInline} on its own thread within {@link #BUDGET_SECONDS}: a seed that takes longer fails with the
     * stack it was in (the thread is left behind, so the caller stops after the first hang).
     */
    static Run run(long seed, PacketFuzzer.Mode mode, int ticks, int[] samples) {
        return run(seed, mode, V1_8, ticks, samples);
    }

    static Run run(long seed, PacketFuzzer.Mode mode, Client client, int ticks, int[] samples) {
        Run[] out = new Run[1];
        Thread worker = new Thread(() -> out[0] = runInline(seed, mode, client, ticks, samples), "fuzz-" + seed);
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(BUDGET_SECONDS * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (out[0] != null) {
            return out[0];
        }
        Run hung = new Run(seed, mode);
        hung.client = client;
        hung.counts = new int[PacketFuzzer.KINDS.length];
        Throwable where = new IllegalStateException("still running after " + BUDGET_SECONDS + " s (hang)");
        where.setStackTrace(worker.getStackTrace());
        hung.failure = where;
        hung.hung = true;
        hung.trace = trace(seed, mode, client, ticks, null);
        hung.seconds = BUDGET_SECONDS;
        return hung;
    }

    /** One seed through every check; {@code samples}: client ticks at which the reachable state is measured. */
    static Run runInline(long seed, PacketFuzzer.Mode mode, Client client, int ticks, int[] samples) {
        Run run = new Run(seed, mode);
        run.client = client;
        long start = System.nanoTime();
        run.counts = new int[PacketFuzzer.KINDS.length];
        try {
            run.trace = trace(seed, mode, client, ticks, run);
            CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
            byte[] bytes = run.trace;
            long[] clock = new long[1];
            // Reports count from here: a second after the version is known, if it came late (VersionHold).
            long[] countsFrom = {client.namedAfter == 0L ? Long.MIN_VALUE : Long.MAX_VALUE};
            ViolationSink record = v -> {
                String id = v.check.id();
                if (clock[0] < countsFrom[0]) {
                    return;
                }
                if (!client.counts(v.check)) {
                    run.unregistered.merge(id, 1, Integer::sum);
                    return;
                }
                run.flags.merge(id, 1, Integer::sum);
                if (v.confirmed) {
                    run.confirmed.merge(id, 1, Integer::sum);
                }
                if (!run.firstAt.containsKey(id)) {
                    run.firstAt.put(id, clock[0]);
                    run.firstDetail.put(id, String.valueOf(v.detail));
                }
            };
            if (client.modernServer()) {
                judgeModern(run, () -> cfg, record, client.tickEnd, clock, samples);
                run.seconds = (System.nanoTime() - start) / 1e9;
                return run;
            }
            Extra extra = new Extra(() -> cfg, record, client, new Random(seed * 31L + mode.ordinal()), mode == PacketFuzzer.Mode.CHAOS);
            ConnectionEvents tap = new NoOpConnectionEvents() {
                @Override
                public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                         float yaw, float pitch, boolean onGround) {
                    clock[0] = nanos;
                }

                @Override
                public void clientVersion(long nanos, int protocol) {
                    if (client.namedAfter > 0L) {
                        countsFrom[0] = nanos + 1_000_000_000L;
                    }
                }

                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    extra.block(nanos, x, y, z, state);
                }

                @Override
                public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                    extra.chunk(kind, chunkX, chunkZ);
                }
            };
            CorpusTest.run("", run.id(), () -> new ByteArrayInputStream(bytes), "legit", "-", () -> cfg,
                    new CorpusTest.Probe() {
                        @Override
                        public void onViolation(Violation v) {
                            record.onViolation(v);
                        }

                        @Override
                        public int protocol() {
                            return client.protocol;
                        }

                        @Override
                        public void unregistered(Violation v) {
                            record.onViolation(v);
                        }

                        @Override
                        public ConnectionEvents tap() {
                            return tap;
                        }

                        @Override
                        public void attach(PlayerContext ctx) {
                            extra.attach(ctx);
                            if (samples == null) {
                                return;
                            }
                            measure(ctx, run, samples);
                        }

                        @Override
                        public void summary(String line) {
                        }
                    });
        } catch (Throwable t) {
            run.failure = t;
        }
        run.seconds = (System.nanoTime() - start) / 1e9;
        return run;
    }

    private static void measure(PlayerContext ctx, Run run, int[] samples) {
        int[] tick = new int[1];
        ctx.addTickListener((p, nanos) -> {
            tick[0]++;
            for (int s : samples) {
                if (tick[0] == s) {
                    ReachableState st = ReachableState.measure(p);
                    run.memory.add(new long[]{s, st.total});
                    run.memoryTop.add(st.top(6));
                }
            }
        });
    }

    /** The trace through the checks of a modern server, wired as {@code CheckRegistry.attachModern} wires them. */
    private static void judgeModern(Run run, java.util.function.Supplier<CheckConfig> cfg, ViolationSink sink,
                                    boolean tickEnd, long[] clock, int[] samples) throws IOException {
        TraceReader reader = new TraceReader(new ByteArrayInputStream(run.trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        ctx.addTickListener((p, nanos) -> clock[0] = nanos);
        ctx.addListeners(new TimerChecks(cfg, sink));
        new BadPacketsChecks(cfg, sink).addAnswerListeners(ctx);
        CombatChecks combat = new CombatChecks(cfg, sink);
        ctx.addListeners(combat);
        ctx.addListeners(new KillAuraChecks(cfg, sink));
        ctx.addListeners(new AutoClickerChecks(cfg, sink));
        ctx.addListeners(new PacketOrderChecks(cfg, sink));
        ctx.addListeners(new CrystalAuraChecks(cfg, sink));
        ctx.addListeners(new AnchorAuraChecks(cfg, sink));
        ctx.addListeners(new AutoTotemChecks(cfg, sink));
        ctx.addListeners(new ClickPointChecks(cfg, sink));
        if (tickEnd) {
            ctx.addListeners(new ModernRefillChecks(cfg, sink));
            ctx.addListeners(new InventoryWalkChecks(cfg, sink));
        }
        if (samples != null) {
            measure(ctx, run, samples);
        }
        reader.replay(ctx);
    }

    /**
     * The checks {@link CorpusTest#run} leaves out, wired as {@code CheckRegistry.attach} and {@code WallService} wire
     * them (WallService drains Phase before PredictionA, which leaves Phase's moves to it): PredictionA (with
     * its input rules, GroundSpoof, ...) and PhaseA-D in the fuzzer's recorded world, Inventory
     * and Client. ClientChecks reads plugin messages and the
     * settings packet, which traces do not carry: fed here from the seed, at the join, as the 1.8.9 client sends them
     * ({@code C15} then {@code MC|Brand} "vanilla"); under chaos any channel, brand and settings, now and then again.
     * Their violations are recorded with the rest, but do not feed the run's rating or adaptive strictness.
     */
    static final class Extra {
        final TraceWorld world = new TraceWorld();
        final TraceBlockView view = new TraceBlockView(world);
        final PredictionChecks prediction;
        final PhaseChecks phase;
        final ClientChecks client;
        final InventoryChecks inventory;
        private final Random r;
        private final boolean chaos;
        private PlayerContext ctx;
        private int ticks;

        Extra(java.util.function.Supplier<CheckConfig> cfg, ViolationSink sink, Client version, Random r,
              boolean chaos) {
            this.r = r;
            this.chaos = chaos;
            prediction = new PredictionChecks(cfg, sink,
                    version.via() ? SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM : 0);
            phase = new PhaseChecks(cfg, sink);
            prediction.setMoveOwner(phase);
            client = new ClientChecks(cfg, () -> ClientRules.DEFAULTS, sink, version.protocol, null);
            inventory = new InventoryChecks(cfg, sink);
        }

        void attach(PlayerContext ctx) {
            this.ctx = ctx;
            ctx.addTickListener((p, nanos) -> {
                if (ticks++ == 0) {
                    join(p);
                } else if (chaos && r.nextInt(400) == 0) {
                    noise(p);
                }
            });
            ctx.addListeners(client);
            ctx.addListeners(inventory);
            ctx.addListeners(phase);
            ctx.addListeners(prediction);
            // WallService's drain, once per tick here: the world as the server has it, Phase first.
            ctx.addTickListener((p, nanos) -> {
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
                view.at(nanos);
                phase.drain(view, world, false);
                prediction.drain(world);
            });
        }

        void block(long nanos, int x, int y, int z, int state) {
            if (ctx != null && ticks > 0 && state != 0) {
                // The client's own placement (the fuzzer writes it right behind its C08), as the plugin's BlockSync
                // knows it: air for ticks before the click, then the block once the next transaction is answered.
                world.placement(x, y, z, state, nanos, ctx.latency().sentSequence() + 1);
            } else if (ctx != null && ticks > 0) {
                world.dig(x, y, z, nanos, ctx.latency().sentSequence() + 1); // its own dig, written behind its C07
            } else {
                world.block(x, y, z, state);
            }
            view.written(nanos, x, y, z);
        }

        void chunk(int kind, int chunkX, int chunkZ) {
            world.chunk(kind, chunkX, chunkZ, ctx == null ? 0 : ctx.latency().sentSequence());
        }

        private void join(PlayerContext p) {
            if (!chaos) {
                // handleJoinGame: the settings, then the brand.
                client.onSettings(p, "en_US", 2 + r.nextInt(31), 0x7F);
                client.onPluginMessage(p, ClientChecks.BRAND, string("vanilla"));
                return;
            }
            noise(p);
        }

        private static final String[] CHANNELS = {ClientChecks.BRAND, "REGISTER", "UNREGISTER", ClientChecks.FML_HANDSHAKE,
                "MC|BOpen", "WDL|INIT", "LOLIMAHCKER", "5zig_Set", "BSM", "LMC", "", null};

        /** Any channel with any bytes, any settings (chaos). */
        private void noise(PlayerContext p) {
            int n = 1 + r.nextInt(4);
            for (int i = 0; i < n; i++) {
                String channel = CHANNELS[r.nextInt(CHANNELS.length)];
                byte[] data;
                int k = r.nextInt(4);
                if (k == 0) {
                    data = null;
                } else if (k == 1) {
                    data = string(r.nextBoolean() ? "vanilla" : "fml,forge" + r.nextInt(100));
                } else {
                    data = new byte[r.nextInt(k == 2 ? 8 : 300)];
                    r.nextBytes(data);
                }
                client.onPluginMessage(p, channel, data);
            }
            if (r.nextBoolean()) {
                String[] locales = {"en_US", "da_DK", "", "xx", "en_us_extra_long_locale", null};
                client.onSettings(p, locales[r.nextInt(locales.length)], r.nextInt(70) - 4, r.nextInt(256));
            }
        }

        /** A plugin-message string: VarInt length, then UTF-8. */
        private static byte[] string(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[b.length + 1];
            out[0] = (byte) b.length;
            System.arraycopy(b, 0, out, 1, b.length);
            return out;
        }
    }

    static long[] seeds(long base) {
        String one = System.getProperty("fuzz.seed");
        if (one != null) {
            return new long[]{Long.parseLong(one)};
        }
        int n = Integer.getInteger("fuzz.seeds", 24);
        // -Dfuzz.offset=N explores seeds beyond the ones CI runs (base + N, base + N + 1, ...).
        long first = base + Long.getLong("fuzz.offset", 0L);
        long[] s = new long[n];
        for (int i = 0; i < n; i++) {
            s[i] = first + i;
        }
        return s;
    }

    static int ticks(int def) {
        return Integer.getInteger("fuzz.ticks", def);
    }

    @Test
    void vanilla() {
        vanillaRuns("Vanilla", "vanilla", 1, seed -> V1_8, KNOWN);
    }

    /**
     * Vanilla clients of every other version ({@link #VERSIONS}, one per seed): the checks the plugin registers for
     * that version may not flag (1.7: all of them; 1.9+: {@link CorpusTest#registeredForVia}), except the capped
     * {@link #KNOWN_VERSIONS}. The flags of checks not yet registered for 1.9+ are a table for #261, not failures.
     */
    @Test
    void versions() {
        vanillaRuns("Versions", "versions", 3_000_001, PacketFuzzTest::version, KNOWN_VERSIONS);
    }

    /** Vanilla 1.20.5+ clients on modern servers ({@link #MODERN}, one per seed): no check registered there may flag. */
    @Test
    void modernServer() {
        vanillaRuns("Modern server", "modernServer", 9_000_001, PacketFuzzTest::modern, KNOWN_MODERN);
    }

    /**
     * {@link #modernServer} with deaths, respawns and world changes: what a respawn keeps, the server says
     * ({@code ConnectionEvents.serverRespawnKeeps}); on half of the seeds without a death screen.
     */
    @Test
    void modernServerWorlds() {
        vanillaRuns("Modern server, world changes", "modernServerWorlds", 9_500_001, seed -> modern(seed).withWorldEvents(),
                KNOWN_MODERN);
    }

    /**
     * {@link #versions} with ViaVersion on the proxy: its status-only packet for each idle tick ({@code simulate-pt})
     * comes between any two of the client's packets and is none of its ticks.
     */
    @Test
    void filled() {
        vanillaRuns("Versions, idle ticks filled by the proxy", "filled", 6_000_001, PacketFuzzTest::filled,
                KNOWN_FILLED);
    }

    /**
     * {@link #versions} with ViaVersion on a proxy that names the version after the join ({@link
     * PacketFuzzer#namedAfter}) and fills idle ticks: the checks were attached as for 1.8 and learn the release 0.1-2 s
     * after the join. What they report until a second after that is dropped, then the checks of {@link LateVersion} count.
     */
    @Test
    void proxied() {
        vanillaRuns("Versions named late by the proxy", "proxied", 7_000_001, seed -> {
            Client[] releases = Arrays.stream(VERSIONS).filter(Client::via).toArray(Client[]::new);
            Client release = releases[(int) Math.floorMod(seed, (long) releases.length)];
            return new Client(release.protocol, release.tickEnd, Protocols.skipsTicks(release.protocol, release.tickEnd),
                    (100L + Math.floorMod(seed * 7919L, 1900L)) * 1_000_000L);
        }, KNOWN_PROXIED);
    }

    /**
     * Every kind of client through deaths, respawns, world changes, chunks sent again and blocks others change, mixed
     * with the lag of the other runs.
     */
    @Test
    void worlds() {
        vanillaRuns("World changes", "worlds", 9_000_001, seed -> (seed % 5 == 0 ? V1_8 : seed % 5 == 1 ? filled(seed / 5)
                : version(seed)).withWorldEvents(), KNOWN_WORLDS);
    }

    /**
     * Vanilla clients of every version that are teleported about 280 times in two minutes: warps, setbacks in place and
     * in the air, in series of up to 30 ticks, several within one tick, with ping, stalls and server lag in between.
     */
    @Test
    void teleports() {
        vanillaRuns("Teleports", "teleports", 7_000_001, seed -> teleportedClient(seed)
                .teleported(PacketFuzzer.TeleportAnswer.VANILLA), KNOWN_TELEPORTS);
    }

    /** 1.8.9 every third seed, one with filled idle ticks every sixth, the other versions in between. */
    private static Client teleportedClient(long seed) {
        return seed % 3 == 0 ? V1_8 : seed % 6 == 1 ? filled(seed / 6) : version(seed);
    }

    /** Every other way to answer a teleport is caught in every run, on every kind of client. */
    @Test
    void wrongTeleportAnswers() {
        List<String> missed = new ArrayList<>();
        Client[] clients = {V1_8, new Client(763, false), new Client(Protocols.V1_21_11, true)};
        for (PacketFuzzer.TeleportAnswer answer : PacketFuzzer.TeleportAnswer.values()) {
            if (answer == PacketFuzzer.TeleportAnswer.VANILLA) {
                continue;
            }
            for (int i = 0; i < clients.length; i++) {
                Run r = run(7_500_001L + i, PacketFuzzer.Mode.VANILLA, clients[i].teleported(answer), ticks(2400), null);
                progress(r);
                if (r.failure != null) {
                    fail(r.id() + " threw " + stack(r.failure));
                }
                int most = 0;
                for (Map.Entry<String, Integer> e : r.flags.entrySet()) {
                    CheckType t = CheckType.byId(e.getKey());
                    if (t != null && !notModelled(t) && !byDesign(t, r.client)) {
                        most = Math.max(most, e.getValue());
                    }
                }
                assertTrue(r.wrongAnswers > 0, r.id());
                if (most < Math.min(5, r.wrongAnswers)) {
                    missed.add(r.id() + " (" + r.wrongAnswers + " wrong answers): " + r.flags);
                }
            }
        }
        assertTrue(missed.isEmpty(), "teleport answers not caught:\n  " + String.join("\n  ", missed));
    }

    /** {@link #modernServer} while an operator uses {@code /tick rate}, {@code freeze} and {@code step} all along. */
    @Test
    void modernServerTickCommands() {
        vanillaRuns("Modern server, /tick", "modernServerTickCommands", 8_000_001, seed -> {
            Client c = modern(seed);
            c = new Client(c.protocol, c.server, true);
            return (seed / 5 & 1L) == 0L ? c : c.withWorldEvents();
        }, KNOWN_MODERN);
    }

    /**
     * Timer alone, for every kind of client on a slow PC and a bad line ({@link PacketFuzzer#rough}): no tick fails, so
     * lag and a low frame rate never drop one ({@code mitigation.timer-drop}), set back or weaken a hit (#34).
     */
    @Test
    void timerOnSlowPcs() throws IOException {
        List<String> failed = new ArrayList<>();
        CheckConfig cfg = CheckConfig.defaults();
        for (long seed : seeds(9_700_001)) {
            Run r = new Run(seed, PacketFuzzer.Mode.VANILLA);
            r.client = anyClient(seed).onSlowPc();
            r.counts = new int[PacketFuzzer.KINDS.length];
            r.trace = trace(seed, r.mode, r.client, ticks(2400), r);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), r.id());
            long[] at = new long[1];
            String[] first = new String[1];
            TimerChecks timer = new TimerChecks(() -> cfg, v -> {
                if (first[0] == null) {
                    first[0] = String.format(Locale.ROOT, "%s at %.2f s during %s: %s", v.check.id(), at[0] / 1e9,
                            during(r, at[0]), v.detail);
                }
            });
            ctx.addTickListener((player, nanos) -> at[0] = nanos);
            ctx.addListeners(timer);
            new TraceReader(new ByteArrayInputStream(r.trace)).replay(ctx);
            assertTrue(timer.evaluatedTicks() > 0, r.id());
            if (first[0] != null || timer.excessTicks() > 0) {
                dump(r);
                failed.add(r.id() + ": " + timer.failures(CheckType.TIMER_A) + " ticks failed TimerA and "
                        + timer.failures(CheckType.TIMER_B) + " TimerB, first " + first[0]);
            }
        }
        assertTrue(failed.isEmpty(), "legitimate ticks failed:\n  " + String.join("\n  ", failed));
    }

    /** By turns 1.8.9, the other versions, filled idle ticks, teleports and modern servers, with and without deaths. */
    private static Client anyClient(long seed) {
        long next = seed / 8;
        switch ((int) (seed % 8)) {
            case 0:
                return V1_8;
            case 1:
                return V1_8.withWorldEvents();
            case 2:
                return version(next);
            case 3:
                return version(next).withWorldEvents();
            case 4:
                return filled(next);
            case 5:
                return teleportedClient(next).teleported(PacketFuzzer.TeleportAnswer.VANILLA);
            case 6:
                return modern(next);
            default:
                return modern(next).withWorldEvents();
        }
    }

    private static void vanillaRuns(String title, String test, long base, java.util.function.LongFunction<Client> pick,
                                    Map<String, Known> knownChecks) {
        List<String> problems = new ArrayList<>();
        List<String> known = new ArrayList<>();
        Map<String, Integer> knownSeeds = new TreeMap<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        for (long seed : seeds(base)) {
            Run r = run(seed, PacketFuzzer.Mode.VANILLA, pick.apply(seed), ticks(2400), null);
            progress(r);
            runs.add(r);
            for (int i = 0; i < total.length; i++) {
                total[i] += r.counts[i];
            }
            if (r.failure != null) {
                problems.add(r.id() + ": " + (r.hung ? "hung" : "threw") + " " + stack(r.failure));
                dump(r);
                if (r.hung) {
                    break;
                }
                continue;
            }
            boolean bad = r.stateErrors != 0;
            if (bad) {
                problems.add(r.id() + ": the kernel had " + r.stateErrors + " movement packets' keys otherwise, first at "
                        + r.firstStateError);
            }
            for (Map.Entry<String, Integer> e : r.flags.entrySet()) {
                CheckType t = CheckType.byId(e.getKey());
                if (t != null && (notModelled(t) || byDesign(t, r.client))) {
                    continue;
                }
                long at = r.firstAt.get(e.getKey());
                String line = String.format(Locale.ROOT, "%s: %s %d (%d confirmed; first at %.2f s during %s: %s)",
                        r.id(), e.getKey(), e.getValue(), r.confirmed.getOrDefault(e.getKey(), 0), at / 1e9,
                        during(r, at), r.firstDetail.get(e.getKey()));
                if (knownChecks.containsKey(e.getKey())) {
                    dump(r);
                    known.add(line);
                    knownSeeds.merge(e.getKey(), 1, Integer::sum);
                    continue;
                }
                bad = true;
                problems.add(line);
            }
            if (bad) {
                dump(r);
            }
            r.trace = null; // the report keeps every run, the heap only failing traces (on disk)
        }
        if (ciRun()) {
            for (Map.Entry<String, Integer> e : knownSeeds.entrySet()) {
                Known k = knownChecks.get(e.getKey());
                if (e.getValue() > k.maxSeeds) {
                    problems.add(String.format(Locale.ROOT, "%s: known false positive grew: %d of %d seeds flagged, "
                            + "at most %d allowed (%s)", e.getKey(), e.getValue(), CI_SEEDS, k.maxSeeds, k.why));
                }
            }
        }
        report(title, runs, total, problems);
        note(known, knownSeeds, knownChecks);
        unregisteredTable(runs);
        if (System.getProperty("fuzz.seed") == null && base == 1) {
            // Every requested packet type is in the streams.
            // C03-C06, C0F, C00, C02 (attack and interact), C08 (block and use), C07, C09, C13, C0B, C0E, and the
            // packets around them (C0A, C0D, C16) and from the server (S08, S12).
            for (int k : new int[]{PacketFuzzer.K_FLYING, PacketFuzzer.K_POS, PacketFuzzer.K_LOOK,
                    PacketFuzzer.K_POS_LOOK, PacketFuzzer.K_TX, PacketFuzzer.K_KEEPALIVE, PacketFuzzer.K_ATTACK,
                    PacketFuzzer.K_INTERACT, PacketFuzzer.K_PLACE, PacketFuzzer.K_USE, PacketFuzzer.K_DIG,
                    PacketFuzzer.K_HELD, PacketFuzzer.K_ABILITIES, PacketFuzzer.K_ACTION, PacketFuzzer.K_CLICK,
                    PacketFuzzer.K_SWING, PacketFuzzer.K_CLOSE, PacketFuzzer.K_STATUS, PacketFuzzer.K_TELEPORT,
                    PacketFuzzer.K_VELOCITY}) {
                assertTrue(total[k] > 0, "vanilla fuzz never sent " + PacketFuzzer.KINDS[k]);
            }
        }
        if (System.getProperty("fuzz.seed") == null && test.equals("modernServer")) {
            for (int k : new int[]{PacketFuzzer.K_ATTACK, PacketFuzzer.K_INTERACT, PacketFuzzer.K_USE, PacketFuzzer.K_DIG,
                    PacketFuzzer.K_TELEPORT, PacketFuzzer.K_INPUT, PacketFuzzer.K_OFFHAND, PacketFuzzer.K_ROTATION,
                    PacketFuzzer.K_SHAPE}) {
                assertTrue(total[k] > 0, "modern server fuzz never sent " + PacketFuzzer.KINDS[k]);
            }
        }
        if (!problems.isEmpty()) {
            fail(test + " fuzz (reproduce one: ./gradlew :replay:fuzz --tests '*PacketFuzzTest." + test + "' "
                    + "-Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
        }
    }

    @Test
    void chaos() {
        chaosRuns("Chaos", "chaos", 1_000_001, seed -> V1_8);
    }

    /** {@link #chaos} for every other version ({@link #VERSIONS}, one per seed). */
    @Test
    void versionsChaos() {
        chaosRuns("Versions chaos", "versionsChaos", 4_000_001, PacketFuzzTest::version);
    }

    /** As {@link #versionsChaos} through deaths, world changes, columns sent again and other players' blocks. */
    @Test
    void worldsChaos() {
        chaosRuns("Worlds chaos", "worldsChaos", 10_000_001, seed -> (seed % 5 == 0 ? V1_8 : version(seed))
                .withWorldEvents());
    }

    /** {@link #chaos} on a modern server, with what only such a server sends; every other seed with world changes. */
    @Test
    void modernServerChaos() {
        chaosRuns("Modern server chaos", "modernServerChaos", 7_000_001,
                seed -> (seed / 7 & 1L) == 0L ? modern(seed) : modern(seed).withWorldEvents());
    }

    private static void chaosRuns(String title, String test, long base, java.util.function.LongFunction<Client> pick) {
        List<String> problems = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        for (long seed : seeds(base)) {
            Run r = run(seed, PacketFuzzer.Mode.CHAOS, pick.apply(seed), ticks(2400), null);
            progress(r);
            runs.add(r);
            for (int i = 0; i < total.length; i++) {
                total[i] += r.counts[i];
            }
            if (r.failure != null) {
                problems.add(r.id() + ": " + (r.hung ? "hung" : "threw") + " " + stack(r.failure));
                dump(r);
                if (r.hung) {
                    break;
                }
            }
            r.trace = null;
        }
        report(title, runs, total, problems);
        if (!problems.isEmpty()) {
            fail(test + " fuzz (reproduce one: ./gradlew :replay:fuzz --tests '*PacketFuzzTest." + test + "' "
                    + "-Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * Long chaos runs: the reachable state at 1/3 of the run is the warm-up (every bounded buffer full), from there to
     * the end it may grow by at most 10 % (plus 2,000 units for the entities and windows the run happens to hold).
     */
    @Test
    void memory() {
        memoryRuns("Memory", new long[]{2_000_001, 2_000_002}, seed -> V1_8);
    }

    /** {@link #memory} for a 1.7.10, a skipping 1.12.2 and a tick-ending 1.21.11 client. */
    @Test
    void versionsMemory() {
        memoryRuns("Versions memory", new long[]{5_000_001, 5_000_002, 5_000_003}, seed ->
                seed == 5_000_001 ? VERSIONS[0] : seed == 5_000_002 ? VERSIONS[2] : VERSIONS[VERSIONS.length - 1]);
    }

    /** World changes must not leave anything behind either: entities, blocks, columns, window and key state. */
    @Test
    void worldsMemory() {
        memoryRuns("Worlds memory", new long[]{11_000_001, 11_000_002, 11_000_003}, seed ->
                (seed == 11_000_001 ? V1_8 : seed == 11_000_002 ? VERSIONS[0] : VERSIONS[VERSIONS.length - 1])
                        .withWorldEvents());
    }

    /** {@link #memory} for 1.20.5 and 1.21.11 on servers of their own, 1.21.11 with world changes. */
    @Test
    void modernServerMemory() {
        memoryRuns("Modern server memory", new long[]{8_000_001, 8_000_002}, seed ->
                seed == 8_000_001 ? MODERN[0] : MODERN[6].withWorldEvents());
    }

    private static void memoryRuns(String title, long[] ciSeeds, java.util.function.LongFunction<Client> pick) {
        int ticks = Integer.getInteger("fuzz.memory.ticks", 36_000);
        List<String> problems = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        String one = System.getProperty("fuzz.seed");
        long[] seeds = one != null ? new long[]{Long.parseLong(one)} : ciSeeds;
        for (long seed : seeds) {
            Run r = run(seed, PacketFuzzer.Mode.CHAOS, pick.apply(seed), ticks,
                    new int[]{ticks / 3, ticks * 2 / 3, ticks});
            runs.add(r);
            if (r.failure != null) {
                problems.add(r.id() + ": threw " + stack(r.failure));
                continue;
            }
            if (r.memory.size() < 2) {
                problems.add(r.id() + ": only " + r.memory.size() + " samples");
                continue;
            }
            long warm = r.memory.get(0)[1];
            long end = r.memory.get(r.memory.size() - 1)[1];
            if (end > warm * 1.10D + 2_000) {
                problems.add(String.format(Locale.ROOT, "%s: reachable state grew %d -> %d units (%s -> %s)", r.id(),
                        warm, end, r.memoryTop.get(0), r.memoryTop.get(r.memoryTop.size() - 1)));
            }
        }
        report(title, runs, total, problems);
        if (!problems.isEmpty()) {
            fail("memory fuzz:\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * The tracked view holds the truth: at the end of every tick, whatever the ping, jitter, stalls and lag spikes, the
     * position the client shows the other player at lies in one of {@link TrackedPlayer}'s branches. Reach, Hitbox,
     * Misplace and Backtrack are exact only while it does. A clean model misses by 0; 1e-9 is rounding.
     */
    @Test
    void trackedViewHoldsWhatTheClientShows() {
        trackedView(1, seed -> V1_8);
    }

    /** As {@link #trackedViewHoldsWhatTheClientShows}, for every client of a modern server that ends its ticks. */
    @Test
    void trackedViewHoldsWhatAModernClientShows() {
        Client[] clients = Arrays.stream(MODERN).filter(c -> c.tickEnd).toArray(Client[]::new);
        trackedView(8_500_001, seed -> clients[(int) Math.floorMod(seed, (long) clients.length)]);
    }

    /**
     * As {@link #trackedViewHoldsWhatTheClientShows} for every version, teleported all the time: ViaVersion hides a
     * 1.21.2+ client's tick after an answer ({@link PlayerContext#answersHideTicks}), and a tick in the air may look like
     * the answer to the next teleport.
     */
    @Test
    void trackedViewHoldsWhatATeleportedClientShows() {
        trackedView(7_600_001, seed -> (seed % 4 == 0 ? V1_8 : seed % 4 == 1 ? ENDS_TICKS[(int) (seed / 4
                % ENDS_TICKS.length)] : version(seed)).teleported(PacketFuzzer.TeleportAnswer.VANILLA));
    }

    private static void trackedView(long base, java.util.function.LongFunction<Client> pick) {
        List<String> problems = new ArrayList<>();
        long[] judged = new long[1];
        for (long seed : seeds(base)) {
            Client c = pick.apply(seed);
            PacketFuzzer f = new PacketFuzzer(seed, PacketFuzzer.Mode.VANILLA, ticks(2400), c.protocol, c.tickEnd, false,
                    0L, c.server);
            if (c.teleports != null) {
                f.teleports(c.teleports);
            }
            f.shown = new ArrayList<>();
            PlayerContext ctx = new PlayerContext(new UUID(0L, seed), "fuzz");
            List<double[]> views = new ArrayList<>();
            List<Integer> ticks = new ArrayList<>();
            ctx.addTickListener((p, nanos) -> {
                TrackedPlayer t = p.entities().get(PacketFuzzer.TARGET);
                boolean known = t != null && t.spawnedOnClient(p.latency().ackedSequence()) && !t.degraded();
                double[] view = known ? new double[4 * t.branchCount()] : null;
                for (int b = 0; known && b < t.branchCount(); b++) {
                    view[4 * b] = t.branchX(b);
                    view[4 * b + 1] = t.branchY(b);
                    view[4 * b + 2] = t.branchZ(b);
                    view[4 * b + 3] = t.branchRadius(b);
                }
                views.add(view);
                ticks.add(f.shownAt);
            });
            f.run(ctx);
            for (int i = 0; i < views.size(); i++) {
                double[] view = views.get(i);
                double[] at = ticks.get(i) < 0 ? null : f.shown.get(ticks.get(i));
                if (view == null || at == null) {
                    continue;
                }
                judged[0]++;
                double off = Double.POSITIVE_INFINITY;
                for (int b = 0; b < view.length; b += 4) {
                    double dx = view[b] - at[0];
                    double dy = view[b + 1] - at[1];
                    double dz = view[b + 2] - at[2];
                    off = Math.min(off, Math.sqrt(dx * dx + dy * dy + dz * dz) - view[b + 3]);
                }
                if (off > 1.0E-9D) {
                    problems.add(String.format(Locale.ROOT, "vanilla-%d-%s tick %d: shown at %.5f %.5f %.5f, %.3e outside"
                            + " every branch (%d)", seed, c, i, at[0], at[1], at[2], off, view.length / 4));
                    break;
                }
            }
        }
        assertTrue(judged[0] > 0, "no tick had a tracked player");
        if (!problems.isEmpty()) {
            fail("tracked view:\n  " + String.join("\n  ", problems));
        }
    }

    /** The same seed writes the same bytes: every failure reproduces from its seed alone. */
    @Test
    void deterministic() {
        for (PacketFuzzer.Mode m : PacketFuzzer.Mode.values()) {
            for (Client c : new Client[]{V1_8, VERSIONS[0], VERSIONS[2], VERSIONS[VERSIONS.length - 1], MODERN[6]}) {
                byte[] a = trace(42, m, c, 600, null);
                byte[] b = trace(42, m, c, 600, null);
                assertArrayEquals(sha(a), sha(b), m + " " + c + ": seed 42 wrote two different streams");
            }
        }
    }

    private static byte[] sha(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One line per finished seed in {@code build/fuzz-progress.txt}, so a long run can be followed. */
    private static void progress(Run r) {
        try {
            Files.write(new File("build/fuzz-progress.txt").toPath(), String.format(Locale.ROOT, "%s %.1fs %s%n",
                    r.id(), r.seconds, r.failure != null ? (r.hung ? "HUNG" : "THREW") : r.flags.size() + " checks flagged")
                    .getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String stack(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        String[] lines = w.toString().split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(14, lines.length); i++) {
            b.append(i == 0 ? "" : "\n      ").append(lines[i].trim());
        }
        return b.toString();
    }

    private static void dump(Run r) {
        if (r.trace == null) {
            return;
        }
        try {
            Files.createDirectories(OUT.toPath());
            Files.write(new File(OUT, "fuzz-" + r.id() + ".actrace").toPath(), r.trace);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** True for CI's run: the default seeds and ticks, where the {@link Known} caps hold. */
    static boolean ciRun() {
        return System.getProperty("fuzz.seed") == null && Integer.getInteger("fuzz.seeds", 24) == CI_SEEDS
                && Long.getLong("fuzz.offset", 0L) == 0L && System.getProperty("fuzz.ticks") == null;
    }

    /** The conditions of the run in the 3 s up to {@code at} (stream nanos): the frame rate, stalls, lag spikes. */
    static String during(Run r, long at) {
        StringBuilder b = new StringBuilder();
        for (long[] c : r.conditions) {
            if (c[0] <= at && c[1] >= at - 3_000_000_000L) {
                b.append(b.length() == 0 ? "" : ", ");
                if (c[2] == PacketFuzzer.C_FPS) {
                    b.append(c[3]).append(" fps");
                } else {
                    b.append(PacketFuzzer.CONDITIONS[(int) c[2]]).append(' ').append(c[3]).append(" ms ")
                            .append(String.format(Locale.ROOT, "%.1f s before", (at - c[0]) / 1e9));
                }
            }
        }
        return b.length() == 0 ? "-" : b.toString();
    }

    /** Known false positives (not failed), listed under the vanilla report. */
    /**
     * The checks the plugin does not register yet for a 1.9+ client, as a table for #261: per check, the seeds it
     * flagged and the versions. These run on the version streams (and must not throw), but do not count.
     */
    private static synchronized void unregisteredTable(List<Run> runs) {
        TreeMap<String, TreeMap<String, Integer>> byCheck = new TreeMap<>();
        int via = 0;
        for (Run r : runs) {
            if (r.client.via()) {
                via++;
            }
            for (String id : r.unregistered.keySet()) {
                byCheck.computeIfAbsent(id, k -> new TreeMap<>()).merge(r.client.name, 1, Integer::sum);
            }
        }
        if (via == 0) {
            return;
        }
        StringBuilder b = new StringBuilder("Not registered for 1.9+ yet (#261; not failed): seeds flagged of ")
                .append(via).append(" 1.9+ seeds\n\n");
        if (byCheck.isEmpty()) {
            b.append("none\n");
        } else {
            b.append("| check | seeds | by version |\n|---|---|---|\n");
            byCheck.forEach((id, v) -> b.append("| ").append(id).append(" | ")
                    .append(v.values().stream().mapToInt(Integer::intValue).sum()).append(" | ").append(v)
                    .append(" |\n"));
        }
        b.append('\n');
        System.out.print(b);
        try {
            Files.write(REPORT.toPath(), b.toString().getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static synchronized void note(List<String> known, Map<String, Integer> seeds,
                                          Map<String, Known> knownChecks) {
        if (known.isEmpty()) {
            return;
        }
        StringBuilder b = new StringBuilder("Known false positives (not failed; seeds flagged / allowed on CI's run): ");
        seeds.forEach((k, v) -> b.append(k).append(' ').append(v).append('/').append(knownChecks.get(k).maxSeeds)
                .append("  "));
        b.append('\n');
        for (String k : known) {
            b.append("\n- ").append(k);
        }
        b.append("\n\n");
        System.out.print(b);
        try {
            Files.write(REPORT.toPath(), b.toString().getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static synchronized void report(String title, List<Run> runs, int[] total, List<String> problems) {
        StringBuilder b = new StringBuilder();
        b.append("### Packet fuzz: ").append(title).append("\n\n");
        b.append(problems.isEmpty() ? "OK" : problems.size() + " problems").append(", ").append(runs.size())
                .append(" seeds\n\n");
        if (total != null && Arrays.stream(total).sum() > 0) {
            b.append("Packets:");
            for (int i = 0; i < total.length; i++) {
                if (total[i] > 0) {
                    b.append(' ').append(PacketFuzzer.KINDS[i]).append(' ').append(total[i]);
                }
            }
            b.append("\n\n");
        }
        // Every check's flags over all seeds; rows only for seeds that threw, were sampled, or (vanilla) flagged.
        TreeMap<String, Integer> all = new TreeMap<>();
        double seconds = 0;
        long rateChanges = 0;
        long lagSpikes = 0;
        for (Run r : runs) {
            r.flags.forEach((k, v) -> all.merge(k, v, Integer::sum));
            seconds += r.seconds;
            rateChanges += r.frameRateChanges;
            lagSpikes += r.serverLagSpikes;
        }
        long packets = total == null ? 0 : Arrays.stream(total).asLongStream().sum();
        if (rateChanges + lagSpikes > 0) {
            b.append(String.format(Locale.ROOT, "Conditions: %d frame-rate changes, %d server lag spikes.\n\n",
                    rateChanges, lagSpikes));
        }
        b.append(String.format(Locale.ROOT, "%.1f s in all (generate, write, read and replay through every check%s). "
                        + "Flags over all seeds: %s\n\n", seconds,
                packets > 0 && seconds > 0 ? String.format(Locale.ROOT, ": %.1f us per packet", seconds * 1e6 / packets)
                        : "", all.isEmpty() ? "-" : all.toString()));
        b.append("| seed | s | flags | memory |\n|---|---|---|---|\n");
        boolean vanilla = title.equals("Vanilla") || title.equals("Versions");
        for (Run r : runs) {
            if (r.failure == null && r.memory.isEmpty() && !(vanilla && !r.flags.isEmpty())) {
                continue;
            }
            StringBuilder mem = new StringBuilder();
            for (long[] m : r.memory) {
                mem.append(mem.length() == 0 ? "" : " ").append(m[0]).append(':').append(m[1]);
            }
            b.append("| ").append(r.id()).append(" | ").append(String.format(Locale.ROOT, "%.1f", r.seconds))
                    .append(" | ").append(r.failure != null ? "THREW " + r.failure : r.flags.isEmpty() ? "-"
                            : r.flags.toString()).append(" | ").append(mem).append(" |\n");
        }
        for (String p : problems) {
            b.append("\n- ").append(p.replace("\n", " "));
        }
        b.append("\n\n");
        System.out.print(b);
        try {
            Files.createDirectories(REPORT.getAbsoluteFile().getParentFile().toPath());
            Files.write(REPORT.toPath(), b.toString().getBytes(StandardCharsets.UTF_8),
                    REPORT.exists() ? new java.nio.file.OpenOption[]{java.nio.file.StandardOpenOption.APPEND}
                            : new java.nio.file.OpenOption[0]);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
