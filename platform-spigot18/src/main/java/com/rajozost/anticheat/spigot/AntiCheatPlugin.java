package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.util.TimeStampMode;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.wall.RayShapes;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.version.ViaSettings;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.spigot.engine.ServerEngines;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/**
 * Plugin entry point: the server-authoritative model (latency, own state, other players as each client sees them,
 * attack geometry), the combat checks built on it, and diagnostics. Checks raise alerts; confirmed ones cancel hits, set back or auto-ban (see Punisher#punish).
 */
public final class AntiCheatPlugin extends JavaPlugin {

    /** First: CheckService below already creates files in the data folder. */
    private final boolean dataFolderMoved = moveOldDataFolder();
    private final CheckService checks = new CheckService(this);
    private final SessionRegistry sessions = new SessionRegistry(checks);
    /** Piston moves from the main thread to the S24s written for them (PredictionA). */
    private final PistonMoveLog pistonMoves = new PistonMoveLog();
    private PacketListenerCommon inbound;
    private PacketListenerCommon outbound;
    private PacketListenerCommon hitHold;
    private MainTick mainTick;
    private WallService walls;
    private Diagnostics diagnostics;
    /** On a modern server only; {@link #diagnostics} has its own. */
    private TraceCommand traces;
    private CheckMenu menu;
    private ReplayService replays;
    private TcpQueueProbe tcpProbe;
    private StatusPingProbe statusProbe;
    private PacketListenerCommon statusListener;
    private VelocityProbe velocityProbe;
    private MarginService margins;
    private TelemetryService telemetry;
    /** The engine for this server, and why there is none: then nothing is loaded and nothing starts. */
    private ServerEngine engine;
    private String refusal;
    private UploadService upload;
    private ReportService reports;

