package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Exemptions;
import com.rajozost.anticheat.core.check.RuleSource;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * One connection: its PacketEvents user, its core context and the sink that receives its packets. The sink and the
 * context are only touched on the connection's network thread; fields used from other threads are atomic/volatile.
 */
public final class Session {

    private final User user;
    /** What sets this server apart from a 1.8 one. */
    private final ServerEngine engine;
    private final PlayerContext context;
    final SessionRecorders recorders;
    final OwnPackets packets;
    final SetbackState setback = new SetbackState(this);
    final SessionPenalties penalties = new SessionPenalties();
    // The client's version; set at login, and once more when a proxy names the real one (network thread).
    private volatile boolean nativeClient;
    private volatile boolean fullChecks;
    private final boolean viaHere;
    /** Attacks and the packets after them, held until the tick's flying packet (network thread only). */
    private final HitHold hitHold = new HitHold();
    /** The attack the inbound bridge just passed to the checks, for the hold to pick up; -1 if none. */
    private long attackToHold = -1;
    /** The player's usual ping in ms from earlier sessions (lag alerts), -1 until known. */
    private volatile long normalPingMillis = -1L;
    private volatile AdaptiveStrictness strictness;
    /** The checks another plugin turned off for a moment; set by {@code CheckRegistry.attach}, before anyone sees the session. */
    volatile Exemptions exemptions;
    /** The latest client settings ({@code C15}) for alt linking: locale, then view, chat and skin packed; null until sent. */
    private volatile String settingsLocale;
    private volatile int settingsPacked = -1;
    private volatile long priorHeals;
    private volatile long priorReflexHeals;
    /** Until when the server last saw no non-player entity near the eye ({@link PlayerObstacles}). */
    private volatile long entitiesClearUntil = Long.MIN_VALUE;
    /** Hotbar slot from the client's last C09 or the server's last S09, or -1 before either (network thread). */
    private volatile int heldSlot = -1;
    /** CrasherB: the window of the server's last S2D and its container's slots, until a close (network thread). */
    private int openWindowId = -1;
    private int openWindowSlots;
    /** When the player was last seen in bed (main thread), see {@link #markBed}. */
    private long bedNanos = Long.MIN_VALUE;
    /** The player's fishing hook from the last PlayerFishEvent FISHING, or null (main thread writes, network reads). */
    private volatile org.bukkit.entity.Entity fishHook;
    /** When the server last let the player fly (main thread), see {@link #markFlight}. */
    private volatile long flightNanos = Long.MIN_VALUE;
    /** The check objects of this session by class ({@link #register}); written once at attach, read anywhere. */
    private final ConcurrentHashMap<Class<?>, Object> checks = new ConcurrentHashMap<>(64);
    /** The checks of {@link #checks} the main thread asks for every tick. */
    final DrainedChecks drained = new DrainedChecks();
    private final BlockSync blockSync = new BlockSync();
    /** For a 1.8 client, with {@link OwnBlocks#ON}. */
    private volatile OwnBlocks ownBlocks;
    private final CameraWatch camera = new CameraWatch();
    /** The server's packets to this client that Cryon failed to read. */
    final MissedPackets missed = new MissedPackets();
    private volatile long serverTeleportNanos = WallChecks.NEVER;
    private volatile long serverNewWorldNanos = WallChecks.NEVER;
    private final AtomicLong marks = new AtomicLong();
    private volatile long markDone;
    /** The marks of this connection's network thread, or null (main thread, see {@link SentMarks}). */
    SentMarks.Marks sentMarks;
    /** {@link #queueMark} and {@link #markDone()} for the Phase drain. */
    final PhaseChecks.Marks phaseMarks = new PhaseChecks.Marks() {
        @Override
        public long queue() {
            return queueMark();
        }

        @Override
        public long done() {
            return markDone;
        }
    };
    private ShieldView shieldView;
    private volatile boolean spoofNames;

    /**
     * @param viaTickEnd     ViaVersion on this server ends each 1.21.2+ client tick with a flying packet (5.13+,
     *                       {@code AntiCheatPlugin.viaTickEnd})
     * @param viaSettings    the options of ViaVersion on this server ({@code ViaSettings} bits), or -1 without it
     * @param viaAttackSpeed the attack speed ViaVersion on this server writes into a 1.9+ client's own S20, 0 for none
     *                       ({@code AntiCheatPlugin.viaAttackSpeed})
     * @param engine         the server engine ({@code ServerEngines.select})
     */
    Session(User user, boolean viaTickEnd, int viaSettings, float viaAttackSpeed, ServerEngine engine) {
        this.user = user;
        this.engine = engine;
        this.context = new PlayerContext(user.getUUID(), user.getName());
        this.recorders = new SessionRecorders(user, context);
        this.packets = new OwnPackets(user, engine, context);
        if (engine.protocol() != Protocols.V1_8) {
            // Before everything else, also the client's version: the checks pick their server rules from it.
            context.serverVersion(System.nanoTime(), engine.protocol());
        }
        ClientVersion version = user.getClientVersion();
        // Protocol 47 covers 1.8 - 1.8.9. Other versions join through ViaVersion and behave differently.
        this.nativeClient = version != null && version.getProtocolVersion() == ClientVersion.V_1_8.getProtocolVersion();
        this.protocol = clientProtocol(version, () -> viaProtocol(user));
        this.versionName = version == null ? null
                : protocol == version.getProtocolVersion() ? version.getReleaseName() : Protocols.name(protocol);
        if (protocol != ClientVersion.V_1_8.getProtocolVersion()) {
            // Before any packet: the checks read it (1.7 movement, eye, INTERACT); a trace writes it first.
            context.clientVersion(System.nanoTime(), protocol);
            if (viaTickEnd && Protocols.sendsTickEnd(protocol)) {
                context.clientTickEnd(System.nanoTime());
            }
            if (viaSettings >= 0) {
                context.clientViaSettings(System.nanoTime(), viaSettings);
            }
            if (viaAttackSpeed > 0.0F && Protocols.newerThan18(protocol)) {
                context.serverViaAttackSpeed(System.nanoTime(), viaAttackSpeed);
            }
        }
        // OutboundBridge reports the server's echoes of the own flag byte (S1C index 0) from the first packet on.
        context.serverSelfFlags(System.nanoTime(), -1);
        this.fullChecks = nativeClient || context.legacyClient();
        this.blocks = BlockFeed.of(engine, context);
        this.viaHere = Protocols.newerThan18(protocol);
        // The join may have gone out before the session began (InboundBridge.followJoin).
        newOwnWorld(false);
    }

    /**
     * The client's protocol number. PacketEvents names a release newer than the newest it knows as that one
     * ({@code ClientVersion.getById}); ViaVersion on this server knows the client's own number.
     */
    static int clientProtocol(ClientVersion version, IntSupplier via) {
        if (version == null) {
            return -1;
        }
        int known = version.getProtocolVersion();
        return version == ClientVersion.getLatest() ? Math.max(known, via.getAsInt()) : known;
    }

    /** ViaVersion's number for the client, or -1 without ViaVersion on this server. */
    private static int viaProtocol(User user) {
        try {
            return ViaVersionUtil.isAvailable() ? ViaVersionUtil.getProtocolVersion(user) : -1;
        } catch (RuntimeException | LinkageError e) {
            return -1; // not in the pipeline (yet), or a ViaVersion PacketEvents cannot read: its own word stands
        }
    }

    private boolean startedLate;
    /** Modern servers: which blocks the client sees, or null if they are not followed. */
    private final BlockFeed blocks;

    BlockFeed blocks() {
        return blocks;
    }

    /** The player was online before this session began: what the server told the client until then is unknown. */
    boolean startedLate() {
        return startedLate;
    }

    void startedLate(boolean late) {
        startedLate = late;
        if (blocks != null && !late) {
            blocks.newWorld();
        }
    }

    /** Modern servers: who rides what for this client. Network thread only. */
    private final Riders riders = new Riders();
    /** A modern server's: the client's own scale and reach. Network thread. */
    final OwnAttributes ownAttributes = new OwnAttributes();

    Riders riders() {
        return riders;
    }

    // Position-and-look packets that may have been written for a use-item packet (1.17-1.20.6: the client's own,
    // 1.21+: ViaVersion's): held until the client's next packet tells. What the server writes in between is reported
    // first: it says nothing about the held one, and taken for a tick it made the client a tick too fast.
    // Network thread only.
    private final UseRotations useRotations = new UseRotations();

    /** Network thread: holds a flying packet that may belong to a use-item packet; false if it is passed on. */
    boolean offerUse(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        // A modern client's teleport answer is told by its confirmation and never held.
        int pending = engine.protocol() == Protocols.V1_8 ? context.pendingTeleports() : 0;
        return useRotations.offer(protocol, context.self(), pending, nanos, x, y, z, yaw, pitch, onGround, sink());
    }

    /** Modern servers: the client confirmed a teleport, so its next flying packet is the answer. */
    private boolean confirmed;
    /**
     * Modern servers: the last flying packet was a teleport's answer. A teleport does not change what the client last
     * reported ({@code LocalPlayer.xLast}, {@code yRotLast}), so its tick may send the same position and rotation again.
     */
    private boolean answered;