    /**
     * PacketEvents is shaded and relocated into this jar: our own instance (handlers named after this plugin), loaded
     * here and started in {@link #onEnable()}, with the standalone plugin's settings. Another plugin's PacketEvents,
     * shaded or standalone, is a separate instance in a separate class loader.
     *
     * <p>A refused server is left alone: {@code load()} puts a handler on the server's own channel, which only a
     * started PacketEvents takes off again. Left there by a disabled plugin, it failed every new connection.
     */
    @Override
    public void onLoad() {
        PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this));
        refusal = pickEngine();
        if (refusal != null) {
            return;
        }
        PacketEvents.getAPI().getSettings()
                .debug(false)
                .checkForUpdates(false)
                .timeStampMode(TimeStampMode.MILLIS)
                // A packet is written again only when a listener changed it (markForReEncode). With true, every
                // packet a listener read through a wrapper (every flying, entity move, transaction, ...) was encoded
                // a second time on the network thread with the same bytes.
                .reEncodeByDefault(false);
        PacketEvents.getAPI().load();
    }

    /** The plugin's name and data folder before it was named Cryon. */
    static final String OLD_NAME = "AntiCheat189";

    /**
     * First start after the rename: {@code plugins/AntiCheat189} (config, traces, history, ...) becomes
     * {@code plugins/Cryon}. Runs as the first field initializer, before anything touches the folder. Kept as it
     * is when both exist.
     */
    private boolean moveOldDataFolder() {
        File old = new File(getDataFolder().getParentFile(), OLD_NAME);
        if (!old.isDirectory()) {
            return false;
        }
        if (getDataFolder().exists()) {
            getLogger().warning("Both plugins/" + OLD_NAME + " and plugins/" + getDataFolder().getName()
                    + " exist: using plugins/" + getDataFolder().getName() + ". Move what you still need from the old"
                    + " folder, then delete it.");
            return false;
        }
        try {
            java.nio.file.Files.move(old.toPath(), getDataFolder().toPath());
            getLogger().info("Moved plugins/" + OLD_NAME + " to plugins/" + getDataFolder().getName()
                    + " (the plugin is now named Cryon).");
            return true;
        } catch (java.io.IOException e) {
            getLogger().severe("Could not move plugins/" + OLD_NAME + " to plugins/" + getDataFolder().getName()
                    + ": " + e + ". Move it by hand while the server is stopped.");
            return false;
        }
    }

    /** Picks {@link #engine}, or returns why this plugin must not run here. */
    private String pickEngine() {
        if (getServer().getPluginManager().getPlugin(OLD_NAME) != null) {
            // The old jar under its old name would check every player a second time.
            return "The old " + OLD_NAME + " jar is still in plugins/. Delete it and restart. Disabled.";
        }
        String server = getServer().getBukkitVersion();
        int protocol = serverProtocol();
        engine = ServerEngines.select(protocol, release(server), Boolean.getBoolean(ServerEngines.MODERN_FLAG));
        if (engine != null) {
            return null;
        }
        // On a server no engine knows the checks would judge every player against the wrong server's rules.
        return "This build of Cryon runs only on a 1.8.8 server (PaperSpigot 1.8.8); this server is "
                + server + ". Modern servers are being built (docs/design/multi-server-version.md)"
                + (ServerEngines.modern(protocol) ? "; -D" + ServerEngines.MODERN_FLAG + "=true starts the"
                + " experimental engine, which only flags and runs " + CheckRegistry.MODERN_CHECKS : "")
                + ". Disabled.";
    }

    @Override
    public void onEnable() {
        getLogger().info("Build: " + getDescription().getVersion());
        if (refusal != null) {
            getLogger().severe(refusal);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("Server engine: " + engine.describe());
        sessions.engine(engine);
        // Before the first listener and channel: injects into the server's connections (also those already online).
        PacketEvents.getAPI().init();
        if (!engine.fullPlatform()) {
            enableModern();
            return;
        }
        warnUnknownVersions();
        Plugin via = getServer().getPluginManager().getPlugin("ViaVersion");
        boolean tickEnd = viaTickEnd(via);
        sessions.viaTickEnd(tickEnd);
        float attackSpeed = viaAttackSpeed(via);
        sessions.viaAttackSpeed(attackSpeed);
        int viaSettings = ViaConfig.read(via);
        sessions.viaSettings(viaSettings);
        checks.registry().viaBlocks(viaBlocks(via));
        if (via != null) {
            getLogger().info(tickEnd
                    ? "Client versions: this server's ViaVersion ends every 1.21.2+ client tick with a flying packet:"
                    + " Timer judges those clients."
                    : "Client versions: this server's ViaVersion (before 5.13) skips idle ticks of 1.21.2+ clients,"
                    + " as of 1.9-1.21.1: no Timer for them. Update ViaVersion to 5.13 or newer.");
            getLogger().info(attackSpeed > 0.0F
                    ? "Client versions: this server's ViaVersion gives 1.9+ clients attack speed " + attackSpeed
                    + ": KeepSprint judges their charged hits."
                    : "Client versions: this server's ViaVersion gives 1.9+ clients no attack speed (minimize-cooldown"
                    + " off): KeepSprint judges only their hits 5 ticks after the last swing.");
            getLogger().info("Client versions: ViaVersion's options the checks follow: "
                    + ViaSettings.differences(viaSettings) + "; the keys of 1.21.2+ clients are read before"
                    + " ViaVersion drops them.");
        }
        checks.load();
        checks.history().start();
        checks.startServices();
        // The plugin's work every tick, in one task and a fixed order (transactions, drains, replay blocks).
        mainTick = new MainTick(this, drainThreads());
        // Before the packet listeners, so every new session gets its replay buffer.
        replays = new ReplayService(this, sessions, checks, new File(getDataFolder(), "replays"));
        replays.start(mainTick);
        checks.alts().start(sessions);
        // Each client's own version, also behind a proxy with ViaVersion on it; before the first session.
        VersionGate versionGate = new VersionGate(this, sessions);
        ClientVersions versions = new ClientVersions(this, checks, versionGate);
        sessions.onCreate(versions::onCreate);
        // 1.21.2+ keys, before this server's ViaVersion cancels them (none behind a proxy-side ViaVersion).
        sessions.onCreate(session -> ViaInputTap.install(session, getLogger()));
        InboundBridge inboundBridge = new InboundBridge(sessions, checks, mainTick.failures());
        inboundBridge.setVersions(versions);
        inbound = PacketEvents.getAPI().getEventManager()
                .registerListener(inboundBridge, PacketListenerPriority.LOWEST);
        // Last, so every other plugin has seen an attack before it is held for its verdict.
        hitHold = PacketEvents.getAPI().getEventManager()
                .registerListener(new HitHoldBridge(sessions, checks), PacketListenerPriority.MONITOR);
        outbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new OutboundBridge(sessions,
                                new EspShield(sessions, () -> checks.settings().shield(), getLogger()),
                                pistonMoves, mainTick.failures()),
                        PacketListenerPriority.MONITOR);

        // One transaction per tick at the start of the tick (the scheduler runs before world and tracker updates).
        WorldCopies copies = new WorldCopies(sessions.engine());
        mainTick.add(Perf.Part.PINGS, new Pinger(sessions, checks, copies));
        // WallA, PredictionA and the motion checks read blocks: drained once per tick while the main thread waits.
        walls = new WallService(this, sessions, checks.registry().obstacles(), checks.settings()::validateHits,
                checks.settings()::setbackRules,
                checks.rules()::punishments, mainTick.pool(), mainTick.failures(), pistonMoves, copies);
        walls.viaLinks(viaLinks(via));
        walls.start(mainTick);
        getLogger().info("Main-thread drains: " + (walls.drainThreads() == 0 ? "main thread only"
                : "main thread + " + walls.drainThreads() + " worker threads"));
        velocityProbe = new VelocityProbe(this, sessions, checks);
        velocityProbe.start();
        tcpProbe = new TcpQueueProbe(this, sessions, checks);
        tcpProbe.start();
        versions.logSetup();
        statusProbe = new StatusPingProbe(this, sessions, checks);
        statusProbe.start();
        if (statusProbe.active()) {
            statusListener = PacketEvents.getAPI().getEventManager()
                    .registerListener(statusProbe, PacketListenerPriority.MONITOR);
            inboundBridge.setStatusProbe(statusProbe);
        }

        getServer().getPluginManager().registerEvents(new ItemUseFix(checks, sessions), this);
        getServer().getPluginManager().registerEvents(new FishHooks(sessions), this);
        FishBaitService fishBaits = new FishBaitService(this, sessions, checks);
        getServer().getPluginManager().registerEvents(fishBaits, this);
        getServer().getPluginManager().registerEvents(versionGate, this);

        File traceDir = new File(getDataFolder(), "traces");
        menu = new CheckMenu(this, checks);
        menu.start();
        getDataFolder().mkdirs();
        margins = new MarginService(this, sessions, checks, new File(getDataFolder(), "margins.properties"));
        margins.start();
        diagnostics = new Diagnostics(this, sessions, checks, menu, traceDir, replays, margins);
        diagnostics.net().setTcpProbe(tcpProbe);
        diagnostics.probes().setDecoys(fishBaits, velocityProbe);
        diagnostics.net().setStatusProbe(statusProbe);
        // Telemetry (A3) counts every session from the first join; the uploader (A2) sends finished files to GitHub.
        if (getConfig().getBoolean("telemetry.enabled", true)) {
            telemetry = new TelemetryService(this, sessions, new File(getDataFolder(), "telemetry"));
            telemetry.configure(getConfig().getInt("telemetry.keep-days", 90));
            telemetry.start();
            checks.setTelemetry(telemetry);
            margins.setTelemetry(telemetry);
        }
        upload = new UploadService(this, getDataFolder(), diagnostics.traces(), replays, telemetry);
        upload.start();
        diagnostics.telemetry().services(telemetry, upload);
        // /cryon report: testers send the last minutes of their own trace (pseudonymized).
        reports = new ReportService(this, sessions, checks.pseudonymKey(), new File(getDataFolder(), "reports"));
        checks.setReports(reports);
        reports.start();
        // /cryon (alias /ac): staff commands, and report for testers.
        PluginCommand cryon = getCommand("cryon");
        if (cryon != null) {
            CryonCommand router = new CryonCommand(diagnostics, reports);
            cryon.setExecutor(router);
            cryon.setTabCompleter(router);
        }
        startApi();
        mainTick.start();
        StringBuilder active = new StringBuilder();
        StringBuilder off = new StringBuilder();
        for (Check check : Check.values()) {
            StringBuilder rulesOff = new StringBuilder();
            for (CheckType rule : check.rules()) {
                if (!checks.rules().config().get(rule).enabled) {
                    rulesOff.append(rulesOff.length() == 0 ? "" : " ").append(Check.rule(rule));
                }
            }
            StringBuilder to = checks.rules().enabled(check) ? active : off;
            to.append(to.length() == 0 ? "" : ", ").append(check.label());
            if (to == active && rulesOff.length() > 0) {
                to.append(" (without ").append(rulesOff).append(')');
            }
        }
        getLogger().info("Checks active: " + active + ". Off: " + (off.length() == 0 ? "none" : off.toString()) + ". "
                + "Auto-ban: " + checks.settings().autoBan() + ", cancel hits: " + checks.settings().cancelHits() + ", setback: "
                + checks.settings().setback() + ", timer drop: " + checks.settings().timerDrop() + ", velocity probe: "
                + checks.settings().velocityProbe() + ", auto-replay: " + checks.settings().replayEnabled()
                + ". Anti-ESP: " + checks.settings().shield() + ". Sword block fix: " + checks.settings().swordBlockFix() + ", item use fix: "
                + checks.settings().itemUseFix() + ".");
    }

    /** What other plugins use ({@code com.rajozost.anticheat.api}). */
    private void startApi() {
        mainTick.add(Perf.Part.OTHER, checks.apiEvents()::drain);
        ApiService.register(this, sessions);
    }

    /**
     * A server whose engine does not run the whole plugin yet ({@link ServerEngine#fullPlatform()}): the modern packet
     * bridges, one ping per tick, the checks of {@code CheckRegistry.attachModern} with their alerts, log and history, and
     * traces ({@link ModernCommand}); no probe, bait, anti-ESP or menu.
     */
    private void enableModern() {
        checks.load();
        checks.history().start();
        checks.startServices();
        sessions.engine().start();
        // CLIENT_TICK_END is read as the client sent it (ModernInboundBridge); a server before 1.21.2 does not have it, and
        // ViaVersion drops a newer client's.
        sessions.viaTickEnd(Protocols.sendsTickEnd(sessions.engine().protocol()));
        for (Player p : getServer().getOnlinePlayers()) {
            sessions.alreadyOnline(p.getUniqueId());
        }
        mainTick = new MainTick(this, 0);
        traces = new TraceCommand(this, sessions, new File(getDataFolder(), "traces"));
        sessions.onCreate(traces::startArmedTrace);
        sessions.onRemove(traces::closeTrace);
        PluginCommand cryon = getCommand("cryon");
        if (cryon != null) {
            ModernCommand command = new ModernCommand(this, sessions, traces);
            cryon.setExecutor(command);
            cryon.setTabCompleter(command);
        }
        inbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new ModernInboundBridge(sessions, sessions.engine().protocol()),
                        PacketListenerPriority.LOWEST);
        outbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new ModernOutboundBridge(sessions, sessions.engine().protocol()),
                        PacketListenerPriority.MONITOR);
        mainTick.add(Perf.Part.PINGS, new Pinger(sessions, checks, new WorldCopies(sessions.engine())));
        if (sessions.engine().blocks() != null) {
            new BlockService(this, sessions).start(mainTick);
        }
        startApi();
        mainTick.start();
        // What the engine is judged by: did the client answer every ping and teleport, and nothing else?
        sessions.onRemove(s -> {
            LatencyTracker latency = s.context().latency();
            CombatChecks combat = s.check(CombatChecks.class);
            getLogger().info("Session of " + s.context().name() + " closed: client protocol " + s.context().protocol() + ", "
                    + latency.ackedSequence() + " of " + latency.sentSequence() + " pings answered, median "
                    + latency.medianRttNanos() / 1000 + " us, " + latency.anomalyCount() + " anomalies, "
                    + s.context().packetAnswers() + " teleports and rotations answered, "
                    + s.context().unansweredTeleports()
                    + " not, " + s.context().unknownTeleportConfirms() + " unknown, "
                    + (combat == null ? 0 : combat.evaluatedAttacks()) + " hits judged");
        });
        getLogger().warning("Experimental: on this server Cryon runs only " + CheckRegistry.MODERN_CHECKS
                + ", and only flags. Use a 1.8.8 server for the whole anticheat.");
    }

    /** {@code 1.21.11} from {@code 1.21.11-R0.1-SNAPSHOT}. */
    static String release(String bukkitVersion) {
        int dash = bukkitVersion.indexOf('-');
        return dash < 0 ? bukkitVersion : bukkitVersion.substring(0, dash);
    }

    /**
     * ViaVersion 5.13+ (its {@code MovementTracker.endClientTick}, added with the change) turns each 1.21.2+ client's
     * {@code CLIENT_TICK_END} into a flying packet on a 1.8 server when the tick sent none, so a flying packet ends
     * every tick of those clients as for 1.8. Older versions skip idle ticks as for 1.9-1.21.1.
     */
    static boolean viaTickEnd(Plugin via) {
        if (via == null) {
            return false;
        }
        try {
            Class.forName("com.viaversion.viaversion.protocols.v1_8to1_9.storage.MovementTracker", false,
                    via.getClass().getClassLoader()).getMethod("endClientTick");
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /**
     * Which blocks ViaVersion joins to their neighbours for 1.13+ clients ({@code serverside-blockconnections}, on by
     * default, and {@code reduce-blockstorage-memory}, off by default), read as ViaVersion reads them at its start:
     * {@link RayShapes#LINKS_NONE} without ViaVersion or its API.
     */
    static int viaLinks(Plugin via) {
        if (via == null) {
            return RayShapes.LINKS_NONE;
        }
        try {
            ClassLoader loader = via.getClass().getClassLoader();
            Object config = Class.forName("com.viaversion.viaversion.api.Via", true, loader).getMethod("getConfig")
                    .invoke(null);
            Class<?> type = Class.forName("com.viaversion.viaversion.api.configuration.ViaVersionConfig", false, loader);
            if (!(boolean) type.getMethod("isServersideBlockConnections").invoke(config)
                    || !"packet".equalsIgnoreCase((String) type.getMethod("getBlockConnectionMethod").invoke(config))) {
                return RayShapes.LINKS_NONE;
            }
            return (boolean) type.getMethod("isReduceBlockStorageMemory").invoke(config) ? RayShapes.LINKS_DOORS
                    : RayShapes.LINKS_ALL;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return RayShapes.LINKS_NONE;
        }
    }

    /**
     * What this server's ViaVersion does to the blocks of 1.13+ clients ({@link ViaBlockSettings}: from the
     * configuration it has loaded, 0 if that cannot be read). Read once at enable.
     */
    static int viaBlocks(Plugin via) {
        return via == null ? 0 : ViaBlockSettings.read(via.getClass().getClassLoader());
    }

    /**
     * The attack speed ViaVersion on this server writes into every own {@code S20} of a 1.9+ client
     * ({@code EntityPacketRewriter1_9}): 20 from 5.1 on, where the option is gone; before, 15.9 with
     * {@code minimize-cooldown: true} and none with false. 0 when not known: the client then keeps the default 4 as far
     * as KeepSprint knows ({@code AttackCharge}), which only judges fewer hits.
     */
    static float viaAttackSpeed(Plugin via) {
        if (via == null) {
            return 0.0F;
        }
        try {
            Object config = Class.forName("com.viaversion.viaversion.api.Via", true, via.getClass().getClassLoader())
                    .getMethod("getConfig").invoke(null);
            java.lang.reflect.Method minimize;
            try {
                minimize = config.getClass().getMethod("isMinimizeCooldown");
            } catch (NoSuchMethodException gone) {
                return 20.0F;
            }
            return Boolean.TRUE.equals(minimize.invoke(config)) ? 15.9F : 0.0F;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return 0.0F;
        }
    }

    /**
     * Behind BungeeCord or Velocity with ViaVersion on the proxy, every client reaches this server as protocol 47 and
     * its version is known only when the proxy names it ({@link ClientVersions}); Via on this server knows it at login.
     */
    private void warnUnknownVersions() {
        boolean proxied;
        try {
            proxied = getServer().spigot().getConfig().getBoolean("settings.bungeecord", false);
        } catch (RuntimeException | LinkageError e) {
            proxied = false;
        }
        if (proxied && getServer().getPluginManager().getPlugin("ViaVersion") == null) {
            getLogger().warning("bungeecord: true in spigot.yml and no ViaVersion on this server. If ViaVersion or"
                    + " ViaRewind runs on the proxy, every client looks like 1.8.9 here until the proxy names its version"
                    + " (see the Client versions line). ViaVersion (and ViaRewind) on this server knows it at login"
                    + " (docs/NETWORK.md).");
        }
    }

    /** {@code drain-threads} in config.yml: {@code auto}, or a number of workers (0: main thread only), at most 16. */
    private int drainThreads() {
        String v = getConfig().getString("drain-threads", "auto").trim();
        if ("auto".equalsIgnoreCase(v)) {
            return com.rajozost.anticheat.core.perf.ParallelDrain.autoThreads(Runtime.getRuntime().availableProcessors());
        }
        try {
            return Math.max(0, Math.min(16, Integer.parseInt(v)));
        } catch (NumberFormatException e) {
            getLogger().warning("drain-threads: '" + v + "' is not auto or a number; using auto");
            return com.rajozost.anticheat.core.perf.ParallelDrain.autoThreads(Runtime.getRuntime().availableProcessors());
        }
    }

    /**
     * The server's protocol as PacketEvents reads it from the server version (which needs no {@code load()}), or -1 if
     * it cannot tell (a server newer than this PacketEvents).
     */
    private static int serverProtocol() {
        try {
            return PacketEvents.getAPI().getServerManager().getVersion().getProtocolVersion();
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }

    @Override
    public void onDisable() {
        if (refusal != null) {
            return;
        }
        if (mainTick != null) {
            mainTick.stop();
        }
        if (walls != null) {
            walls.stop();
        }
        if (tcpProbe != null) {
            tcpProbe.stop();
        }
        if (statusListener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(statusListener);
        }
        if (statusProbe != null) {
            statusProbe.stop();
        }
        if (velocityProbe != null) {
            velocityProbe.stop();
        }
        if (inbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(inbound);
        }
        if (outbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(outbound);
        }
        if (hitHold != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(hitHold);
        }
        if (menu != null) {
            menu.stop();
        }
        if (margins != null) {
            margins.stop();
        }
        if (upload != null) {
            upload.stop();
        }
        if (reports != null) {
            checks.setReports(null);
            reports.stop();
        }
        if (telemetry != null) {
            checks.setTelemetry(null);
            telemetry.stop();
        }
        if (diagnostics != null) {
            diagnostics.closeAll();
        }
        if (traces != null) {
            traces.closeAll();
        }
        if (replays != null) {
            replays.stop();
        }
        if (diagnostics != null) {
            // Sessions still online keep their combat counters (the history thread writes them on close).
            for (Session session : sessions.all()) {
                diagnostics.profiles().keep(session);
            }
        }
        for (Session session : sessions.all()) {
            ViaInputTap.remove(session);
        }
        sessions.clear();
        checks.close();
        checks.history().close();
        terminatePacketEvents();
    }

    /** Last: removes our handlers from every channel and the server's, and stops PacketEvents' own tasks. */
    private void terminatePacketEvents() {
        if (PacketEvents.getAPI() != null) {
            PacketEvents.getAPI().terminate();
        }
    }
}