    /** Network thread: {@code ACCEPT_TELEPORTATION}. */
    void teleportConfirmed() {
        confirmed = true;
    }

    /** Network thread, before a flying packet is passed on or held: whether it answers a teleport. */
    boolean takeConfirmed() {
        boolean answer = confirmed;
        confirmed = false;
        if (answer) {
            answered = true;
        }
        return answer;
    }

    /** Network thread: a flying packet of the client's own tick was passed on. */
    void ticked() {
        answered = false;
    }

    /** Network thread: the held packets were followed by something else. */
    void flushUse() {
        if (useRotations.held() == 0) {
            return;
        }
        if (answered) {
            answered = false;
            useRotations.release(sink());
        } else {
            useRotations.flush(context.self(), sink());
        }
    }

    /**
     * Network thread, before ViaVersion: a 1.21.2+ client's keys ({@link ViaInputTap}). The packets held for a use
     * were followed by this one, so they go first.
     */
    void clientInput(long nanos, int flags) {
        flushUse();
        sink().clientInput(nanos, flags);
    }

    /** The {@link ViaInputTap} in this connection's pipeline, or null. */
    volatile ViaInputTap inputTap;

    /** Network thread: a use-item packet follows the held ones at once: they were written for it. */
    void takeUse() {
        useRotations.take(sink());
    }

    /** The server engine this session runs on. */
    ServerEngine engine() {
        return engine;
    }

    private boolean tickMoved;

    /** Network thread, modern servers: the client's current tick has sent its movement packet. */
    boolean tickMoved() {
        return tickMoved;
    }

    void tickMoved(boolean moved) {
        tickMoved = moved;
    }

    private volatile int protocol;
    private volatile String versionName;
    /** Where the version came from, for {@code /ac info}. */
    private volatile String versionSource = "the login (PacketEvents)";

    /** The protocol the client joined with (47 = 1.8.x), or -1 when unknown. */
    public int protocol() {
        return protocol;
    }

    /** The client's version as text ("1.7.10"), or null when unknown. */
    public String versionName() {
        return versionName;
    }

    String versionSource() {
        return versionSource;
    }

    // ---- Behind a proxy: the version the proxy names after the join (ClientVersions) ---------------------------

    private final VersionHold versionHold = new VersionHold();
    /** VersionGate kicked (or let in and logged) this client: once, whether at the join or when the proxy named it. */
    final AtomicBoolean versionGated = new AtomicBoolean();
    // Network thread only.
    long versionPendingSince;

    /** Network thread, before the first packet: wait for the proxy's word on the version. */
    void holdForVersion() {
        versionHold.hold();
    }

    boolean versionPending() {
        return versionHold.pending();
    }

    boolean versionMisjudged() {
        return versionHold.misjudged();
    }

    /** Any thread (CheckService.onViolation): false if {@code v} must not be judged now ({@link VersionHold}). */
    boolean admit(Violation v) {
        return versionHold.admit(v, System.nanoTime());
    }

    /**
     * Network thread: the version is known. Sets it (a change goes through the sink, so traces record it), leaves the
     * pending state and returns the held violations that may now be judged (never null).
     *
     * @param judged false for a client the server cannot judge (1.9+ behind a proxy-side ViaVersion)
     */
    List<Violation> settleVersion(int protocol, String name, String source, boolean judged) {
        if (protocol != this.protocol) {
            this.protocol = protocol;
            this.versionName = name;
            this.versionSource = source;
            this.nativeClient = protocol == ClientVersion.V_1_8.getProtocolVersion();
            sink().clientVersion(System.nanoTime(), protocol);
            this.fullChecks = judged;
        }
        return versionHold.settle(judged, System.nanoTime());
    }

    /** Where this connection's packets go: its context, behind the recordings that run. */
    ConnectionEvents sink() {
        return recorders.sink();
    }

    public User user() {
        return user;
    }

    /** BlinkG: this socket's rows in the kernel's TCP table, or null when it is not the client's own connection. */
    private volatile String[] tcpKeys;

    String[] tcpKeys() {
        return tcpKeys;
    }

    void setTcpKeys(String[] keys) {
        tcpKeys = keys;
    }

    /** {@code /ac net}: PingSpoofE's verdict on the player's game address at the join, or null. */
    private volatile PeerGuard.Verdict statusPath;

    PeerGuard.Verdict statusPath() {
        return statusPath;
    }

    void setStatusPath(PeerGuard.Verdict verdict) {
        statusPath = verdict;
    }

    /** {@code /ac net}: why kernel TCP data is or is not read for this player (Danish), or null before the first look. */
    private volatile String netPath;

    String netPath() {
        return netPath;
    }

    void setNetPath(String path) {
        netPath = path;
    }

    public PlayerContext context() {
        return context;
    }

    /** True for 1.8.x clients (protocol 47). */
    public boolean nativeClient() {
        return nativeClient;
    }

    /**
     * True for the clients every check is built for: 1.8.x, and 1.7 through ViaRewind (the checks follow 1.7.10 where
     * it differs, {@link PlayerContext#legacyClient}). 1.9+ through ViaVersion get the checks with version branches
     * (CheckRegistry.attach), a client of unknown version only Reach/Hitbox.
     */
    public boolean fullChecks() {
        return fullChecks;
    }

    /** True if this server's ViaVersion translates the client (1.9+ at login), not a proxy's. */
    boolean viaHere() {
        return viaHere;
    }

    HitHold hitHold() {
        return hitHold;
    }

    /** Network thread: the packet now being received is attack {@code serial}, which reached the checks uncancelled. */
    void markAttackToHold(long serial) {
        attackToHold = serial;
    }

    /** Network thread: the serial {@link #markAttackToHold} set for the packet now being received, or -1; clears it. */
    long takeAttackToHold() {
        long serial = attackToHold;
        attackToHold = -1;
        return serial;
    }

    /** This player's adaptive strictness (F9), or null before {@code CheckRegistry.attach}. */
    public AdaptiveStrictness strictness() {
        return strictness;
    }

    void setStrictness(AdaptiveStrictness strictness) {
        this.strictness = strictness;
    }

    long normalPingMillis() {
        return normalPingMillis;
    }

    void setNormalPingMillis(long millis) {
        this.normalPingMillis = millis;
    }

    /** Network thread: the client's settings packet ({@code C15}). */
    void setClientSettings(String locale, int viewDistance, int chat, int skin) {
        settingsPacked = (viewDistance & 0xFF) | (chat & 0xFF) << 8 | (skin & 0xFF) << 16;
        settingsLocale = locale == null ? "" : locale;
    }

    /** Locale from the last settings packet, or null before one. */
    String settingsLocale() {
        return settingsLocale;
    }

    /** View distance (bits 0-7), chat (8-15) and skin parts (16-23) from the last settings packet; -1 before one. */
    int settingsPacked() {
        return settingsPacked;
    }

    /** Any thread: earlier sessions' heals; handed to AutoPotC now or when it is attached. */
    void setLongTermHeals(long heals, long reflex) {
        priorHeals = heals;
        priorReflexHeals = reflex;
        AutoPotChecks pot = check(AutoPotChecks.class);
        if (pot != null) {
            pot.setLongTermHeals(heals, reflex);
        }
    }

    /** Registers AutoPot like {@link #register} and hands it the heals of earlier sessions. */
    AutoPotChecks registerAutoPot(AutoPotChecks checks) {
        register(checks);
        checks.setLongTermHeals(priorHeals, priorReflexHeals);
        return checks;
    }

    long entitiesClearUntil() {
        return entitiesClearUntil;
    }

    void setEntitiesClearUntil(long nanos) {
        this.entitiesClearUntil = nanos;
    }

    int heldSlot() {
        return heldSlot;
    }

    void setHeldSlot(int slot) {
        this.heldSlot = slot;
    }

    /** Network thread: the server opened {@code windowId} with a container of {@code slots} slots (S2D). */
    void setOpenWindow(int windowId, int slots) {
        this.openWindowId = windowId;
        this.openWindowSlots = slots;
    }

    /** Network thread: the window was closed (S2E or C0D). */
    void closeOpenWindow() {
        this.openWindowId = -1;
    }

    /** Network thread: the slots of window {@code windowId} on the server, as {@link CrasherChecks#onWindowClick} wants. */
    int windowSlots(int windowId) {
        if (windowId == 0) {
            return CrasherChecks.PLAYER_WINDOW_SLOTS;
        }
        return windowId == openWindowId ? openWindowSlots : CrasherChecks.ANY_WINDOW;
    }

    /** Main thread: the player was in bed at {@code nanos} (the client puts itself on the bed, not by a move). */
    void markBed(long nanos) {
        bedNanos = nanos;
    }

    long bedNanos() {
        return bedNanos;
    }

    org.bukkit.entity.Entity fishHook() {
        return fishHook;
    }

    void setFishHook(org.bukkit.entity.Entity hook) {
        this.fishHook = hook;
    }

    /** The server allowed flight (or the player was flying) at {@code nanos}; main thread. */
    void markFlight(long nanos) {
        flightNanos = nanos;
    }

    long flightNanos() {
        return flightNanos;
    }

    /**
     * Keeps {@code check} as this session's instance of its class (read with {@link #check}) and adds it to every
     * listener list of the player's context it implements, in the order of these calls.
     */
    <T> T register(T check) {
        keep(check);
        context.addListeners(check);
        return check;
    }

    /** Reach/Hitbox of a 1.9+ client ({@link #modernCombat()}). */
    private volatile CombatChecks modernCombat;

    /** Reach/Hitbox judging this client as 1.9+: attached for one, or waiting for the proxy to name it one. */
    CombatChecks keepModernCombat(CombatChecks checks) {
        modernCombat = checks;
        return checks;
    }

    /** The checks {@code WallService} drains for hits it has to look up in the world, or null. */
    CombatChecks modernCombat() {
        return modernCombat;
    }

    /** Keeps {@code check} without wiring it (fed by the platform itself, or wired through a gate). */
    <T> T keep(T check) {
        checks.put(check.getClass(), check);
        drained.keep(check);
        return check;
    }

    /** This session's instance of a check class, or null when it was not registered (e.g. a Via client). */
    public <T> T check(Class<T> type) {
        return type.cast(checks.get(type));
    }

    /** Every rule of the registered checks, for {@code /ac info}. */
    void eachRule(Consumer<SubCheck> each) {
        for (Object check : checks.values()) {
            if (check instanceof RuleSource) {
                ((RuleSource) check).rules(each);
            }
        }
    }

    /**
     * Whether the blocks and chunks this client is sent are followed ({@link #blockSync}): a registered check judges
     * it against the world. PredictionA does for every version; the wall checks are only registered for 1.8 and older.
     */
    boolean followsBlocks() {
        return check(PredictionChecks.class) != null || check(WallChecks.class) != null;
    }

    /** Network thread: the client starts over with an empty world; {@code all}: and is told all it gets from here on. */
    void newOwnWorld(boolean all) {
        if (OwnBlocks.ON && protocol() == Protocols.V1_8) {
            OwnBlocks own = ownBlocks == null ? new OwnBlocks() : ownBlocks;
            own.blocks.newWorld(context.latency().sentSequence(), all);
            ownBlocks = own;
        }
    }

    /** This client's own blocks, or null where they are not followed that way. */
    PlayerBlocks ownBlocks() {
        OwnBlocks own = ownBlocks;
        return own == null ? null : own.blocks;
    }

    /** {@link #ownBlocks} with what the main thread keeps of them. */
    OwnBlocks ownWorld() {
        return ownBlocks;
    }

    /** What this client was sent about blocks; written on the network thread, read by WallA on the main thread. */
    BlockSync blockSync() {
        return blockSync;
    }

    /** Camera packets this client was sent; network thread only (written by the outbound listener, read by checks). */
    CameraWatch camera() {
        return camera;
    }

    /** Time of the player's last teleport, respawn, join or world change as the server saw it (main thread). */
    long serverTeleportNanos() {
        return serverTeleportNanos;
    }

    void markServerTeleport(long nanos) {
        this.serverTeleportNanos = nanos;
    }

    /**
     * Time of the player's last respawn, join or world change as the server saw it (main thread): the client builds a
     * new world, and the platform reads blocks from the one the player is in now.
     */
    long serverNewWorldNanos() {
        return serverNewWorldNanos;
    }

    void markServerNewWorld(long nanos) {
        this.serverNewWorldNanos = nanos;
        this.serverTeleportNanos = nanos;
    }

    /**
     * Queues the next mark (1, 2, ...) on this connection's network thread. Packets the main thread wrote before are
     * queued there too, so once {@link #markDone()} reaches the mark, the outbound listeners have seen all of them.
     */
    long queueMark() {
        long mark = marks.incrementAndGet();
        ChannelHelper.runInEventLoop(user.getChannel(), () -> markDone = mark);
        return mark;
    }

    /** The last mark that has run on the network thread. */
    long markDone() {
        return markDone;
    }

    /** What this client was sent of the other players, null before {@link EspShield} needs it; network thread only. */
    ShieldView shieldView() {
        return shieldView;
    }

    void shieldView(ShieldView view) {
        this.shieldView = view;
    }

    /**
     * Whether this client gets other players under the shared fake name. Fixed when the connection logs in, so one
     * client never mixes real and fake profile names.
     */
    boolean spoofNames() {
        return spoofNames;
    }

    void setSpoofNames(boolean value) {
        this.spoofNames = value;
    }

}
