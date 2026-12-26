package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.sim.ClientEntityView;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;
import java.util.UUID;

/**
 * Seed-based packet fuzzer (docs/FUZZ.md): one connection of a 1.8.9 client (protocol 47) on a small recorded world,
 * written as {@link ConnectionEvents} in wire order with the server's arrival times. Everything comes from one
 * {@link Random} per seed, so a seed always writes the same stream.
 *
 * <p>{@link Mode#VANILLA}: what an unmodified 1.8.9 client can send. Each client tick follows {@code Minecraft.runTick}
 * ({@code docs/reference/client-1.8.9.md}): the transaction answers of the packets that arrived (P1, P2), the pending
 * hotbar sync ({@code C09}), the clicks ({@code C0A} before {@code C02}, T4; right clicks {@code C02 INTERACT_AT +
 * INTERACT + C08} on an entity, T10; {@code C08} on a block then {@code C0A}; {@code C07} digging with a swing per
 * tick), the flight toggle ({@code C13}), sprint and sneak ({@code C0B}, M3), then the flying packet (M1, M2). The
 * movement is {@link PlayerPhysics}; the mouse turns in whole sensitivity steps (M5); clicks use the mouse-over of the
 * tick start (T3, T6, T9) with the 3.0 entity cut (T1) and the 10-tick miss lock; block breaking takes the client's
 * own dig time; right clicks wait 4 ticks. The server ticks every 50 ms (a transaction at the start of each tick and one
 * after its entity packets, a keep-alive every 40, the other player's moves, now and then a teleport or knockback); ping, jitter, short TCP stalls and frame hitches
 * come from the seed. Keep-alives are answered from the network thread (T10).
 *
 * <p>{@link Mode#CHAOS}: the same client, with protocol-valid noise mixed in: every field any value the 1.8 wire can
 * carry (slots, entity ids, faces, cursor bytes, actions, window ids, NaN and huge coordinates), packets out of order,
 * duplicated or missing, bursts and freezes, and random server packets for a bounded pool of entities. Nothing a
 * check says about it matters; it must not throw and must not grow without bound.
 *
 * <p>The client version ({@link #protocol}): 1.8.9 by default. A 1.7.10 client (ViaRewind, {@code docs/CLIENT-1.7.md})
 * moves by 1.7.10's physics ({@link World#legacy}), picks along its current look from its {@code ySize} eye and sends
 * only {@code INTERACT} on a right click. A 1.9+ client (ViaVersion, {@code docs/CLIENT-1.9.md}) picks with its
 * release's border, eye, look formula and yaw, swings after the attack, has no sword block, sends a flying packet only
 * when it moved past its release's threshold, turned, changed onGround (1.21.2+: or its wall contact) or 20 ticks
 * passed, and with {@link #tickEnd} (ViaVersion 5.13+, 1.21.2+) ends every other tick with a status-only one; from
 * 1.12 it sends no {@code C16} when the inventory opens. The movement follows the release when {@link PlayerPhysics}
 * has its version branch ({@link World#protocol}).
 *
 * <p>On a modern server ({@link #server}, 1.20.5+; 1.20.5+ clients) the stream is what the plugin's modern bridge writes:
 * teleports with ids and their confirmations, the server's rotations (1.21.2+), other players in doubles and 1/4096
 * steps with their pose and scale, this client's reach and scale, a shield in the off hand, drops, blocks that break at
 * once and several clicks in one tick; the tick's end closes a 1.21.2+ client's tick that moved nothing. Its blocks and
 * velocity are not written (the bridge does not read them yet).
 */
final class PacketFuzzer {

    enum Mode { VANILLA, CHAOS }

    /** Packet kinds counted in {@link #counts} (coverage of the requested packet types). */
    static final String[] KINDS = {"C03", "C04", "C05", "C06", "C0F", "C00", "C02 attack", "C02 interact", "C08 block",
            "C08 use", "C07", "C09", "C13", "C0A", "C0B", "C0E", "C0D", "C16", "S08", "S12", "chaos", "keys", "off hand",
            "rotation", "pose/scale/reach", "/tick"};
    static final int K_FLYING = 0;
    static final int K_POS = 1;
    static final int K_LOOK = 2;
    static final int K_POS_LOOK = 3;
    static final int K_TX = 4;
    static final int K_KEEPALIVE = 5;
    static final int K_ATTACK = 6;
    static final int K_INTERACT = 7;
    static final int K_PLACE = 8;
    static final int K_USE = 9;
    static final int K_DIG = 10;
    static final int K_HELD = 11;
    static final int K_ABILITIES = 12;
    static final int K_SWING = 13;
    static final int K_ACTION = 14;
    static final int K_CLICK = 15;
    static final int K_CLOSE = 16;
    static final int K_STATUS = 17;
    static final int K_TELEPORT = 18;
    static final int K_VELOCITY = 19;
    static final int K_CHAOS = 20;
    static final int K_INPUT = 21;
    static final int K_OFFHAND = 22;
    static final int K_ROTATION = 23;
    static final int K_SHAPE = 24;
    static final int K_TICK_COMMAND = 25;

    static final int SELF = 1;
    static final int TARGET = 2;
    private static final long TICK = 50_000_000L;
    private static final long MS = 1_000_000L;
    private static final int STONE = 1 << 4;
    private static final int DIRT_ID = 3;
    private static final int DIRT = DIRT_ID << 4;
    private static final int SWORD = 267;
    private static final int SHIELD = ConnectionEvents.ITEM_MODERN;
    private static final int COBBLE = 4;
    private static final int FLYING = 2;
    private static final int ALLOW = 4;
    /** The recorded world: a stone floor (top at y 64) over x, z in [-R, R), air above up to y 70. */
    private static final int R = 24;
    /** The client turns back towards the spawn beyond this distance. */
    private static final double ROAM = 14.0D;
    private static final int MAX_PLACED = 48;
    private static final double BLOCK_REACH = 4.5D;
    private static final double ENTITY_REACH = 3.0D;

    /** 1.12 (protocol 335): no achievement packet when the inventory opens. */
    private static final int V1_12 = 335;

    private static final int I_WALK = 0;
    private static final int I_FIGHT = 1;
    private static final int I_BUILD = 2;
    private static final int I_DIG = 3;
    private static final int I_BLOCK = 4;
    private static final int I_INVENTORY = 5;
    private static final int I_FLY = 6;

    final long seed;
    final Mode mode;
    final int ticks;
    /** The client's protocol ({@link Protocols}): 47 (1.8.9), 4/5 (1.7, ViaRewind) or a 1.9+ release (ViaVersion). */
    final int protocol;
    /** A 1.21.2+ client whose ticks end with a flying packet (ViaVersion 5.13+ on the server). */
    final boolean tickEnd;
    /**
     * Above 0: ViaVersion runs on a proxy. The server attaches a 1.8 client and hears its version this many nanoseconds
     * after the join, never that its ticks end with a packet, nor its keys.
     */
    final long namedAfter;
    private long nameAt = Long.MAX_VALUE;
    /** The server's protocol: 47 (1.8.8, clients of other versions through a translator) or a modern one (1.20.5+). */
    final int server;
    private final boolean onModern;
    /** Choices of a modern server and its clients only, so the other seeds' streams do not depend on them. */
    private final Random n;
    private final boolean legacy;
    private final boolean modern;
    /** 1.9+ without {@link #tickEnd}: a tick that moved nothing sends nothing. */
    private final boolean skips;
    /** ViaVersion on the proxy ({@code simulate-pt}): it writes a status-only packet for each idle tick ({@link #fill}). */
    private final boolean fills;
    final int[] counts = new int[KINDS.length];

    private final Random r;
    private ConnectionEvents sink;

    // ---- the network: client packets on their way to the server (arrival order = send order, TCP) ----
    private static final int QUEUE = 1 << 12;
    private final long[] upAt = new long[QUEUE];
    private final Object[] upPacket = new Object[QUEUE];
    private int upHead;
    private int upSize;
    private long upLast;
    private long stallUntil;
    // Server packets on their way to the client.
    private final long[] downAt = new long[QUEUE];
    private final int[] downKind = new int[QUEUE];
    private final long[] downA = new long[QUEUE];
    private final double[] downB = new double[QUEUE];
    private final double[] downC = new double[QUEUE];
    private final double[] downD = new double[QUEUE];
    private int downHead;
    private int downSize;
    private long downLast;
    private long downStallUntil;
    private static final int D_TX = 0;
    private static final int D_KEEPALIVE = 1;
    private static final int D_MOVE = 2;
    private static final int D_TELEPORT_ENTITY = 3;
    private static final int D_SPAWN = 4;
    private static final int D_DESTROY = 5;
    private static final int D_POSLOOK = 6;
    private static final int D_VELOCITY = 7;
    private static final int D_NEW_WORLD = 8;
    private static final int D_CHUNKS = 9;
    private static final int D_BLOCK = 10;
    private static final int D_DEATH = 11;
    private static final int D_SLOT = 12;
    private static final int D_CONFIRM = 13;
    private static final int D_TURN = 14;
    private static final int D_FACE = 15;
    private static final int D_ENTITY_TURN = 16;
    private static final int D_POSE = 17;
    private static final int D_SCALE = 18;
    private static final int D_SELF_SCALE = 19;
    private static final int D_RANGE = 20;
    private static final int D_TICK_STATE = 21;
    private static final int D_TICK_STEP = 22;
    private long upBase;
    private long upJitter;
    private long downBase;
    private long downJitter;

    // ---- the server ----
    private long serverNext;
    /** How far the server's tick schedule is behind (a lag spike being caught up), in ns; 0 on time. */
    private long serverBehind;
    /** When the transaction for {@link #postTransaction} goes out, once the tick's entity packets are written. */
    private long afterMoves = Long.MAX_VALUE;
    /** This server's usual time from the start of a tick to the end of its entity packets: 0.2-12 ms. */
    private long trackerDelay;
    /** The server's tick ({@code TickRateManager.nanosecondsPerTick}): {@code /tick rate} changes it. */
    private long serverLength = TICK;
    /** An operator uses {@code /tick} (1.20.3+) all along: rate, freeze, step. Set before {@link #run}. */
    boolean tickCommands;
    private float serverRate = 20.0F;
    private boolean serverFrozen;
    private int serverSteps;
    private final TickTimer tickTimer = new TickTimer();
    /** Seed statistics for the report: frame-rate changes and server lag spikes. */
    int frameRateChanges;
    int serverLagSpikes;
    /** Movement packets whose sprint, sneak or keys the kernel ({@link #core}) had otherwise than the client sent them. */
    int stateErrors;
    String firstStateError;
    /** Those it had an opinion on, of the sprint. */
    int stateKnown;
    /**
     * The network and timing conditions of the run, each {@code {start, end, kind, value}} in stream nanos, for the
     * report on a flag (what was going on when a check fired). Test code: a few hundred entries per seed.
     */
    final java.util.List<long[]> conditions = new java.util.ArrayList<>();
    static final int C_FPS = 0;
    static final int C_HITCH = 1;
    static final int C_UP_STALL = 2;
    static final int C_DOWN_STALL = 3;
    static final int C_SERVER_LAG = 4;
    static final String[] CONDITIONS = {"fps", "frame hitch", "uplink TCP stall", "downlink TCP stall",
            "server lag"};

    private void condition(long start, long end, int kind, long value) {
        conditions.add(new long[]{start, end, kind, value});
    }
    /** Client packets queued and written: a TCP stream drops nothing (checked at the end in vanilla). */
    private long upQueued;
    private long upWritten;
    private int serverTicks;
    private short tx = -1;
    private int keepAliveId;
    /** The other player on the server, in 1/32 block; spawned or not. */
    private int sx;
    private int sy;
    private int sz;
    private boolean targetSpawned;
    /**
     * Deaths, respawns, world changes, chunks sent again and blocks another player changes, set before {@link #run}. Not
     * for 1.21.2-1.21.3, which tick (and sink) in a world without chunks.
     */
    boolean worldEvents;
    /**
     * A slow PC on a bad line, set before {@link #run}: 5 to 20 frames a second, now and then up to 30, and
     * {@link #ROUGH} times as many frames that hang and segments lost either way.
     */
    boolean rough;
    private static final int ROUGH = 8;
    /** Choices of the world events only, so the streams without them stay as they are. */
    private final Random w;
    private boolean serverDead;
    private boolean respawnAsked;
    /** The server tick that sends the chunks of the client's new world, or 0. */
    private int chunksAt;
    private double spawnX;
    private double spawnZ;
    private float spawnYaw;
    /** The slot the server knows: the last one the client sent. */
    private int serverSlot;
    private final java.util.ArrayDeque<int[]> othersBlocks = new java.util.ArrayDeque<>();
    int respawns;
    int deaths;
    int blockChanges;
    /** The same on a modern server, in 1/4096 block. */
    private long nx;
    private long ny;
    private long nz;
    /** A packet of this server tick that the plugin closes with a transaction of its own. */
    private boolean postTransaction;
    private int teleportId;
    private double wantAngle;
    private double wantDistance = 2.2D;

    // ---- the client ----
    private final World world = new World();
    private final PlayerPhysics p = new PlayerPhysics();
    private float yaw;
    private float pitch;
    /**
     * Where the client shows the other player at the end of each tick (x, y, z; null while it has none), if set before
     * {@link #run}.
     */
    java.util.List<double[]> shown;
    /** While the core reads a flying packet: which of {@link #shown} its tick ended with, -1 for one that ended none. */
    int shownAt = -1;
    /** {@code rotationYawHead} at tick start: the yaw sent at the end of the previous tick (T6). */
    private float headYaw;
    private float sentYaw;
    private float sentPitch;
    private double sentX = Double.NaN;
    private double sentY;
    private double sentZ;
    private int sinceSent;
    private boolean sentSprint;
    /** 1.9+: onGround and the wall contact at the last tick's end ({@code lastOnGround}, 1.21.2+ also collision). */
    private boolean sentOnGround;
    private boolean sentCollided;
    /** 1.9+: the pose at the end of the last tick (crouching), which slows this tick's input from 1.14. */
    private boolean crouchedPose;
    /** 1.21.2+ with {@link #tickEnd}: a teleport answer was sent since the last tick end. */
    private boolean teleportAnswered;
    /**
     * Many teleports instead of one in 2 minutes ({@link #teleports}): warps, setbacks to where the client just was, bursts
     * and several places at once, also in the air, through ping, stalls and lag. Its own choices, so the other runs'
     * streams do not change.
     */
    private Random teleports;
    private TeleportAnswer teleportCheat = TeleportAnswer.VANILLA;
    /** Setbacks: the ticks left of a series, and its place. */
    private int setbacks;
    private double setbackX;
    private double setbackY;
    private double setbackZ;
    /** Ticks left of jumping on the spot: every jump passes the same heights, also the one a setback goes to. */
    private int hopping;
    private final double[] pastX = new double[PAST];
    private final double[] pastY = new double[PAST];
    private final double[] pastZ = new double[PAST];
    private int past;
    private static final int PAST = 32;
    /** {@link TeleportAnswer#LATE}: the answer held back, and the ticks until it goes out. */
    private Pk lateAnswer;
    private int lateIn;
    /** {@link TeleportAnswer#SWAPPED}: the answer that waits for the next one. */
    private Pk swapped;
    /** Answers the client changed. */
    int cheated;

    /** What the client does with an S08: vanilla, or one of the ways a cheat handles it. */
    enum TeleportAnswer {
        VANILLA,
        /** Neither moves nor answers (AntiSetback). */
        IGNORED,
        /** Moves, and answers 1-3 ticks later; its transaction answers do not wait. */
        LATE,
        /** Answers twice: one more flying packet. */
        TWICE,
        /** Answers two teleports in the wrong order. */
        SWAPPED,
        /** Answers on the ground. */
        GROUND,
        /** Answers in its own rotation (NoRotate). */
        OWN_ROTATION,
        /** Answers 0.05 blocks beside the place. */
        BESIDE
    }

    /** Turns on the many teleports; the client handles {@code answer} of them as that says (all unless it is VANILLA). */
    PacketFuzzer teleports(TeleportAnswer answer) {
        teleports = new Random(seed * 0x9E3779B97F4A7C15L + 77);
        teleportCheat = answer;
        return this;
    }
    /** The squared move the client reports ({@link Protocols#movementThresholdSquared}). */
    private double moveThreshold = 9.0E-4D;
    private boolean sentSneak;
    /** False from a new world until its chunks came: up to 1.21.1 the player does not tick (hasChunkAt). */
    private boolean chunksHere = true;
    /** Ticks since the client's death, -1 while it lives. */
    private int deadTicks = -1;
    private int respawnClickIn;
    /** Dead without a death screen: the keys stay as they were sent, until the new player sends its own. */
    private boolean deadHoldingKeys;
    /** The world screen let go of the keys: a block being dug is let go at the next tick. */
    private boolean keysUp;
    private float mouseStep;
    /** The other player as the client's release shows it. */
    private boolean cTarget;
    private final ClientEntityView target;
    /** What the server last said of its box, and the box it has: a scale is applied in the entity's own tick. */
    private double cTargetHeight = PlayerPhysics.HEIGHT;
    private float cTargetScale = 1.0F;
    private float cTargetNextScale = 1.0F;
    /** This client's own eye and reach as the server set them. */
    private float selfScale = 1.0F;
    private float selfNextScale = 1.0F;
    private double entityReach = ENTITY_REACH;
    private double blockReach = BLOCK_REACH;
    /** {@code BlockStatePredictionHandler.currentSequenceNr}. */
    private int predictions;
    private int slot;
    private int syncedSlot;
    private int intent = I_WALK;
    private int intentLeft = 40;
    private int forward;
    private int strafe;
    private boolean jumpKey;
    private boolean sneakKey;
    private boolean sprintKey = true;
    private boolean hitStopped;
    /** Ticks left of a W-tap (forward let go). */
    private int wTap;
    private int leftLock;
    private int rightDelay;
    private int nextClick;
    private float clickMean;
    /**
     * The mouse is read once per frame (LWJGL fills its buffer in {@code Display.update}, GLFW in its poll), so a fresh
     * click is handled in the first tick of a frame, never in the ones that catch up behind it.
     */
    private boolean firstOfFrame = true;
    private boolean using;
    /** {@link #using} is the shield in the off hand. */
    private boolean shieldUp;
    private int useLeft;
    private boolean digging;
    private boolean digKey;
    private int digX;
    private int digY;
    private int digZ;
    private float digDamage;
    /** The item {@code clickBlock} started with (currentItemHittingBlock): another one in hand is another target. */
    private int digItem = Integer.MIN_VALUE;
    /** Ticks the crosshair is held away from the dig target (key down), and by how much. */
    private int digAway;
    private float digAwayYaw;
    private float digAwayPitch;
    /** Ticks the crosshair stays on the other player in the middle of a dig. */
    private int digPlayer;
    /** Where on the block the crosshair rests: a hand comes back to another point than it left. */
    private float digAimYaw;
    private float digAimPitch;
    /** A block generator: ticks until the block last dug out is back. */
    private int regrowIn;
    private int regrowX;
    private int regrowY;
    private int regrowZ;
    private int aimedX;
    private int aimedY = Integer.MIN_VALUE;
    private int aimedZ;
    /** Ticks another placed block than the nearest is aimed at. */
    private int digOther;
    private int digOtherIndex;
    /** Choices of the dig model only, so the rest of a seed's stream does not depend on them. */
    private final Random digRandom;
    /** True if this server reads the client's keys before ViaVersion (1.21.2+, ViaInputTap), and the last ones sent. */
    private final boolean keys;
    private int sentKeys;
    /** 1.21.6+: the client says that it sneaks with its keys only, and ViaVersion makes the action for an older server. */
    private final boolean keySneaks;
    /** Until it stops: the sprint of the player before a respawn, whose speed modifier the new one lacks. */
    private boolean sprintsAtWalkSpeed;
    /** ViaVersion's SneakStorage. */
    private boolean viaSneaking;
    private int blockHitDelay;
    private boolean screen;
    private int screenLeft;
    private int clickAction;
    private int nextWindowClick;
    private int windowStep;
    private boolean allowFlying;
    private int flyLeft;
    private float aimNoiseYaw;
    private float aimNoisePitch;
    private final int[] placedX = new int[MAX_PLACED];
    private final int[] placedY = new int[MAX_PLACED];
    private final int[] placedZ = new int[MAX_PLACED];
    private int placed;
    private final Vec3 look = new Vec3();
    private final Aabb box = new Aabb();
    private final Hit hit = new Hit();

    PacketFuzzer(long seed, Mode mode, int ticks, int protocol, boolean tickEnd, boolean fills, long namedAfter,
                 int server) {
        if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
            throw new IllegalArgumentException("only 1.21.2+ clients end their ticks: " + protocol);
        }
        this.seed = seed;
        this.mode = mode;
        this.ticks = ticks;
        this.protocol = protocol;
        this.target = new ClientEntityView(protocol, server, false, seed);
        this.tickEnd = tickEnd;
        this.namedAfter = namedAfter;
        this.server = server;
        this.onModern = server != Protocols.V1_8;
        this.n = new Random(seed * 0xD1B54A32D192ED03L + mode.ordinal());
        this.legacy = Protocols.legacy(protocol);
        this.modern = Protocols.newerThan18(protocol);
        this.skips = Protocols.skipsTicks(protocol, tickEnd);
        if (fills && !skips) {
            throw new IllegalArgumentException("only a client that skips idle ticks gets the filler: " + protocol);
        }
        this.fills = fills;
        this.world.protocol = protocol;
        this.moveThreshold = Protocols.movementThresholdSquared(protocol);
        this.r = new Random(seed * 0x9E3779B97F4A7C15L + mode.ordinal());
        this.w = new Random(seed * 0xD1B54A32D192ED03L ^ mode.ordinal());
        this.digRandom = new Random(~seed * 0x9E3779B97F4A7C15L + mode.ordinal());
        this.keys = tickEnd && namedAfter == 0L && Protocols.playerInputPacketId(protocol) >= 0;
        this.keySneaks = protocol >= Protocols.V1_21_6;
    }

    /** Writes the whole connection to {@code out}. */
    void run(ConnectionEvents out) {
        this.sink = out;
        if (onModern || worldEvents) {
            core = new PlayerContext(UUID.randomUUID(), "bridge");
            this.sink = new ConnectionEventsTee(out, core);
        }
        long t = 1_000_000_000L;
        upBase = (5 + r.nextInt(140)) * MS;
        downBase = (5 + r.nextInt(140)) * MS;
        upJitter = r.nextInt(25) * MS;
        downJitter = r.nextInt(25) * MS;
        int fps = rough ? 5 + r.nextInt(16) : 30 + r.nextInt(211);
        long baseFrame = 1_000_000_000L / fps;
        long frame = baseFrame;
        // M5: sensitivity 20-180 % (0.0-1.0 on the slider is 0-200 %).
        float sens = 0.1F + r.nextFloat() * 0.8F;
        float f = sens * 0.6F + 0.2F;
        mouseStep = f * f * f * 8.0F;
        clickMean = 20.0F / (5.0F + r.nextFloat() * 6.0F);
        allowFlying = r.nextInt(3) == 0;
        trackerDelay = MS / 5L + r.nextInt(12_000) * 1000L;

        join(t);
        // The first frame after the join's S08 arrived (no tick of the player before it).
        long clientStart = t + downBase + downJitter + MS;
        serverNext = t + TICK;
        long frameAt = clientStart;
        // The frame rate changes now and then: another scene, or the window in the background at a low cap (the
        // 1.8.9 slider goes down to 10 fps), for a few seconds, then back.
        long rateUntil = clientStart + (5 + r.nextInt(55)) * 1_000_000_000L;
        boolean rateChanged = false;
        long rateFrom = clientStart;
        int done = 0;
        while (done < ticks) {
            if (mode == Mode.VANILLA && frameAt >= rateUntil) {
                condition(rateFrom, frameAt, C_FPS, 1_000_000_000L / frame);
                rateFrom = frameAt;
                if (rateChanged) {
                    frame = baseFrame;
                    rateUntil = frameAt + (10 + r.nextInt(80)) * 1_000_000_000L;
                } else {
                    frame = 1_000_000_000L / (rough ? 5 + r.nextInt(26)
                            : r.nextBoolean() ? 10 + r.nextInt(21) : 30 + r.nextInt(211));
                    rateUntil = frameAt + (2 + r.nextInt(18)) * 1_000_000_000L;
                }
                rateChanged = !rateChanged;
                frameRateChanges++;
            }
            // Minecraft.runGameLoop: the packets that arrived, then the ticks that are due (Minecraft.Timer: whole
            // 50 ms steps since the start, at most 10 in one frame), then the frame.
            serverUntil(frameAt);
            // Minecraft.runTick (1.20.3+) counts the due ticks before it handles the packets of the frame.
            int dueBefore = tickCommands ? tickTimer.advance(frameAt) : 0;
            processDown(frameAt);
            long behind;
            if (tickCommands) {
                behind = Math.min(10, dueBefore);
            } else {
                behind = (frameAt - clientStart) / TICK + 1 - done;
                if (behind > 10) {
                    // Ticks beyond 10 are dropped, not caught up.
                    clientStart += (behind - 10) * TICK;
                    behind = 10;
                }
            }
            int due = (int) behind;
            for (int k = 0; k < due && done < ticks; k++) {
                tickTimer.tick();
                firstOfFrame = k == 0;
                clientTick(frameAt, done++);
            }
            // A frame now and then takes far longer (a chunk loads, the GC): the ticks behind catch up in one frame.
            if (r.nextInt(rough ? 3000 / ROUGH : 3000) == 0) {
                long hitch = (100 + r.nextInt(400)) * MS;
                condition(frameAt, frameAt + hitch, C_HITCH, hitch / MS);
                frameAt += hitch;
            } else {
                frameAt += frame + (long) (r.nextGaussian() * frame * 0.05D);
            }
        }
        condition(rateFrom, frameAt, C_FPS, 1_000_000_000L / frame);
        serverUntil(tickCommands ? frameAt + 20L * TICK : clientStart + (ticks + 20L) * TICK);
        flushUp(Long.MAX_VALUE);
        if (mode == Mode.VANILLA && upQueued != upWritten) {
            throw new IllegalStateException("uplink lost packets: " + upQueued + " queued, " + upWritten
                    + " written (a TCP stream drops nothing)");
        }
    }

    // =====================================================================================================
    // Join and the server
    // =====================================================================================================

    private void join(long t) {
        if (onModern) {
            sink.serverVersion(t, server);
        }
        if (namedAfter > 0L) {
            nameAt = t + namedAfter;
        } else {
            sink.clientVersion(t, protocol);
        }
        if (tickEnd && namedAfter == 0L) {
            // A fact of the connection, right after the version (Session: ViaVersion 5.13+ ends 1.21.2+ ticks).
            sink.clientTickEnd(t);
        }
        if (keys) {
            sink.clientInput(t, InputKeys.STATE);
        }
        sink.serverJoinGame(t, SELF);
        sink.serverSelfFlags(t, -1);
        sink.serverGameMode(t, ConnectionEvents.GAME_MODE_SURVIVAL);
        if (!onModern) {
            sink.serverHealth(t, 20.0F, 20);
        }
        if (allowFlying) {
            sink.serverAbilities(t, ALLOW, 0.05F, 0.1F);
        }
        // All of the chunks it loads (chunks), as a knockback carries the client past R now and then: a cell of them
        // left out reads as air, so past R + 2 only the blocks are named.
        for (int x = -R - 2 >> 4 << 4; x < ((R + 1 >> 4) + 1) << 4 && !onModern; x++) {
            for (int z = -R - 2 >> 4 << 4; z < ((R + 1 >> 4) + 1) << 4; z++) {
                boolean near = x >= -R - 2 && x < R + 2 && z >= -R - 2 && z < R + 2;
                for (int y = 62; y <= 70; y++) {
                    int state = world.state(x, y, z);
                    if (near || state != 0) {
                        sink.traceBlock(t, x, y, z, state);
                    }
                }
            }
        }
        p.x = 0.5D;
        p.y = 64.0D;
        p.z = 0.5D;
        p.onGround = true;
        if (modern) {
            p.fallDistance = 0.0F;
        }
        if (tickEnd && Protocols.worldLoadTicks(protocol) > 0) {
            loading = r.nextInt(Math.min(200, Protocols.worldLoadTicks(protocol)));
            // The new player has not moved yet, so it is on no ground: a knockback taken while loading meets air control.
            p.onGround = loading == 0;
            if (r.nextBoolean()) {
                // Spawned in the air: the player hangs there until it ticks.
                p.y = 66.0D;
                p.onGround = false;
            }
        }
        yaw = r.nextFloat() * 360.0F - 180.0F;
        pitch = 0.0F;
        headYaw = yaw;
        // The join's S08: answered with a C06 at exactly that position (M4).
        teleport(t, p.x, p.y, p.z, yaw, 0);
        spawnTarget(t);
        if (onModern && n.nextInt(3) == 0) {
            shape(t);
        }
    }

    /** An S08; on a modern server with its id, which the client confirms before it answers. */
    private void teleport(long t, double x, double y, double z, float toYaw, int flags) {
        if (onModern) {
            sink.serverTeleport(t, ++teleportId, x, y, z, 0.0D, 0.0D, 0.0D, toYaw, 0.0F, flags);
        } else {
            sink.serverPlayerPosLook(t, x, y, z, toYaw, 0.0F, flags);
        }
        count(K_TELEPORT);
        down(t, D_POSLOOK, (long) teleportId << 32 | flags, x, y, z, toYaw);
    }

    private void spawnTarget(long t) {
        if (onModern) {
            nx = Math.round((p.x + 2.0D) * 4096.0D) + n.nextInt(4096);
            ny = 64L * 4096L;
            nz = Math.round(p.z * 4096.0D) + n.nextInt(4096);
            sink.serverEntitySpawn(t, TARGET, -1, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D);
            targetSpawned = true;
            postTransaction = true;
            down(t, D_SPAWN, 0, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D, 0);
            return;
        }
        sx = (int) Math.floor((p.x + 2.0D) * 32.0D);
        sy = 64 * 32;
        sz = (int) Math.floor(p.z * 32.0D);
        sink.serverSpawnPlayer(t, TARGET, sx, sy, sz);
        postTransaction = true;
        targetSpawned = true;
        down(t, D_SPAWN, 0, sx, sy, sz, 0);
    }

    /**
     * The server's ticks up to {@code until}, each after the client packets that reached it. Now and then the server
     * itself lags (a long tick: chunk generation, a plugin, the GC): nothing is written for 100-1500 ms while the
     * client's packets keep arriving (the network thread reads them), then Spigot's catch-up runs the missed ticks
     * back to back, 1-5 ms apart, until the schedule is met again.
     */
    private void serverUntil(long until) {
        while (Math.min(serverNext, afterMoves) <= until) {
            if (afterMoves < serverNext) {
                flushUp(afterMoves);
                transaction(afterMoves);
                afterMoves = Long.MAX_VALUE;
                continue;
            }
            long t = serverNext;
            flushUp(t);
            serverTick(t);
            if (postTransaction) {
                // OutboundBridge.schedulePostTransaction: one more once the tick's entity packets are written.
                postTransaction = false;
                afterMoves = t + (serverBehind > 0 ? MS / 2L
                        : Math.min(serverLength / 2L, (long) (trackerDelay * (0.5D + r.nextDouble()))));
            }
            if (mode == Mode.VANILLA && serverBehind == 0 && r.nextInt(6000) == 0) {
                // This tick takes 100-1500 ms instead of 50: the schedule falls behind by the difference.
                long took = (100 + r.nextInt(1400)) * MS;
                serverLagSpikes++;
                condition(t, t + took, C_SERVER_LAG, took / MS);
                serverNext += took;
                serverBehind = took - serverLength;
            } else if (serverBehind > 0) {
                // Catching up: each missed tick runs at once (1-5 ms), until the schedule is met again.
                long took = (1 + r.nextInt(5)) * MS;
                serverNext += took;
                serverBehind = Math.max(0L, serverBehind - (serverLength - took));
            } else {
                serverNext += serverLength;
            }
        }
        flushUp(until);
    }

    private void serverTick(long t) {
        serverTicks++;
        if (t >= nameAt) {
            nameAt = Long.MAX_VALUE;
            sink.clientVersion(t, protocol);
        }
        // The plugin's Pinger: a transaction at the start of every tick.
        transaction(t);
        if (serverTicks % 40 == 0) {
            keepAliveId = r.nextInt();
            sink.serverKeepAlive(t + 1, keepAliveId);
            down(t + 1, D_KEEPALIVE, keepAliveId, 0, 0, 0, 0);
        }
        if (worldEvents) {
            worldTick(t + 2);
        }
        if (targetSpawned && r.nextInt(3000) == 0) {
            // Out of tracking range and back (EntityTracker): destroyed, spawned again later.
            sink.serverDestroyEntities(t + 2, new int[]{TARGET});
            postTransaction = true;
            targetSpawned = false;
            down(t + 2, D_DESTROY, 0, 0, 0, 0, 0);
        } else if (!targetSpawned && r.nextInt(60) == 0 && chunksAt == 0) {
            spawnTarget(t + 2);
        } else if (targetSpawned) {
            moveTarget(t + 2);
        }
        if (mode == Mode.VANILLA && r.nextInt(2500) == 0 && !serverDead && chunksAt == 0) {
            // A plugin's teleport (/spawn, a warp): a few blocks away, absolute.
            double nx = Math.floor(p.x) + 0.5D + r.nextInt(5) - 2;
            double nz = Math.floor(p.z) + 0.5D + r.nextInt(5) - 2;
            if (Math.abs(nx) < ROAM && Math.abs(nz) < ROAM && world.free(nx, 64.0D, nz)) {
                float ny = r.nextFloat() * 360.0F - 180.0F;
                // Vanilla's own on a modern server may leave the rotation to the client (relative, no change).
                boolean keepsLook = onModern && n.nextInt(3) == 0;
                teleport(t + 3, nx, 64.0D, nz, keepsLook ? 0.0F : ny,
                        keepsLook ? PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH : 0);
            }
        }
        if (onModern && mode == Mode.VANILLA) {
            if (n.nextInt(1200) == 0) {
                turnPlayer(t + 3);
            }
            // A plugin that does so all the time, on a third of the seeds.
            if (n.nextInt(seed % 3 == 0 ? 40 : 900) == 0) {
                shape(t + 3);
            }
        }
        if (teleports != null) {
            manyTeleports(t + 3);
        }
        if (mode == Mode.VANILLA && r.nextInt(400) == 0 && !serverDead && chunksAt == 0) {
            // The other player hits us: an S12 (the client takes it as it comes, V1), bracketed by transactions as the
            // plugin's OutboundBridge writes them.
            double a = r.nextDouble() * Math.PI * 2.0D;
            int vx = (int) (Math.sin(a) * 0.4D * 8000.0D);
            int vz = (int) (Math.cos(a) * 0.4D * 8000.0D);
            int vy = p.onGround ? 3200 : (int) (r.nextDouble() * 3000.0D);
            transaction(t + 4);
            if (!onModern) {
                sink.serverEntityVelocity(t + 4, SELF, vx, vy, vz);
            }
            count(K_VELOCITY);
            down(t + 4, D_VELOCITY, 0, vx, vy, vz, 0);
            transaction(t + 4);
        }
        if (mode == Mode.CHAOS && r.nextInt(4) == 0) {
            if (onModern && n.nextInt(3) > 0) {
                chaosModernServer(t + 5);
            } else {
                chaosServer(t + 5);
            }
        }
        if (tickCommands && n.nextInt(150) == 0) {
            tickCommand(t + 5);
        }
    }

    /**
     * {@code /tick rate}, {@code /tick freeze}, {@code /tick unfreeze} or {@code /tick step}, at times two at once. The
     * server's own ticks follow the rate, also while it is frozen.
     */
    private void tickCommand(long t) {
        do {
            int k = n.nextInt(6);
            if (k == 0 && serverFrozen) {
                int steps = 1 + n.nextInt(40);
                serverSteps = steps;
                sink.serverTickSteps(t, steps);
                down(t, D_TICK_STEP, steps, 0, 0, 0, 0);
            } else {
                if (k < 3) {
                    serverFrozen = !serverFrozen;
                    if (serverFrozen) {
                        // ServerTickRateManager.stopStepping.
                        serverSteps = 0;
                        sink.serverTickSteps(t, 0);
                        down(t, D_TICK_STEP, 0, 0, 0, 0, 0);
                    }
                } else {
                    serverRate = k == 3 ? 20.0F : k == 4 ? 1.0F + n.nextFloat() * 19.0F : 20.0F + n.nextFloat() * 80.0F;
                    serverLength = (long) (1.0E9D / serverRate);
                }
                sink.serverTickRate(t, serverRate, serverFrozen);
                down(t, D_TICK_STATE, serverFrozen ? 1 : 0, serverRate, 0, 0, 0);
            }
            count(K_TICK_COMMAND);
        } while (n.nextInt(4) == 0);
    }

    /**
     * {@code DeltaTracker.Timer} and the client's {@code TickRateManager} (1.20.3+): a frame divides the milliseconds since
     * the last one by the length of a tick then, {@code max(50 ms, 1 s / rate)} while the game runs, 50 ms while it is
     * frozen; whether it runs is decided once a tick.
     */
    private static final class TickTimer {
        private long lastMs = -1L;
        private float residual = 1.0F;
        private float msPerTick = 50.0F;
        private boolean frozen;
        private boolean runs = true;
        private int steps;

        int advance(long nanos) {
            long ms = nanos / MS;
            float ticks = lastMs < 0L ? 0.0F : (ms - lastMs) / (runs ? Math.max(50.0F, msPerTick) : 50.0F);
            lastMs = ms;
            residual += ticks;
            int whole = (int) residual;
            residual -= whole;
            return whole;
        }

        void state(float rate, boolean freeze) {
            msPerTick = (long) (1.0E9D / Math.max(rate, 1.0F)) / 1.0E6F;
            frozen = freeze;
        }

        /** A new {@code ClientLevel} has a manager of its own. */
        void newLevel() {
            msPerTick = 50.0F;
            frozen = false;
            steps = 0;
        }

        void tick() {
            runs = !frozen || steps > 0;
            if (steps > 0) {
                steps--;
            }
        }
    }

    /**
     * A plugin turns the player: a rotation packet (1.21.2+; from 1.21.9 relative axes too), or a point to look at,
     * which the client answers with nothing.
     */
    private void turnPlayer(long t) {
        postTransaction = true;
        count(K_ROTATION);
        if (server < Protocols.V1_21_2 || protocol < Protocols.V1_21_2 || n.nextInt(3) == 0) {
            sink.serverRotation(t, 0.0F, 0.0F, ConnectionEvents.ROTATION_LOOK_AT);
            down(t, D_FACE, 0, n.nextFloat() * 90.0F - 45.0F, 0, 0, n.nextFloat() * 360.0F - 180.0F);
            return;
        }
        boolean newest = server >= Protocols.V1_21_9 && protocol >= Protocols.V1_21_9;
        int flags = newest ? (n.nextInt(3) == 0 ? PlayerContext.RELATIVE_YAW : 0)
                | (n.nextInt(3) == 0 ? PlayerContext.RELATIVE_PITCH : 0) : 0;
        float toYaw = n.nextFloat() * 360.0F - 180.0F;
        float toPitch = n.nextInt(8) == 0 ? 100.0F : n.nextFloat() * 90.0F - 45.0F;
        sink.serverRotation(t, toYaw, toPitch, flags);
        down(t, D_TURN, flags, toPitch, 0, 0, toYaw);
    }

    /** A pose or scale of the other player, or this client's own scale or reach: metadata and attributes. */
    private void shape(long t) {
        postTransaction = true;
        count(K_SHAPE);
        switch (n.nextInt(4)) {
            case 0: {
                float scale = n.nextInt(3) == 0 ? 1.0F : 0.5F + n.nextFloat() * 1.5F;
                sink.serverEntityAttribute(t, SELF, ConnectionEvents.ATTRIBUTE_SCALE, scale);
                down(t, D_SELF_SCALE, 0, scale, 0, 0, 0);
                break;
            }
            case 1: {
                double range = n.nextInt(3) == 0 ? 3.0D : 1.5D + n.nextDouble() * 4.0D;
                sink.serverEntityAttribute(t, SELF, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, range);
                sink.serverEntityAttribute(t, SELF, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, range + 1.5D);
                down(t, D_RANGE, 0, range, 0, 0, 0);
                break;
            }
            case 2:
                if (targetSpawned) {
                    float scale = n.nextInt(3) == 0 ? 1.0F : 0.5F + n.nextFloat() * 1.5F;
                    sink.serverEntityAttribute(t, TARGET, ConnectionEvents.ATTRIBUTE_SCALE, scale);
                    down(t, D_SCALE, 0, scale, 0, 0, 0);
                }
                break;
            default:
                if (targetSpawned) {
                    int pose = n.nextInt(3);
                    pose = pose == 0 ? ConnectionEvents.POSE_STANDING : pose == 1 ? ConnectionEvents.POSE_CROUCHING
                            : ConnectionEvents.POSE_SWIMMING;
                    sink.serverEntityPose(t, TARGET, pose);
                    down(t, D_POSE, pose, 0, 0, 0, 0);
                }
                break;
        }
    }

    /** {@link #worldEvents}: one server tick. */
    private void worldTick(long t) {
        if (serverSteps > 0) {
            serverSteps--;
        }
        if (respawnAsked) {
            respawnAsked = false;
            serverDead = false;
            newWorld(t, keptByDeath());
            sink.serverHealth(t, 20.0F, 20);
            return;
        }
        if (chunksAt != 0 && serverTicks >= chunksAt) {
            // PlayerChunkMap: the columns come a tick or more after the S07 and the S08, later on a busy server.
            chunksAt = 0;
            chunks(t, ConnectionEvents.CHUNK_LOAD);
            down(t, D_CHUNKS, 0, 0, 0, 0, 0);
            // The player sank into the floor meanwhile: "moved wrongly", back to where it was.
            teleport(t, spawnX, 64.0D, spawnZ, spawnYaw, 0);
        }
        if (serverDead || chunksAt != 0) {
            return;
        }
        int k = w.nextInt(1600);
        if ((Integer.getInteger("fuzz.world", 15) >> (k < 3 ? k : 3) & 1) == 0) {
            return;
        }
        if (k == 0) {
            serverDead = true;
            deaths++;
            sink.serverHealth(t, 0.0F, 20);
            sink.serverSelfDeath(t);
            down(t, D_DEATH, 0, 0, 0, 0, 0);
            transaction(t);
        } else if (k == 1) {
            newWorld(t, KEEPS_ALL); // a plugin's world change
        } else if (k == 2) {
            // Out of view distance and back, or a plugin that sends the columns again (/chunk refresh): S21 and S26.
            if (w.nextBoolean()) {
                chunks(t, ConnectionEvents.CHUNK_UPDATE);
            } else {
                chunks(t, ConnectionEvents.CHUNK_LOAD);
            }
        } else if (k < 60) {
            changeBlock(t);
        }
    }

    /** {@code PlayerList.moveToWorld}: S07, the abilities, the S08, the slot; the entities and columns come later. */
    private void newWorld(long t, int kept) {
        respawns++;
        viaSneaking = false; // EntityPacketRewriter1_21_6: with every respawn packet
        if (onModern) {
            sink.serverRespawnKeeps(t, kept);
        }
        sink.serverRespawn(t);
        if (core != null) {
            respawnSeq = core.latency().sentSequence();
        }
        sink.serverGameMode(t, ConnectionEvents.GAME_MODE_SURVIVAL);
        if (!onModern) {
            sink.traceChunk(t, ConnectionEvents.CHUNK_NEW_WORLD, 0, 0);
        }
        down(t, D_NEW_WORLD, kept, 0, 0, 0, 0);
        targetSpawned = false;
        double x;
        double z;
        do {
            x = w.nextInt(17) - 8 + 0.5D;
            z = w.nextInt(17) - 8 + 0.5D;
        } while (!world.free(x, 64.0D, z));
        float toYaw = w.nextFloat() * 360.0F - 180.0F;
        teleport(t, x, 64.0D, z, toYaw, 0);
        spawnX = x;
        spawnZ = z;
        spawnYaw = toYaw;
        if (allowFlying) {
            sink.serverAbilities(t, ALLOW, 0.05F, 0.1F);
        }
        sink.serverHeldItemChange(t, serverSlot);
        down(t, D_SLOT, serverSlot, 0, 0, 0, 0);
        if (tickCommands) {
            // PlayerList.sendLevelInfo: ServerTickRateManager.updateJoiningPlayer.
            sink.serverTickRate(t, serverRate, serverFrozen);
            down(t, D_TICK_STATE, serverFrozen ? 1 : 0, serverRate, 0, 0, 0);
            sink.serverTickSteps(t, serverSteps);
            down(t, D_TICK_STEP, serverSteps, 0, 0, 0, 0);
        }
        chunksAt = serverTicks + 1 + (w.nextInt(3) == 0 ? w.nextInt(40) : w.nextInt(3));
    }

    private static final int KEEPS_ALL = ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES | ConnectionEvents.RESPAWN_KEEPS_DATA;

    /**
     * What the respawn after a death keeps: on a modern server nothing, or the attributes with {@code keepInventory}. A
     * 1.20.5 client here always the latter: without, it starts from the default attributes ({@code OwnAttributesTest}).
     */
    private int keptByDeath() {
        return !onModern ? KEEPS_ALL
                : protocol < Protocols.V1_21 || (seed & 4L) == 0L ? ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES : 0;
    }

    private void chunks(long t, int kind) {
        if (onModern) {
            return;
        }
        for (int x = -R - 2 >> 4; x <= R + 1 >> 4; x++) {
            for (int z = -R - 2 >> 4; z <= R + 1 >> 4; z++) {
                sink.traceChunk(t, kind, x, z);
            }
        }
    }

    /** Another player builds or breaks a block a few blocks from ours (S23). */
    private void changeBlock(long t) {
        int state = STONE;
        int[] at;
        if (othersBlocks.size() > 12 || !othersBlocks.isEmpty() && w.nextBoolean()) {
            at = othersBlocks.peekFirst();
            if (Math.abs(at[0] + 0.5D - p.x) < 3.0D && Math.abs(at[2] + 0.5D - p.z) < 3.0D) {
                return;
            }
            othersBlocks.removeFirst();
            state = 0;
        } else {
            double a = w.nextDouble() * Math.PI * 2.0D;
            double far = 4.5D + w.nextDouble() * 5.0D;
            at = new int[]{(int) Math.floor(p.x + Math.sin(a) * far), 64 + w.nextInt(2),
                    (int) Math.floor(p.z + Math.cos(a) * far)};
            if (world.sent(at[0], at[1], at[2]) != 0) {
                return;
            }
            othersBlocks.addLast(at);
        }
        blockChanges++;
        if (!onModern) {
            sink.traceBlock(t, at[0], at[1], at[2], state);
        }
        down(t, D_BLOCK, state, at[0], at[1], at[2], 0);
    }

    /** {@code handleRespawn}: a new world and a new player, which knows of the old one what the packet keeps. */
    private void clientNewWorld(int kept) {
        chunksHere = false;
        deadHoldingKeys = false;
        if (kept == KEEPS_ALL) {
            tickTimer.newLevel(); // another dimension; after a death it is the same one
        }
        world.missing = true; // the player ticks on, in air (chunkExists/hasChunk are always true on the client)
        waited = 0;
        deadTicks = -1;
        cTarget = false;
        screen = false;
        using = false;
        keysUp = true;
        clickAction = 0; // a new inventory container
        intent = I_WALK;
        intentLeft = 0;
        slot = 0;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.onGround = false;
        // 1.16+ createPlayer(..., wasShiftKeyDown, wasSprinting): the new player ends the old one's with its first tick.
        boolean keepsKeys = Protocols.respawnKeepsKeys(protocol, kept);
        sentSprint = keepsKeys && p.sprinting;
        sentSneak = keepsKeys && p.sneaking;
        if (!Protocols.respawnKeepsInput(protocol, kept)) {
            sentKeys = 0;
        }
        if (protocol >= Protocols.V1_8 && protocol < Protocols.V1_16) {
            // The old one's flags (DataWatcher.updateWatchedObjectsFromList), but a new attribute without the modifier.
            sprintsAtWalkSpeed = p.sprinting;
        } else if (!keepsKeys) {
            // 1.7.10 copies nothing; otherwise the new player has the old one's flags (SynchedEntityData.assignValues).
            p.sprinting = false;
        }
        p.airSprinting = false;
        p.sneaking = false;
        p.crouched = false;
        p.flying = false;
        p.collidedHorizontally = false;
        p.fallDistance = 0.0F;
        crouchedPose = false;
        selfScale = 1.0F; // its dimensions follow its attributes from its first tick on
        sentX = Double.NaN;
        sentYaw = 0.0F;
        sentPitch = 0.0F;
        sinceSent = 0;
        sentOnGround = false;
        sentCollided = false;
        hitStopped = false;
        if (tickEnd && Protocols.worldLoadTicks(protocol) > 0) {
            loading = 1 + w.nextInt(Math.min(100, Protocols.worldLoadTicks(protocol) - 1));
        }
    }

    /**
     * A tick of a dead player: the death screen has the keys, the body falls and slides for 20 ticks more, then it is
     * gone and sends nothing. Then the click on Respawn (C16).
     */
    private void deadTick(long at) {
        if (screen) {
            // GuiContainer.updateScreen: a dead player's window closes itself.
            screen = false;
            send(at, Pk.close(0));
        }
        using = false;
        forward = 0;
        strafe = 0;
        wTap = 0;
        jumpKey = false;
        sneakKey = false;
        intent = I_WALK;
        intentLeft = 1;
        if (digKey) {
            releaseDigKey(at);
        }
        if (++deadTicks <= 20) {
            move(at);
        }
        if (--respawnClickIn == 0) {
            send(at, Pk.status(ConnectionEvents.STATUS_PERFORM_RESPAWN));
        }
    }

    private void transaction(long t) {
        sink.serverTransaction(t, 0, tx, false);
        down(t, D_TX, tx, 0, 0, 0, 0);
        tx = (short) (tx == -30_000 ? -1 : tx - 1);
    }

    private void manyTeleports(long t) {
        Random q = teleports;
        if (setbacks > 0) {
            // A series, as our setbacks and other plugins' do it: every tick to the same place, the camera left alone.
            setbacks--;
            teleport(t, setbackX, setbackY, setbackZ, 0.0F, 0.0F, ROTATION_RELATIVE);
            return;
        }
        if (hopping > 0 && past >= PAST && q.nextInt(8) == 0) {
            int i = Math.floorMod(past - 2 - q.nextInt(12), PAST);
            if (world.empty(pastX[i], pastY[i], pastZ[i])) {
                teleport(t, pastX[i], pastY[i], pastZ[i], 0.0F, 0.0F, q.nextBoolean() ? ROTATION_RELATIVE : 0);
            }
            return;
        }
        if (Double.isNaN(sentX) || q.nextInt(25) != 0) {
            return;
        }
        double x = sentX;
        double y = sentY;
        double z = sentZ;
        if (!world.empty(x, y, z)) {
            return; // it has built where it stood: no plugin sets a player back into a block
        }
        switch (q.nextInt(6)) {
            case 0: // back to where the client was, also in the air
                teleport(t, x, y, z, 0.0F, 0.0F, ROTATION_RELATIVE);
                break;
            case 1:
                setbacks = 1 + q.nextInt(q.nextInt(4) == 0 ? 30 : 6);
                setbackX = x;
                setbackY = y;
                setbackZ = z;
                break;
            case 2: { // a burst within one tick
                float turn = q.nextFloat() * 360.0F - 180.0F;
                for (int i = 2 + q.nextInt(11); i > 0; i--) {
                    teleport(t, x, y, z, turn, 0.0F, 0);
                }
                break;
            }
            case 3: { // two places within one tick
                warp(t);
                teleport(t, x, y, z, q.nextFloat() * 360.0F - 180.0F, q.nextFloat() * 60.0F - 30.0F, 0);
                break;
            }
            default:
                warp(t);
        }
    }

    private void warp(long t) {
        Random q = teleports;
        double x = Math.floor(p.x) + 0.5D + q.nextInt(5) - 2;
        double z = Math.floor(p.z) + 0.5D + q.nextInt(5) - 2;
        double y = q.nextInt(4) == 0 ? 65.0D + q.nextDouble() : 64.0D;
        if (Math.abs(x) < ROAM && Math.abs(z) < ROAM && world.free(x, 64.0D, z) && world.free(x, 66.0D, z)) {
            teleport(t, x, y, z, q.nextFloat() * 1440.0F - 720.0F, q.nextFloat() * 180.0F - 90.0F, 0);
        }
    }

    private static final int ROTATION_RELATIVE = 8 | 16;

    private void teleport(long t, double x, double y, double z, float turn, float look, int flags) {
        sink.serverPlayerPosLook(t, x, y, z, turn, look, flags);
        count(K_TELEPORT);
        down(t, D_POSLOOK, (long) Float.floatToIntBits(look) << 8 | flags, x, y, z, turn);
    }

    /** {@link TeleportAnswer}: true if the client moves there. */
    private boolean answer(long at, double x, double y, double z, float turn, float look) {
        Pk vanilla = Pk.flying(true, x, y, z, true, turn, look, false);
        if (swapped != null) {
            send(at, vanilla);
            send(at, swapped);
            swapped = null;
            return true;
        }
        if (teleportCheat != TeleportAnswer.VANILLA) {
            cheated++;
        }
        switch (teleportCheat) {
            case IGNORED:
                return false;
            case LATE:
                if (lateAnswer != null) {
                    send(at, lateAnswer);
                }
                lateAnswer = vanilla;
                lateIn = 1 + teleports.nextInt(3);
                return true;
            case TWICE:
                send(at, vanilla);
                send(at, vanilla);
                return true;
            case SWAPPED:
                if (downSize > 0 && holdsOtherTeleport(x, y, z, turn)) {
                    swapped = vanilla;
                } else {
                    cheated--;
                    send(at, vanilla);
                }
                return true;
            case GROUND:
                send(at, Pk.flying(true, x, y, z, true, turn, look, true));
                return true;
            case OWN_ROTATION:
                send(at, Pk.flying(true, x, y, z, true, yaw, pitch, false));
                return true;
            case BESIDE:
                send(at, Pk.flying(true, x + 0.05D, y, z, true, turn, look, false));
                return true;
            default:
                send(at, vanilla);
                return true;
        }
    }

    /** Another teleport has arrived behind this one, whose answer looks different. */
    private boolean holdsOtherTeleport(double x, double y, double z, float turn) {
        for (int i = 0; i < downSize; i++) {
            int j = (downHead + i) & (QUEUE - 1);
            if (downKind[j] == D_POSLOOK) {
                boolean turns = (downA[j] & ROTATION_RELATIVE) == 0;
                return downAt[j] <= downAt[(downHead - 1) & (QUEUE - 1)] + MS
                        && (downB[j] != x || downC[j] != y || downD[j] != z || turns && downYawQ[j] != turn);
            }
        }
        return false;
    }

    /** The other player walks around ours at 1.5-3.5 blocks, at most a sprint per tick (relative moves). */
    private void moveTarget(long t) {
        if (r.nextInt(40) == 0) {
            wantAngle = r.nextDouble() * Math.PI * 2.0D;
            wantDistance = 1.5D + r.nextDouble() * 2.0D;
        }
        wantAngle += r.nextGaussian() * 0.05D;
        double gx = p.x + Math.sin(wantAngle) * wantDistance;
        double gz = p.z + Math.cos(wantAngle) * wantDistance;
        if (onModern) {
            moveModernTarget(t, gx, gz);
            return;
        }
        double cx = sx / 32.0D;
        double cz = sz / 32.0D;
        double dx = gx - cx;
        double dz = gz - cz;
        double len = Math.sqrt(dx * dx + dz * dz);
        double step = Math.min(len, 0.28D);
        if (len < 0.02D) {
            return;
        }
        int mx = (int) Math.round(dx / len * step * 32.0D);
        int mz = (int) Math.round(dz / len * step * 32.0D);
        if (mx == 0 && mz == 0) {
            return;
        }
        if (r.nextInt(300) == 0) {
            sx += mx;
            sz += mz;
            sink.serverEntityTeleport(t, TARGET, sx, sy, sz, true);
            postTransaction = true;
            down(t, D_TELEPORT_ENTITY, 0, sx, sy, sz, 0);
            return;
        }
        sx += mx;
        sz += mz;
        sink.serverEntityRelativeMove(t, TARGET, mx, 0, mz, true);
        postTransaction = true;
        down(t, D_MOVE, 0, mx, 0, mz, 0);
    }

    /** {@code ServerEntity.sendChanges}: a player every other tick, its position stated in full now and then. */
    private void moveModernTarget(long t, double gx, double gz) {
        if ((serverTicks & 1) != 0) {
            return;
        }
        double dx = gx - nx / 4096.0D;
        double dz = gz - nz / 4096.0D;
        double len = Math.sqrt(dx * dx + dz * dz);
        double step = Math.min(len, 0.56D);
        if (len < 0.02D) {
            if (n.nextInt(3) == 0) {
                sink.serverEntityRotation(t, TARGET, true);
                down(t, D_ENTITY_TURN, 0, 0, 0, 0, 0);
                postTransaction = true;
            }
            return;
        }
        long mx = Math.round(dx / len * step * 4096.0D);
        long mz = Math.round(dz / len * step * 4096.0D);
        nx += mx;
        nz += mz;
        postTransaction = true;
        if (Protocols.statesSteps(server)) {
            path(t, mx, mz);
            return;
        }
        if (n.nextInt(60) == 0) {
            sink.serverEntityPosition(t, TARGET, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D, true, true);
            down(t, D_TELEPORT_ENTITY, 0, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D, 0);
            return;
        }
        sink.serverEntityDelta(t, TARGET, (int) mx, 0, (int) mz, true);
        down(t, D_MOVE, 0, mx, 0, mz, 0);
    }

    /**
     * 26.3+ ({@code SteppedInterpolationTracker}, {@code ServerEntity.sendChanges}): the move just made in steps with
     * their ticks, one of the update interval's two ticks, or of one after a sync; several after a bounce, one now and
     * then back where the packet began; and moves without steps (a vehicle's, a plugin's).
     */
    private void path(long t, long mx, long mz) {
        boolean sync = n.nextInt(60) == 0;
        int count = n.nextInt(12) == 0 ? 0 : n.nextInt(10) == 0 ? 2 + n.nextInt(3) : 1;
        double x = (nx - mx) / 4096.0D;
        double z = (nz - mz) / 4096.0D;
        boolean back = count > 1 && n.nextInt(4) == 0;
        if (back) {
            nx -= mx;
            nz -= mz;
        }
        if (count == 0) {
            if (sync) {
                sink.serverEntityPosition(t, TARGET, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D, true, true);
                down(t, D_TELEPORT_ENTITY, 0, nx / 4096.0D, ny / 4096.0D, nz / 4096.0D, 0);
            } else {
                sink.serverEntityDelta(t, TARGET, (int) mx, 0, (int) mz, true);
                down(t, D_MOVE, 0, mx, 0, mz, 0);
            }
            return;
        }
        long doneX = 0;
        long doneZ = 0;
        for (int i = 1; i <= count; i++) {
            boolean more = i < count;
            int ticks = count == 1 && n.nextInt(8) > 0 ? 2 : 1;
            long toX = back ? more ? mx * i / count : 0L : mx * i / count;
            long toZ = back ? more ? mz * i / count : 0L : mz * i / count;
            sink.serverEntityStep(t, TARGET, ticks, more);
            long step = ticks | (more ? STEP_MORE : 0);
            if (sync) {
                sink.serverEntityPosition(t, TARGET, x + toX / 4096.0D, ny / 4096.0D, z + toZ / 4096.0D, true, true);
                down(t, D_TELEPORT_ENTITY, step, x + toX / 4096.0D, ny / 4096.0D, z + toZ / 4096.0D, 0);
            } else {
                sink.serverEntityDelta(t, TARGET, (int) (toX - doneX), 0, (int) (toZ - doneZ), true);
                down(t, D_MOVE, step, toX - doneX, 0, toZ - doneZ, 0);
            }
            doneX = toX;
            doneZ = toZ;
        }
    }

    /** In {@link #D_MOVE} and {@link #D_TELEPORT_ENTITY}: another step of the packet follows; below it the ticks. */
    private static final int STEP_MORE = 1 << 8;

    // =====================================================================================================
    // The client
    // =====================================================================================================

    /**
     * The packets that reached the client by {@code frame}: keep-alives answered on arrival from the network thread,
     * the rest queued to the main thread and handled at the start of the frame (P1).
     */
    private void processDown(long frame) {
        for (int i = 0, j = downHead; i < downSize && downAt[j] <= frame; i++, j = (j + 1) & (QUEUE - 1)) {
            if (downKind[j] == D_KEEPALIVE) {
                long a = downA[j];
                sendAt(Math.max(downAt[j], upSentLast), Pk.keepAlive(mode == Mode.CHAOS && r.nextInt(20) == 0
                        ? r.nextInt() : a));
            }
        }
        long at = frame;
        int answers = 0;
        while (downSize > 0 && downAt[downHead] <= frame) {
            int kind = downKind[downHead];
            long a = downA[downHead];
            double b = downB[downHead];
            double c = downC[downHead];
            double d = downD[downHead];
            long arrived = downAt[downHead];
            float qYaw = downYawQ[downHead];
            downHead = (downHead + 1) & (QUEUE - 1);
            downSize--;
            switch (kind) {
                case D_TX:
                    if (mode == Mode.CHAOS && r.nextInt(40) == 0) {
                        // Left out, answered twice or answered with another id.
                        int k = r.nextInt(3);
                        if (k == 0) {
                            break;
                        }
                        if (k == 1) {
                            send(at, Pk.tx(0, (short) a, true));
                        } else {
                            send(at, Pk.tx(r.nextInt(256) - 128, (short) r.nextInt(), r.nextBoolean()));
                            break;
                        }
                    }
                    send(at, Pk.tx(0, (short) a, true));
                    answers++;
                    break;
                case D_KEEPALIVE:
                    // handleKeepAlive runs on the network thread: answered above, on arrival (T10).
                    break;
                case D_MOVE:
                    if (a != 0) {
                        target.deltaStep((int) a & 0xFF, (a & STEP_MORE) != 0, (long) b, (long) c, (long) d);
                    } else if (onModern) {
                        target.delta((long) b, (long) c, (long) d);
                    } else {
                        target.move((int) b, (int) c, (int) d);
                    }
                    break;
                case D_TELEPORT_ENTITY:
                    if (a != 0) {
                        target.syncStep((int) a & 0xFF, (a & STEP_MORE) != 0, b, c, d);
                    } else if (onModern) {
                        target.sync(b, c, d);
                    } else {
                        target.teleport((int) b, (int) c, (int) d);
                    }
                    break;
                case D_SPAWN:
                    cTarget = true;
                    if (onModern) {
                        target.spawnAt(b, c, d);
                        cTargetHeight = PlayerPhysics.HEIGHT;
                        cTargetScale = cTargetNextScale = 1.0F;
                    } else {
                        target.spawn((int) b, (int) c, (int) d);
                    }
                    break;
                case D_CONFIRM:
                    send(at, Pk.confirm((int) a));
                    break;
                case D_TURN:
                    // handleRotatePlayer: answered at once, on the ground false; the last reported rotation stays.
                    yaw = (a & PlayerContext.RELATIVE_YAW) != 0 ? yaw + qYaw : qYaw;
                    pitch = Math.max(-90.0F, Math.min(90.0F,
                            (a & PlayerContext.RELATIVE_PITCH) != 0 ? pitch + (float) b : (float) b));
                    headYaw = yaw;
                    send(at, Pk.flying(false, 0, 0, 0, true, yaw, pitch, false));
                    break;
                case D_FACE:
                    // handleLookAt: no packet.
                    yaw = qYaw;
                    pitch = (float) b;
                    headYaw = yaw;
                    break;
                case D_ENTITY_TURN:
                    target.rotation();
                    break;
                case D_POSE:
                    cTargetHeight = a == ConnectionEvents.POSE_CROUCHING ? 1.5F : a == ConnectionEvents.POSE_SWIMMING
                            ? 0.6F : PlayerPhysics.HEIGHT;
                    break;
                case D_SCALE:
                    cTargetNextScale = (float) b;
                    break;
                case D_SELF_SCALE:
                    selfNextScale = (float) b;
                    break;
                case D_RANGE:
                    entityReach = b;
                    blockReach = protocol >= Protocols.V1_20_5 ? b + 1.5D : BLOCK_REACH;
                    break;
                case D_TICK_STATE:
                    tickTimer.state((float) b, a != 0L);
                    break;
                case D_TICK_STEP:
                    tickTimer.steps = (int) a;
                    break;
                case D_DESTROY:
                    cTarget = false;
                    break;
                case D_POSLOOK:
                    // handlePlayerPosLook: position, no motion, rotation, and the C06 at once (M4); the last reported
                    // position stays, so the tick's own flying packet carries the position again.
                    if (onModern && Protocols.teleportAbortsDig(protocol)) {
                        resetBlockRemoving(at);
                    }
                    if (onModern) {
                        send(at, Pk.confirm((int) (a >> 32)));
                    }
                    float turned = (a & PlayerContext.RELATIVE_YAW) != 0 ? yaw + qYaw : qYaw;
                    float looked = (a & PlayerContext.RELATIVE_PITCH) != 0 ? pitch
                            : onModern ? 0.0F : Float.intBitsToFloat((int) (a >> 8));
                    turned = Protocols.teleportYaw(protocol, turned);
                    looked = Protocols.teleportPitch(protocol, looked);
                    if (!answer(at, b, c, d, turned, looked)) {
                        break;
                    }
                    p.x = b;
                    p.y = c;
                    p.z = d;
                    p.motionX = 0.0D;
                    p.motionY = 0.0D;
                    p.motionZ = 0.0D;
                    if (teleportCheat != TeleportAnswer.OWN_ROTATION) {
                        yaw = turned;
                        pitch = looked;
                        headYaw = yaw;
                    }
                    // The modern bridge tells an answer from the tick's own movement (Session.tickMoved).
                    teleportAnswered = !onModern;
                    if (legacy) {
                        p.ySize = 0.0F; // 1.7.10 setPositionAndRotation
                    }
                    break;
                case D_NEW_WORLD:
                    clientNewWorld((int) a);
                    break;
                case D_CHUNKS:
                    chunksHere = true;
                    world.missing = false;
                    break;
                case D_BLOCK:
                    world.set((int) b, (int) c, (int) d, (int) a);
                    break;
                case D_DEATH:
                    deadTicks = 0;
                    respawnClickIn = 22 + w.nextInt(80); // GuiGameOver: its buttons work after 20 ticks
                    if (onModern && (seed & 2L) == 0L) {
                        // Gamerule doImmediateRespawn (handlePlayerCombatKill: respawn()).
                        respawnClickIn = 1;
                        deadHoldingKeys = true;
                    }
                    break;
                case D_SLOT:
                    // EntityPlayer.onUpdate: the item in use is not the one held any more, unless it is in the off hand.
                    using &= shieldUp || slot == (int) a;
                    slot = (int) a;
                    break;
                case D_VELOCITY:
                    p.motionX = b / 8000.0D;
                    p.motionY = c / 8000.0D;
                    p.motionZ = d / 8000.0D;
                    if (Protocols.lowPrecisionVelocity(protocol)) {
                        // 1.21.9+: the packet is an LpVec3 (LowPrecisionVelocity).
                        double scale = LowPrecisionVelocity.scale(p.motionX, p.motionY, p.motionZ);
                        p.motionX = LowPrecisionVelocity.component(p.motionX, scale);
                        p.motionY = LowPrecisionVelocity.component(p.motionY, scale);
                        p.motionZ = LowPrecisionVelocity.component(p.motionZ, scale);
                    }
                    break;
                default:
                    break;
            }
        }
        if (answers > 0 && mode == Mode.CHAOS && r.nextInt(30) == 0) {
            send(at, Pk.flying(false, 0, 0, 0, false, 0, 0, p.onGround));
        }
    }

    /** 1.21.4+ with {@link #tickEnd}: ticks until the world is loaded ({@code LocalPlayer.tick}: hasClientLoaded). */
    private int loading;
    private int waited;

    /** The flying packet of the tick {@link #show} comes for. */
    private Pk endsTick(Pk flying) {
        flying.tick = shown == null ? -1 : shown.size();
        return flying;
    }

    private void show() {
        if (shown != null) {
            shown.add(cTarget ? new double[]{target.x, target.y, target.z} : null);
        }
    }

    /**
     * The other player's tick, also while ours loads its world ({@code Player.isAlwaysTicking}): its interpolation step,
     * and a new scale counts from here on ({@code LivingEntity.tick}: {@code refreshDirtyAttributes}).
     */
    private void tickTarget() {
        target.tick();
        cTargetScale = cTargetNextScale;
    }

    private void clientTick(long ct, int index) {
        long at = ct;
        if (lateAnswer != null && --lateIn <= 0) {
            send(at, lateAnswer);
            lateAnswer = null;
        }
        if (loading > 0) {
            // The player does not tick, but the tick end still becomes a flying packet (the new player's ground: false).
            // It starts once the chunk is there, and is counted from the respawn, chunk or not.
            if (chunksHere) {
                loading--;
            }
            if (++waited >= Protocols.worldLoadTicks(protocol) - 1) {
                loading = 0;
            }
            tickTarget();
            if (tickEnd && !teleportAnswered) {
                send(at, endsTick(Pk.flying(false, 0, 0, 0, false, 0, 0, false)));
            }
            show();
            teleportAnswered = false;
            return;
        }
        if (leftLock > 0) {
            leftLock--;
        }
        if (rightDelay > 0) {
            rightDelay--;
        }
        if (mode == Mode.CHAOS && r.nextInt(3) == 0) {
            chaosClient(at);
        }
        if (mode == Mode.CHAOS && Protocols.useCarriesRotation(protocol) && r.nextInt(60) == 0) {
            // 1.21+: ViaVersion's flying packet with the use's rotation before a use-item packet, any values.
            send(at, Pk.useRotation(coord(p.x), coord(p.y), coord(p.z), angle(), angle(), r.nextBoolean()));
            if (r.nextInt(4) > 0) {
                send(at, Pk.use(r.nextInt(400), ConnectionEvents.USE_BLOCK));
            }
        }
        if (deadTicks >= 0) {
            deadTick(at);
            tickTarget();
            return;
        }
        // PlayerControllerMP.updateController, before the tick's keys: the slot chosen last tick goes out now.
        sync(at);
        chooseIntent(at);
        steer();
        hop();
        boolean sneakBefore = p.sneaking;
        // 1.14+: under a low block it crouches (1) or crawls (2) by itself, its eye with it; 1.9-1.13.2 stays crouched.
        int pose = modern ? p.body & 3 : 0;
        // 1.7.10: posY is the eye, minY + 1.62 - ySize (1.54 while sneaking, rising back over a few ticks after).
        float eye = legacy ? 1.62F - p.ySize
                : pose == 2 ? 0.4F
                : sneakBefore || pose == 1 ? modern ? (float) Protocols.sneakEyeHeight(protocol) : 1.54F : 1.62F;
        if (onModern) {
            eye *= selfScale;
        }
        double ex = p.x;
        double ey = p.y + eye;
        double ez = p.z;
        boolean releasedUse = false;
        if (using && (--useLeft <= 0 || screen || intent != I_BLOCK)) {
            // onStoppedUsingItem: the sword let go (C07 status 5 at the origin, face down).
            using = false;
            releasedUse = true;
            sync(at);
            dig(at, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0, 0, 0, false);
        }
        if (!screen && !using && !releasedUse) {
            // 1.7 and 1.11+ pick along the current look; 1.8-1.10 with the head yaw of the tick before (MC-67665).
            mouseOver(ex, ey, ez, legacy || !Protocols.picksWithHeadYaw(protocol) ? yaw : headYaw, pitch);
            if (intent == I_FIGHT && slot == 0 && --nextClick <= 0 && firstOfFrame) {
                nextClick = Math.max(1, Math.round(clickMean + (float) r.nextGaussian() * clickMean * 0.35F));
                if (leftLock <= 0) {
                    // clickMouse: the swing, then the attack (T4) after the slot sync. 1.9+ (startAttack): the
                    // attack, the block click or the miss first, the swing after it.
                    if (!modern) {
                        send(at, Pk.swing());
                    }
                    if (hit.type == Hit.BLOCK) {
                        // A short click on the floor: clickBlock, and the key is up again by the tick
                        // (sendClickBlockToController(false) aborts it).
                        clickBlock(at);
                        resetBlockRemoving(at);
                    } else if (hit.type == Hit.ENTITY) {
                        attackTarget(at);
                        if (onModern && n.nextInt(12) == 0) {
                            // A second click of the same tick (while keyAttack.consumeClick()): the same crosshair.
                            send(at, Pk.swing());
                            send(at, Pk.attack(TARGET));
                        }
                    } else {
                        leftLock = 10;
                    }
                    if (modern) {
                        send(at, Pk.swing());
                    }
                }
            }
            if (intent == I_DIG && !keysUp) {
                distractDig();
                regrow(at);
                digTick(at);
            } else if (digKey) {
                releaseDigKey(at);
            }
            if (onModern && intent == I_WALK && n.nextInt(200) == 0) {
                modernKeys(at);
            }
            if (rightDelay <= 0 && (intent == I_BUILD && slot == 1 || intent == I_BLOCK && slot == 0)) {
                rightClick(at);
            }
        } else if (digKey) {
            releaseDigKey(at);
        }
        keysUp = false;
        if (screen) {
            windowTick(at);
        }
        move(at);
        selfScale = selfNextScale;
        // After ours: it joined later, so it is later in the entity list.
        tickTarget();
        show();
        headYaw = yaw;
    }

    /** The keys only a modern client has a use for here: swap with the off hand (F), and dropping an item (Q). */
    private void modernKeys(long at) {
        if (n.nextInt(4) == 0) {
            send(at, Pk.offhand(ConnectionEvents.OFFHAND_SWAP, -1, ConnectionEvents.USE_NONE, 0));
            return;
        }
        dig(at, ConnectionEvents.DIG_DROP_ITEM, 0, 0, 0, 0, false);
        if (protocol < Protocols.V26_3) {
            send(at, Pk.swing());
        }
    }

    /**
     * {@code Minecraft.startUseItem} with a sword in the main hand and a shield in the off hand: the main hand's packets
     * first (nothing takes them), then the off hand's, whose use begins. No swing.
     */
    private void raiseShield(long at) {
        rightDelay = 4;
        sync(at);
        if (hit.type == Hit.ENTITY) {
            send(at, Pk.interact(TARGET, true, (float) (hit.hx - target.x), (float) (hit.hy - target.y),
                    (float) (hit.hz - target.z)));
            send(at, Pk.interact(TARGET, false, Float.NaN, Float.NaN, Float.NaN));
        } else if (hit.type == Hit.BLOCK) {
            placeHit(at, SWORD);
        }
        useRotation(at);
        send(at, Pk.use(SWORD, ConnectionEvents.USE_NONE));
        if (hit.type == Hit.ENTITY) {
            send(at, Pk.offhand(ConnectionEvents.OFFHAND_INTERACT, -1, ConnectionEvents.USE_NONE, TARGET));
            send(at, Pk.offhand(ConnectionEvents.OFFHAND_INTERACT, -1, ConnectionEvents.USE_NONE, TARGET));
        } else if (hit.type == Hit.BLOCK) {
            Pk second = Pk.offhand(ConnectionEvents.OFFHAND_USE_ON, SHIELD, ConnectionEvents.USE_NONE, hit.x);
            second.g = hit.y;
            second.blockId = hit.z;
            second.e = hit.face;
            send(at, second.point(hit));
        }
        useRotation(at);
        send(at, Pk.offhand(ConnectionEvents.OFFHAND_USE, SHIELD, ConnectionEvents.USE_BLOCK, 0));
        using = true;
        shieldUp = true;
        useLeft = 5 + n.nextInt(35);
    }

    /**
     * 1.17-1.20.6: a full movement packet before each use-item packet (MultiPlayerGameMode.useItem). A 1.21+ client's
     * use carries the rotation: on an older server ViaVersion writes the packet, where the client last said it was.
     */
    private void useRotation(long at) {
        if (protocol < Protocols.V1_21) {
            send(at, Pk.useRotation(p.x, p.y, p.z, yaw, pitch, p.onGround));
        } else if (server < Protocols.V1_21 && !Double.isNaN(sentX)) {
            send(at, Pk.useRotation(viaX, viaY, viaZ, yaw, pitch, viaGround));
            viaPair = true;
        }
    }

    /** ViaVersion's PlayerPositionStorage: the client's last position and ground, a teleport answer's too. */
    private double viaX;
    private double viaY;
    private double viaZ;
    private boolean viaGround;
    /** The packet sent last is ViaVersion's own for the next one: made when that one arrives, so nothing comes between. */
    private boolean viaPair;

    private void chooseIntent(long at) {
        if (screen) {
            return;
        }
        if (--intentLeft > 0) {
            return;
        }
        int pick = r.nextInt(100);
        int next;
        if (pick < 25) {
            next = I_WALK;
        } else if (pick < 50) {
            next = cTarget ? I_FIGHT : I_WALK;
        } else if (pick < 65) {
            next = placed < MAX_PLACED ? I_BUILD : I_DIG;
        } else if (pick < 77) {
            next = placed > 0 ? I_DIG : I_BUILD;
        } else if (pick < 87) {
            next = I_BLOCK;
        } else if (pick < 94) {
            next = I_INVENTORY;
        } else {
            next = allowFlying ? I_FLY : I_WALK;
        }
        if (next == I_BLOCK && modern && !onModern) {
            // 1.9+ swords do not block (the shield took it over); the right click does nothing then.
            next = I_WALK;
        }
        intent = next;
        intentLeft = 40 + r.nextInt(160);
        int want = slot;
        switch (next) {
            case I_FIGHT:
            case I_BLOCK:
                want = 0;
                break;
            case I_BUILD:
                want = 1;
                break;
            case I_DIG:
                want = 2;
                break;
            case I_INVENTORY:
                screen = true;
                screenLeft = 30 + r.nextInt(60);
                nextWindowClick = 8 + r.nextInt(12);
                windowStep = 0;
                // Minecraft.runTick, the inventory key: C16 status 2, then the screen (keys released).
                if (protocol < V1_12) {
                    // 1.12 dropped the achievement packet: the inventory opens without one.
                    send(at, Pk.status(ConnectionEvents.STATUS_OPEN_INVENTORY));
                }
                break;
            case I_FLY:
                flyLeft = 40 + r.nextInt(80);
                break;
            default:
                if (r.nextInt(3) == 0) {
                    want = r.nextInt(9);
                }
                break;
        }
        // A hotbar key (or the wheel): synced at the next updateController or click.
        slot = want;
    }

    private void sync(long at) {
        if (slot != syncedSlot) {
            syncedSlot = slot;
            send(at, Pk.held(slot));
        }
    }

    /** {@link #teleports}: at times it jumps on the spot, and the server sets it back to where it was some ticks ago. */
    private void hop() {
        if (teleports == null) {
            return;
        }
        pastX[past % PAST] = p.x;
        pastY[past % PAST] = p.y;
        pastZ[past % PAST] = p.z;
        past++;
        if (hopping == 0 && teleports.nextInt(400) == 0 && !p.flying) {
            hopping = 100;
        }
        if (hopping > 0 && !screen) {
            hopping--;
            forward = 0;
            strafe = 0;
            sneakKey = false;
            jumpKey = true;
        }
    }

    /** Keys and mouse for this tick. */
    private void steer() {
        if (screen) {
            forward = 0;
            strafe = 0;
            jumpKey = false;
            sneakKey = false;
            return;
        }
        double gx = 0;
        double gz = 0;
        boolean goal = false;
        float wantYaw = yaw;
        float wantPitch = pitch;
        double dist = Math.sqrt(p.x * p.x + p.z * p.z);
        if (dist > ROAM) {
            gx = -p.x;
            gz = -p.z;
            goal = true;
        }
        if (r.nextInt(8) == 0) {
            forward = r.nextInt(4) == 0 ? r.nextInt(3) - 1 : 1;
            strafe = r.nextInt(3) - 1;
        }
        if (r.nextInt(12) == 0) {
            jumpKey = r.nextInt(4) == 0;
        }
        if (r.nextInt(60) == 0) {
            sneakKey = !sneakKey && r.nextInt(3) == 0;
        }
        if (r.nextInt(200) == 0) {
            sprintKey = r.nextInt(4) > 0;
        }
        if (forward > 0 && wTap == 0 && r.nextInt(30) == 0) {
            // A W-tap: forward let go for 1-4 ticks (a hand: mostly 2-3, never the same rhythm for long).
            int k = r.nextInt(10);
            wTap = k == 0 ? 1 : k < 5 ? 2 : k < 9 ? 3 : 4;
        }
        if (r.nextInt(50) == 0) {
            aimNoiseYaw = (float) r.nextGaussian() * 6.0F;
            aimNoisePitch = (float) r.nextGaussian() * 3.0F;
        }
        switch (intent) {
            case I_FIGHT:
                if (cTarget) {
                    double dx = target.x - p.x;
                    double dz = target.z - p.z;
                    wantYaw = targetYaw() + aimNoiseYaw * 0.3F;
                    wantPitch = targetPitch() + aimNoisePitch * 0.3F;
                    if (!goal && dx * dx + dz * dz > 6.0D) {
                        forward = 1;
                    }
                }
                break;
            case I_BUILD:
                wantPitch = 55.0F + aimNoisePitch * 3.0F;
                wantYaw = yaw + aimNoiseYaw * 0.5F;
                if (r.nextInt(3) == 0) {
                    forward = 0;
                    strafe = 0;
                }
                break;
            case I_DIG:
                if (placed > 0) {
                    int k = digOther > 0 && digOtherIndex < placed ? digOtherIndex : nearestPlaced();
                    if (placedX[k] != aimedX || placedY[k] != aimedY || placedZ[k] != aimedZ) {
                        aimedX = placedX[k];
                        aimedY = placedY[k];
                        aimedZ = placedZ[k];
                        newDigAim();
                    }
                    double dx = placedX[k] + 0.5D - p.x;
                    double dz = placedZ[k] + 0.5D - p.z;
                    double dy = placedY[k] + 0.5D - (p.y + 1.62D);
                    wantYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                    wantPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                    double h = dx * dx + dz * dz;
                    forward = h > 9.0D ? 1 : h < 1.5D ? -1 : 0;
                    strafe = 0;
                    if (digging || digAway > 0) {
                        forward = 0;
                    }
                    wantYaw += digAimYaw;
                    wantPitch += digAimPitch;
                    if (digAway > 0) {
                        wantYaw += digAwayYaw;
                        wantPitch += digAwayPitch;
                    }
                    if (digPlayer > 0 && cTarget) {
                        forward = 0;
                        wantYaw = targetYaw();
                        wantPitch = targetPitch();
                    }
                }
                break;
            case I_BLOCK:
                wantPitch = -10.0F + aimNoisePitch;
                wantYaw = yaw + aimNoiseYaw;
                break;
            case I_FLY:
                wantPitch = 5.0F + aimNoisePitch;
                wantYaw = yaw + aimNoiseYaw;
                break;
            default:
                wantYaw = yaw + aimNoiseYaw;
                wantPitch = 5.0F + aimNoisePitch * 2.0F;
                break;
        }
        if (goal) {
            wantYaw = (float) Math.toDegrees(Math.atan2(-gx, gz));
            forward = 1;
        }
        // M5: whole mouse counts per tick, a share of the way with a cap.
        float stepDeg = mouseStep * 0.15F;
        float dyaw = wantYaw - yaw;
        dyaw -= 360.0F * Math.round(dyaw / 360.0F);
        float dpitch = wantPitch - pitch;
        double gain = 0.25D + r.nextDouble() * 0.35D;
        // A hand has a top speed, never the same twice.
        double maxYaw = 12.0D + r.nextDouble() * 18.0D;
        double maxPitch = 6.0D + r.nextDouble() * 10.0D;
        int cx = (int) Math.round(clamp(dyaw * gain, -maxYaw, maxYaw) / stepDeg);
        int cy = (int) Math.round(clamp(dpitch * gain, -maxPitch, maxPitch) / stepDeg);
        // A hand's tremor and overshoot, in whole counts.
        cx += (int) Math.round(r.nextGaussian() * 1.5D);
        if (r.nextInt(3) == 0) {
            cy += (int) Math.round(r.nextGaussian());
        }
        turn(cx, cy);
    }

    /** Entity.setAngles with the mouse counts of the frames before this tick. */
    private void turn(int countsX, int countsY) {
        float fx = (float) countsX * mouseStep;
        float fy = (float) countsY * mouseStep;
        yaw = (float) ((double) yaw + (double) fx * 0.15D);
        pitch = (float) ((double) pitch + (double) fy * 0.15D);
        if (pitch < -90.0F) {
            pitch = -90.0F;
        }
        if (pitch > 90.0F) {
            pitch = 90.0F;
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    /** The yaw to the other player's middle. */
    private float targetYaw() {
        return (float) Math.toDegrees(Math.atan2(p.x - target.x, target.z - p.z));
    }

    private float targetPitch() {
        double dx = target.x - p.x;
        double dz = target.z - p.z;
        return (float) -Math.toDegrees(Math.atan2(target.y + 0.9D - (p.y + 1.62D), Math.sqrt(dx * dx + dz * dz)));
    }

    private int nearestPlaced() {
        int best = 0;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < placed; i++) {
            double dx = placedX[i] + 0.5D - p.x;
            double dz = placedZ[i] + 0.5D - p.z;
            double d = dx * dx + dz * dz;
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /**
     * The attack key on a block (PlayerControllerMP 1.8.9): a fresh press swings and {@code clickBlock}s (START, no
     * break delay check); every tick the key is held {@code onPlayerDamageBlock} first spends {@code blockHitDelay},
     * then adds the relative hardness (START tick included) or starts the block now under the crosshair, and swings;
     * at 1 it sends FINISH and waits 5 held ticks. Letting go aborts ({@code resetBlockRemoving}).
     */
    private void digTick(long at) {
        boolean fresh = false;
        if (!digKey) {
            if (leftLock > 0 || !firstOfFrame || r.nextInt(4) != 0 || hit.type != Hit.BLOCK) {
                return; // the key not pressed yet
            }
            digKey = true;
            fresh = true;
        } else if (r.nextInt(80) == 0) {
            releaseDigKey(at);
            return;
        } else if (hit.type == Hit.ENTITY && leftLock <= 0 && firstOfFrame && digRandom.nextInt(3) == 0) {
            // The key let go and pressed again on the player in front of the block (clickMouse), then held on: back on
            // the block the client digs on without a START.
            if (!modern) {
                send(at, Pk.swing());
            }
            attackTarget(at);
            if (modern) {
                send(at, Pk.swing());
            }
        }
        if (fresh) {
            // clickMouse: the swing, then clickBlock on the block under the crosshair; 1.9+ startAttack swings after it.
            if (!modern) {
                send(at, Pk.swing());
            }
            if (hit.type == Hit.BLOCK) {
                clickBlock(at);
            } else {
                leftLock = 10;
            }
            if (modern) {
                send(at, Pk.swing());
            }
        }
        // sendClickBlockToController(true)
        if (hit.type != Hit.BLOCK) {
            resetBlockRemoving(at);
            return;
        }
        sync(at);
        if (blockHitDelay > 0) {
            blockHitDelay--;
        } else if (hittingPosition()) {
            // Also after an ABORT (the crosshair went off the block and back with the key down): no new START, the
            // damage starts again from 0, and a FINISH follows.
            int state = world.state(digX, digY, digZ);
            if (state == 0) {
                digging = false;
                return;
            }
            // getPlayerRelativeBlockHardness: hand (or sword) on dirt 1 / 0.5 / 30, on stone 1 / 1.5 / 100 (no
            // harvest), a fifth off the ground (onGround of the last move).
            float strength = p.onGround ? 1.0F : 1.0F / 5.0F;
            digDamage += state == DIRT ? strength / 0.5F / 30.0F : strength / 1.5F / 100.0F;
            if (digDamage >= 1.0F) {
                digging = false;
                dig(at, ConnectionEvents.DIG_FINISH, digX, digY, digZ, hit.face, true);
                removePlaced(digX, digY, digZ);
                world.set(digX, digY, digZ, 0);
                send(at, Pk.block(digX, digY, digZ, 0));
                digDamage = 0.0F;
                if (protocol < Protocols.V1_14) {
                    // onPlayerDestroyBlock: currentBlock's y becomes -1, so a block put back there needs a START.
                    digItem = Integer.MIN_VALUE;
                }
                blockHitDelay = 5;
                if (digRandom.nextInt(3) == 0) {
                    regrowIn = 1 + digRandom.nextInt(8);
                    regrowX = digX;
                    regrowY = digY;
                    regrowZ = digZ;
                }
            }
        } else {
            clickBlock(at);
        }
        send(at, Pk.swing());
    }

    /** PlayerControllerMP.attackEntity and the player's own slowdown (once a tick here). */
    private void attackTarget(long at) {
        sync(at);
        send(at, Pk.attack(TARGET));
        if (p.sprinting) {
            // V5: a knockback hit slows and stops the sprint; with the sprint key down it starts again in the same tick
            // (no C0B).
            p.motionX *= 0.6D;
            p.motionZ *= 0.6D;
            hitStopped = true;
        }
    }

    /** clickBlock: aborts the block it was on, starts this one (no damage yet). */
    private void clickBlock(long at) {
        if (digging && hittingPosition()) {
            return;
        }
        if (digging) {
            dig(at, ConnectionEvents.DIG_ABORT, digX, digY, digZ, hit.face, false);
        }
        // (clickBlock does not sync the slot: only the held button's onPlayerDamageBlock does.)
        digging = true;
        digX = hit.x;
        digY = hit.y;
        digZ = hit.z;
        digItem = heldItem();
        digDamage = 0.0F;
        dig(at, ConnectionEvents.DIG_START, digX, digY, digZ, hit.face, true);
        if (onModern && world.state(digX, digY, digZ) != 0 && digY > 63 && (digX * 31 + digZ & 3) == 0) {
            // A block that breaks at once (slime, a high Haste): startDestroyBlock never sets isDestroying.
            digging = false;
            digItem = Integer.MIN_VALUE;
            removePlaced(digX, digY, digZ);
            world.set(digX, digY, digZ, 0);
        }
    }

    /** The attack key let go: resetBlockRemoving. */
    private void releaseDigKey(long at) {
        digKey = false;
        resetBlockRemoving(at);
    }

    /** resetBlockRemoving: aborts, but keeps currentBlock and its item. */
    private void resetBlockRemoving(long at) {
        if (digging) {
            digging = false;
            digDamage = 0.0F;
            dig(at, ConnectionEvents.DIG_ABORT, digX, digY, digZ, 0, false);
        }
    }

    /** isHittingPosition: the crosshair is on currentBlock with the same item in hand, digging or not. */
    private boolean hittingPosition() {
        return hit.x == digX && hit.y == digY && hit.z == digZ && heldItem() == digItem;
    }

    private int heldItem() {
        return slot == 0 ? SWORD : slot == 1 ? DIRT_ID : 0;
    }

    /** The block dug out comes back where it was (a generator) with the attack key still down, and is dug again. */
    private void regrow(long at) {
        if (regrowIn == 0 || --regrowIn > 0) {
            return;
        }
        int x = regrowX;
        int y = regrowY;
        int z = regrowZ;
        if (placed >= MAX_PLACED || world.state(x, y, z) != 0 || boxTouches(p.x, p.y, p.z, x, y, z)
                || (cTarget && boxTouches(target.x, target.y, target.z, x, y, z))
                || targetSpawned && boxTouches(sx / 32.0D, sy / 32.0D, sz / 32.0D, x, y, z)) {
            return;
        }
        world.set(x, y, z, DIRT);
        send(at, Pk.block(x, y, z, DIRT));
        digOther = 40;
        digOtherIndex = placed;
        placedX[placed] = x;
        placedY[placed] = y;
        placedZ[placed] = z;
        placed++;
    }

    /**
     * What a hand does while it holds the attack key on a block: the crosshair slips off for a moment, goes to another
     * block or to the other player (who gets hit), or the hotbar slot changes (same or other item).
     */
    private void distractDig() {
        if (digAway > 0) {
            digAway--;
        }
        if (digOther > 0) {
            digOther--;
        }
        if (digPlayer > 0) {
            digPlayer--;
        }
        if (!digKey) {
            return;
        }
        int k = digRandom.nextInt(120);
        if (k < 4 && digAway == 0) {
            digAway = 2 + digRandom.nextInt(8);
            newDigAim();
            digAwayYaw = (digRandom.nextFloat() - 0.5F) * 100.0F;
            digAwayPitch = digRandom.nextInt(3) == 0 ? 0.0F : -20.0F - digRandom.nextFloat() * 60.0F;
        } else if (k < 6 && placed > 1) {
            digOther = 5 + digRandom.nextInt(20);
            digOtherIndex = digRandom.nextInt(placed);
        } else if (k < 8) {
            slot = digRandom.nextInt(9);
        } else if (k < 11 && digPlayer == 0) {
            digPlayer = 3 + digRandom.nextInt(10);
            newDigAim();
        }
    }

    /** No hand comes back to the exact spot on the block. */
    private void newDigAim() {
        digAimYaw = (digRandom.nextFloat() - 0.5F) * 12.0F;
        digAimPitch = (digRandom.nextFloat() - 0.5F) * 12.0F;
    }

    /** A C07 with the platform's dig target for START and FINISH (the held item; dirt under it). */
    private void dig(long at, int action, int x, int y, int z, int face, boolean target) {
        Pk k = Pk.dig(action, x, y, z, face, target);
        k.blockId = world.state(x, y, z) >>> 4;
        k.itemId = heldItem();
        send(at, k);
    }

    private void removePlaced(int x, int y, int z) {
        for (int i = 0; i < placed; i++) {
            if (placedX[i] == x && placedY[i] == y && placedZ[i] == z) {
                placed--;
                placedX[i] = placedX[placed];
                placedY[i] = placedY[placed];
                placedZ[i] = placedZ[placed];
                return;
            }
        }
    }

    /** rightClickMouse (T10, T11): a block placed, or the sword raised. */
    private void rightClick(long at) {
        if (onModern && intent == I_BLOCK) {
            if (n.nextInt(5) == 0) {
                raiseShield(at);
            }
            return;
        }
        if (intent == I_BUILD) {
            if (hit.type != Hit.BLOCK || placed >= MAX_PLACED || r.nextInt(3) == 0) {
                return;
            }
            int nx = hit.x + FACE_X[hit.face];
            int ny = hit.y + FACE_Y[hit.face];
            int nz = hit.z + FACE_Z[hit.face];
            if (ny > 65 || world.state(nx, ny, nz) != 0 || boxTouches(p.x, p.y, p.z, nx, ny, nz)
                    || (cTarget && boxTouches(target.x, target.y, target.z, nx, ny, nz))
                    || targetSpawned && boxTouches(sx / 32.0D, sy / 32.0D, sz / 32.0D, nx, ny, nz)) {
                return;
            }
            rightDelay = 4;
            sync(at);
            placeHit(at, DIRT_ID);
            world.set(nx, ny, nz, DIRT);
            placedX[placed] = nx;
            placedY[placed] = ny;
            placedZ[placed] = nz;
            placed++;
            send(at, Pk.block(nx, ny, nz, DIRT));
            if (protocol < Protocols.V26_3) {
                send(at, Pk.swing()); // 26.3+: on its own screen only
            }
            return;
        }
        // The sword: on an entity INTERACT_AT + INTERACT, on a block that C08, then the use (C08 255).
        if (r.nextInt(5) != 0) {
            return;
        }
        rightDelay = 4;
        if (hit.type == Hit.ENTITY) {
            sync(at);
            if (!legacy) {
                // 1.7.10 has no INTERACT_AT (ViaRewind passes its INTERACT on alone).
                send(at, Pk.interact(TARGET, true, (float) (hit.hx - target.x), (float) (hit.hy - target.y),
                        (float) (hit.hz - target.z)));
            }
            send(at, Pk.interact(TARGET, false, Float.NaN, Float.NaN, Float.NaN));
        } else if (hit.type == Hit.BLOCK) {
            sync(at);
            placeHit(at, SWORD);
        }
        sync(at);
        send(at, Pk.use(SWORD, ConnectionEvents.USE_BLOCK));
        using = true;
        shieldUp = false;
        useLeft = 5 + r.nextInt(35);
    }

    /** The click on the block of {@link #hit}. */
    private void placeHit(long at, int item) {
        int cx = (int) ((float) (hit.hx - hit.x) * 16.0F);
        int cy = (int) ((float) (hit.hy - hit.y) * 16.0F);
        int cz = (int) ((float) (hit.hz - hit.z) * 16.0F);
        send(at, Pk.place(hit.x, hit.y, hit.z, hit.face, cx, cy, cz, item).point(hit));
    }

    private static final int[] FACE_X = {0, 0, 0, 0, -1, 1};
    private static final int[] FACE_Y = {-1, 1, 0, 0, 0, 0};
    private static final int[] FACE_Z = {0, 0, -1, 1, 0, 0};

    private static boolean boxTouches(double x, double y, double z, int bx, int by, int bz) {
        double w = PlayerPhysics.HALF_WIDTH;
        return x + w > bx && x - w < bx + 1 && y + PlayerPhysics.HEIGHT > by && y < by + 1
                && z + w > bz && z - w < bz + 1;
    }

    /** The inventory screen: a few clicks moving cobblestone between two storage slots, then closed. */
    private void windowTick(long at) {
        if (--screenLeft <= 0) {
            screen = false;
            intentLeft = 0;
            send(at, Pk.close(0));
            return;
        }
        if (--nextWindowClick > 0) {
            return;
        }
        nextWindowClick = 6 + r.nextInt(14);
        int slotNo;
        int item;
        switch (windowStep % 4) {
            case 0:
                slotNo = 9;
                item = COBBLE;
                break;
            case 1:
                slotNo = 10;
                item = -1;
                break;
            case 2:
                slotNo = 10;
                item = COBBLE;
                break;
            default:
                slotNo = 9;
                item = -1;
                break;
        }
        windowStep++;
        clickAction++;
        send(at, Pk.click(0, slotNo, 0, 0, clickAction, item));
    }

    /** The player's own update: flight toggle, physics, sprint and sneak actions, then the flying packet. */
    private void move(long at) {
        boolean wall = p.collidedHorizontally;
        int keyForward = wTap > 0 ? 0 : forward;
        if (wTap > 0) {
            wTap--;
        }
        int keyStrafe = strafe;
        boolean keyJump = jumpKey;
        boolean keySneak = sneakKey;
        boolean jumpBefore = p.flying && keyJump;
        if (intent == I_FLY && allowFlying && !screen) {
            if (!p.flying && !p.onGround && p.motionY < 0.2D && flyLeft > 0) {
                // A double tap of jump in the air (onLivingUpdate): flying, C13 before the move.
                p.flying = true;
                send(at, Pk.abilities(FLYING | ALLOW));
            }
            if (!p.flying) {
                keyJump = true;
            } else {
                keyJump = --flyLeft > 20 && r.nextInt(3) > 0;
                keySneak = false;
                if (flyLeft <= 0) {
                    p.flying = false;
                    send(at, Pk.abilities(ALLOW));
                    intentLeft = 0;
                }
            }
        }
        boolean slowed = using;
        // EntityPlayerSP.onLivingUpdate: a sprint goes on while moveForward >= 0.8 (W, no sneak, no item in use) and
        // no wall was hit; a new one starts only with the sprint key down. A knockback hit this tick stopped it.
        boolean keep = keyForward > 0 && !keySneak && !wall && !slowed;
        boolean sprint = keep && (p.sprinting && !hitStopped || sprintKey);
        hitStopped = false;
        p.yaw = yaw;
        p.airSprinting = p.sprinting;
        p.sprinting = sprint;
        p.sneaking = keySneak;
        if (modern) {
            p.crouched = crouchedPose;
        }
        sprintsAtWalkSpeed &= sprint;
        p.moveSpeed = (float) (0.10000000149011612D * (sprint && !sprintsAtWalkSpeed ? 1.3000000119209290D : 1.0D));
        p.tick(world, keyForward, keyStrafe, keyJump, slowed);
        if (modern) {
            p.endPose(world);
        }
        crouchedPose = keySneak && !(p.flying && Protocols.flyingShiftStands(protocol));
        if (p.flying && p.onGround) {
            // Landing stops the flight (onLivingUpdate after the move).
            p.flying = false;
            send(at, Pk.abilities(ALLOW));
        }
        if (jumpBefore && !p.flying) {
            jumpKey = false;
        }
        boolean told = !deadHoldingKeys;
        if (told && (keys || keySneaks)) {
            sendKeys(at, keyForward, keyStrafe, keyJump, keySneak);
        }
        // onUpdateWalkingPlayer: sprint, sneak, then the flying packet (M2, M3).
        if (told && sprint != sentSprint) {
            sentSprint = sprint;
            send(at, Pk.action(sprint ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING));
        }
        if (told && !keySneaks && keySneak != sentSneak) {
            sentSneak = keySneak;
            send(at, Pk.action(keySneak ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING));
        }
        sinceSent++;
        double dx = p.x - sentX;
        double dy = p.y - sentY;
        double dz = p.z - sentZ;
        boolean hasPos = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > moveThreshold || sinceSent >= 20;
        boolean hasLook = yaw != sentYaw || pitch != sentPitch;
        if (hasPos) {
            sentX = p.x;
            sentY = p.y;
            sentZ = p.z;
            sinceSent = 0;
        }
        if (hasLook) {
            sentYaw = yaw;
            sentPitch = pitch;
        }
        if (!modern || hasPos || hasLook) {
            send(at, endsTick(Pk.flying(hasPos, p.x, p.y, p.z, hasLook, yaw, pitch, p.onGround)));
        } else if (p.onGround != sentOnGround || protocol >= Protocols.V1_21_2
                && p.collidedHorizontally != sentCollided) {
            // 1.9+ sendPosition: status only when onGround changed (1.21.2+: or the wall contact).
            send(at, endsTick(Pk.flying(false, 0, 0, 0, false, 0, 0, p.onGround)));
        } else if (tickEnd && !teleportAnswered) {
            // CLIENT_TICK_END of a tick without movement: ViaVersion writes a status-only flying packet (5.13+), unless
            // a teleport answer since the last tick end counted as this tick's movement (markMovementReceived).
            send(at, endsTick(Pk.flying(false, 0, 0, 0, false, 0, 0, p.onGround)));
        }
        sentOnGround = p.onGround;
        sentCollided = p.collidedHorizontally;
        teleportAnswered = false;
    }

    /** 1.21.2+ LocalPlayer.tick: PLAYER_INPUT after the move, before the movement packet, when the keys changed. */
    private void sendKeys(long at, int keyForward, int keyStrafe, boolean keyJump, boolean keySneak) {
        int k = (keyForward > 0 ? InputKeys.FORWARD : keyForward < 0 ? InputKeys.BACKWARD : 0)
                | (keyStrafe > 0 ? InputKeys.LEFT : keyStrafe < 0 ? InputKeys.RIGHT : 0)
                | (keyJump ? InputKeys.JUMP : 0) | (keySneak ? InputKeys.SHIFT : 0)
                | (sprintKey && !screen ? InputKeys.SPRINT : 0);
        if (k != sentKeys) {
            sentKeys = k;
            send(at, Pk.input(k));
        }
        if (mode == Mode.CHAOS && digRandom.nextInt(40) == 0) {
            sentKeys = digRandom.nextInt(InputKeys.ALL + 1);
            send(at, Pk.input(sentKeys));
        }
    }

    // =====================================================================================================
    // The mouse-over (EntityRenderer.getMouseOver at partial ticks 1.0)
    // =====================================================================================================

    static final class Hit {
        static final int MISS = 0;
        static final int BLOCK = 1;
        static final int ENTITY = 2;
        int type;
        int x;
        int y;
        int z;
        int face;
        double hx;
        double hy;
        double hz;
    }

    private void mouseOver(double ex, double ey, double ez, float lookYaw, float lookPitch) {
        if (Protocols.lookFormula(protocol) == LookVector.FORMULA_LEGACY) {
            LookVector.vanilla(lookYaw, lookPitch, look);
        } else {
            LookVector.variant(Protocols.lookFormula(protocol), PlayerPhysics.TRIG_VANILLA, lookYaw, lookPitch, look);
        }
        hit.type = Hit.MISS;
        double farthest = Math.max(blockReach, entityReach);
        double blockDist = raycast(ex, ey, ez, look.x, look.y, look.z, farthest);
        if (blockDist >= blockReach) {
            hit.type = Hit.MISS; // filterHitResult
        }
        if (cTarget) {
            double border = Protocols.pickBorder(protocol);
            double w = PlayerPhysics.HALF_WIDTH + border;
            double h = PlayerPhysics.HEIGHT;
            if (onModern) {
                // EntityDimensions.scale, makeBoundingBox.
                w = 0.6F * cTargetScale / 2.0F;
                h = (float) cTargetHeight * cTargetScale;
            }
            box.set(target.x - w, target.y - border, target.z - w, target.x + w,
                    target.y + h + border, target.z + w);
            double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
            if (d < blockDist && d <= farthest) {
                // 1.7's ray ends at its reach; later clients measure the hit point in blocks.
                if (d * (legacy ? 1.0D : look.length()) > entityReach) {
                    hit.type = Hit.MISS;
                    return;
                }
                if (d == 0.0D) {
                    return; // inside the box: not modelled
                }
                hit.type = Hit.ENTITY;
                hit.hx = ex + look.x * d;
                hit.hy = ey + look.y * d;
                hit.hz = ez + look.z * d;
            }
        }
    }

    /** First solid cell along the ray within {@code reach}; fills {@link #hit} as a block hit. */
    private double raycast(double ox, double oy, double oz, double dx, double dy, double dz, double reach) {
        int x = PlayerPhysics.floor(ox);
        int y = PlayerPhysics.floor(oy);
        int z = PlayerPhysics.floor(oz);
        int stepX = dx > 0 ? 1 : dx < 0 ? -1 : 0;
        int stepY = dy > 0 ? 1 : dy < 0 ? -1 : 0;
        int stepZ = dz > 0 ? 1 : dz < 0 ? -1 : 0;
        double tMaxX = stepX == 0 ? Double.MAX_VALUE : ((stepX > 0 ? x + 1 - ox : ox - x) / Math.abs(dx));
        double tMaxY = stepY == 0 ? Double.MAX_VALUE : ((stepY > 0 ? y + 1 - oy : oy - y) / Math.abs(dy));
        double tMaxZ = stepZ == 0 ? Double.MAX_VALUE : ((stepZ > 0 ? z + 1 - oz : oz - z) / Math.abs(dz));
        double tDeltaX = stepX == 0 ? Double.MAX_VALUE : 1.0D / Math.abs(dx);
        double tDeltaY = stepY == 0 ? Double.MAX_VALUE : 1.0D / Math.abs(dy);
        double tDeltaZ = stepZ == 0 ? Double.MAX_VALUE : 1.0D / Math.abs(dz);
        double t = 0;
        int face = -1;
        for (int i = 0; i < 16 && t <= reach; i++) {
            if (face >= 0 && world.state(x, y, z) != 0) {
                hit.type = Hit.BLOCK;
                hit.x = x;
                hit.y = y;
                hit.z = z;
                hit.face = face;
                hit.hx = ox + dx * t;
                hit.hy = oy + dy * t;
                hit.hz = oz + dz * t;
                return t;
            }
            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                x += stepX;
                t = tMaxX;
                tMaxX += tDeltaX;
                face = stepX > 0 ? 4 : 5;
            } else if (tMaxY < tMaxZ) {
                y += stepY;
                t = tMaxY;
                tMaxY += tDeltaY;
                face = stepY > 0 ? 0 : 1;
            } else {
                z += stepZ;
                t = tMaxZ;
                tMaxZ += tDeltaZ;
                face = stepZ > 0 ? 2 : 3;
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    // =====================================================================================================
    // Chaos: protocol-valid noise
    // =====================================================================================================

    private void chaosClient(long at) {
        int n = 1 + r.nextInt(r.nextInt(8) == 0 ? 40 : 4);
        for (int i = 0; i < n; i++) {
            count(K_CHAOS);
            switch (r.nextInt(15)) {
                case 0:
                    send(at, Pk.flying(r.nextBoolean(), coord(p.x), r.nextInt(10) == 0 ? coord(p.y) : p.y + r.nextGaussian(),
                            coord(p.z), r.nextBoolean(), angle(), angle(), r.nextBoolean()));
                    break;
                case 1:
                    send(at, Pk.tx(r.nextInt(4) == 0 ? r.nextInt(256) - 128 : 0, (short) (r.nextBoolean() ? tx + r.nextInt(5)
                            : r.nextInt()), r.nextBoolean()));
                    break;
                case 2:
                    send(at, Pk.keepAlive(r.nextBoolean() ? keepAliveId : r.nextInt()));
                    break;
                case 3:
                    send(at, Pk.attack(entityId()));
                    break;
                case 4:
                    send(at, Pk.interact(entityId(), r.nextBoolean(), chaosFloat(), chaosFloat(), chaosFloat()));
                    break;
                case 5: {
                    int face = r.nextInt(4) == 0 ? r.nextInt(256) : r.nextBoolean() ? 255 : r.nextInt(6);
                    if (face == 255) {
                        send(at, Pk.use(r.nextInt(2300) - 1, r.nextInt(6) - 1));
                    } else {
                        send(at, Pk.place(blockCoord(p.x), r.nextInt(4096) - 2048, blockCoord(p.z), face, r.nextInt(256),
                                r.nextInt(256), r.nextInt(256), r.nextInt(2300)));
                    }
                    break;
                }
                case 6: {
                    Pk d = Pk.dig(r.nextInt(7), blockCoord(p.x), r.nextInt(4096) - 2048, blockCoord(p.z),
                            r.nextInt(8) == 0 ? 255 : r.nextInt(6), true);
                    d.blockId = r.nextInt(8) == 0 ? -1 : r.nextInt(256);
                    d.itemId = r.nextInt(2300);
                    d.efficiency = r.nextInt(8) == 0 ? r.nextInt(32768) : r.nextInt(6);
                    send(at, d);
                    break;
                }
                case 7:
                    send(at, Pk.held(r.nextInt(4) == 0 ? (short) r.nextInt() : r.nextInt(9)));
                    break;
                case 8:
                    send(at, Pk.abilities(r.nextInt(256)));
                    break;
                case 9:
                    for (int k = r.nextInt(50); k >= 0; k--) {
                        send(at, Pk.swing());
                    }
                    break;
                case 10: {
                    Pk a = Pk.action(r.nextInt(7));
                    a.b = r.nextBoolean() ? SELF : entityId();
                    a.c = r.nextInt(101);
                    send(at, a);
                    break;
                }
                case 11:
                    send(at, Pk.click(r.nextInt(256) - 128, (short) r.nextInt(), r.nextInt(11), r.nextInt(7),
                            (short) r.nextInt(), r.nextInt(2300) - 1));
                    break;
                case 12:
                    send(at, r.nextBoolean() ? Pk.close(r.nextInt(256) - 128) : Pk.status(r.nextInt(3)));
                    break;
                case 13: {
                    Pk s = new Pk(Pk.STEER);
                    s.f1 = chaosFloat();
                    s.f2 = chaosFloat();
                    s.b = r.nextInt(4);
                    send(at, s);
                    break;
                }
                default:
                    // Time: a burst (the next ticks' packets at once) or a freeze of the line.
                    if (r.nextBoolean()) {
                        stallUntil = at + (100 + r.nextInt(r.nextInt(10) == 0 ? 30_000 : 2_000)) * MS;
                    } else {
                        upLast += r.nextInt(3) * MS;
                    }
                    break;
            }
        }
    }

    private void chaosServer(long t) {
        count(K_CHAOS);
        int id = 2 + r.nextInt(32);
        switch (r.nextInt(16)) {
            case 0:
                sink.serverSpawnPlayer(t, id, r.nextInt(20_000) - 10_000, r.nextInt(8192), r.nextInt(20_000) - 10_000);
                break;
            case 1:
                sink.serverSpawnMob(t, id, r.nextInt(256), r.nextInt(20_000) - 10_000, r.nextInt(8192),
                        r.nextInt(20_000) - 10_000);
                sink.serverSpawnObject(t, 34 + r.nextInt(24), 63 + r.nextInt(4), r.nextInt(20_000) - 10_000,
                        r.nextInt(8192), r.nextInt(20_000) - 10_000, r.nextInt(1601) - 800, r.nextInt(1601) - 800,
                        r.nextInt(1601) - 800);
                Random h = new Random(t); // Its own: the rest of the seed's run stays as it was.
                sink.serverSpawnHanging(t, h.nextInt(3) == 0 ? id : 60 + h.nextInt(24), h.nextInt(6) - 1,
                        h.nextInt(6) - 1, h.nextInt(600) - 300, h.nextInt(256), h.nextInt(600) - 300, h.nextInt());
                break;
            case 2:
                sink.serverEntityRelativeMove(t, id, r.nextInt(256) - 128, r.nextInt(256) - 128, r.nextInt(256) - 128,
                        r.nextBoolean());
                break;
            case 3:
                sink.serverEntityTeleport(t, id, r.nextInt(), r.nextInt(), r.nextInt(), r.nextBoolean());
                break;
            case 4: {
                int[] ids = new int[r.nextInt(5)];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = r.nextInt(5) == 0 ? r.nextInt() : 2 + r.nextInt(32);
                }
                sink.serverDestroyEntities(t, ids);
                if (contains(ids, TARGET)) {
                    targetSpawned = false;
                    down(t, D_DESTROY, 0, 0, 0, 0, 0);
                }
                break;
            }
            case 5: {
                double nx = p.x + r.nextGaussian() * 4.0D;
                double nz = p.z + r.nextGaussian() * 4.0D;
                float ny = angle();
                int flags = r.nextInt(32);
                sink.serverPlayerPosLook(t, nx, 64.0D, nz, ny, 0.0F, flags);
                count(K_TELEPORT);
                if (flags == 0 && Math.abs(nx) < ROAM && Math.abs(nz) < ROAM) {
                    down(t, D_POSLOOK, 0, nx, 64.0D, nz, Float.isFinite(ny) ? ny : 0.0F);
                }
                break;
            }
            case 6:
                sink.serverEntityVelocity(t, r.nextBoolean() ? SELF : id, (short) r.nextInt(), (short) r.nextInt(),
                        (short) r.nextInt());
                break;
            case 7:
                sink.serverExplosion(t, chaosFloat(), chaosFloat(), chaosFloat());
                break;
            case 8:
                sink.serverGameMode(t, r.nextInt(5) - 1);
                break;
            case 9: {
                int k = r.nextInt(4);
                if (k == 0) {
                    sink.serverHealth(t, chaosFloat(), r.nextInt(25));
                } else if (k == 1) {
                    sink.serverSelfDeath(t);
                } else if (k == 2) {
                    viaSneaking = false;
                    if (onModern) {
                        sink.serverRespawnKeeps(t, n.nextInt(4));
                    }
                    sink.serverRespawn(t);
                } else {
                    sink.serverHealth(t, 20.0F, 20);
                }
                break;
            }
            case 10:
                if (r.nextBoolean()) {
                    sink.serverOpenWindow(t, r.nextInt(256) - 128);
                } else {
                    sink.serverCloseWindow(t, r.nextInt(256) - 128);
                }
                break;
            case 11:
                sink.serverHeldItemChange(t, r.nextInt(12) - 1);
                break;
            case 12:
                if (r.nextBoolean()) {
                    sink.serverEntityEffect(t, r.nextBoolean() ? SELF : id, r.nextInt(30), r.nextInt(256) - 128);
                } else {
                    sink.serverRemoveEntityEffect(t, r.nextBoolean() ? SELF : id, r.nextInt(30));
                }
                break;
            case 13:
                sink.serverAbilities(t, r.nextInt(16), chaosFloat(), chaosFloat());
                break;
            case 14:
                if (r.nextBoolean()) {
                    sink.serverAttachEntity(t, r.nextBoolean() ? SELF : id, r.nextBoolean() ? -1 : id);
                } else {
                    sink.serverCamera(t, r.nextBoolean() ? SELF : id);
                }
                break;
            default:
                if (r.nextBoolean()) {
                    sink.serverSetSlot(t, r.nextInt(256) - 128, (short) r.nextInt());
                } else {
                    sink.serverWindowItems(t, r.nextInt(256) - 128);
                }
                break;
        }
    }

    /** What only a modern server sends, any values. */
    private void chaosModernServer(long t) {
        count(K_CHAOS);
        int id = n.nextInt(8) == 0 ? SELF : 2 + n.nextInt(32);
        switch (n.nextInt(10)) {
            case 0:
                sink.serverEntitySpawn(t, id, n.nextInt(4) - 2, coord(p.x), coord(p.y), coord(p.z));
                break;
            case 1:
                sink.serverEntityDelta(t, id, (short) n.nextInt(), (short) n.nextInt(), (short) n.nextInt(),
                        n.nextBoolean());
                break;
            case 2:
                sink.serverEntityPosition(t, id, coord(p.x), coord(p.y), coord(p.z), n.nextBoolean(), n.nextBoolean());
                break;
            case 3:
                sink.serverEntityRotation(t, id, n.nextBoolean());
                break;
            case 4:
                sink.serverEntityPose(t, id, n.nextInt(20) - 1);
                break;
            case 5:
                sink.serverEntityAttribute(t, id, n.nextInt(4) - 1, n.nextInt(4) == 0 ? chaosFloat()
                        : n.nextDouble() * 20.0D);
                break;
            case 6: {
                int teleport = n.nextInt(3) == 0 ? n.nextInt() : teleportId + n.nextInt(5) - 2;
                sink.serverTeleport(t, teleport, coord(p.x), coord(p.y), coord(p.z), n.nextGaussian(), n.nextGaussian(),
                        n.nextGaussian(), angle(), angle(), n.nextInt(512));
                if (n.nextInt(3) > 0) {
                    down(t, D_CONFIRM, teleport + (n.nextInt(5) == 0 ? 1 : 0), 0, 0, 0, 0);
                }
                break;
            }
            case 7:
                sink.serverRotation(t, angle(), angle(), n.nextInt(32));
                break;
            case 8:
                sink.serverTickRate(t, n.nextInt(4) == 0 ? chaosFloat() : 1.0F + n.nextFloat() * 100.0F,
                        n.nextInt(4) == 0);
                break;
            default:
                sink.serverTickSteps(t, n.nextInt(5) == 0 ? n.nextInt() : n.nextInt(40));
                break;
        }
    }

    private static boolean contains(int[] a, int v) {
        for (int x : a) {
            if (x == v) {
                return true;
            }
        }
        return false;
    }

    private int entityId() {
        switch (r.nextInt(6)) {
            case 0:
                return SELF;
            case 1:
                return TARGET;
            case 2:
                return r.nextInt();
            case 3:
                return -1 - r.nextInt(10);
            case 4:
                return Integer.MAX_VALUE;
            default:
                return 2 + r.nextInt(32);
        }
    }

    /** A coordinate the wire can carry: near, far, the world border, huge, NaN or infinite (rare). */
    private double coord(double near) {
        switch (r.nextInt(12)) {
            case 0:
                return near + r.nextGaussian() * 50.0D;
            case 1:
                return (r.nextBoolean() ? 1 : -1) * 3.0E7D * r.nextDouble();
            case 2:
                return r.nextInt(40) == 0 ? Double.NaN : (r.nextBoolean() ? 1.0E300 : -1.0E300);
            case 3:
                return r.nextInt(40) == 0 ? Double.POSITIVE_INFINITY : near + 1.0E-9D;
            default:
                return near + r.nextGaussian() * 0.5D;
        }
    }

    private float angle() {
        switch (r.nextInt(10)) {
            case 0:
                return r.nextInt(40) == 0 ? Float.NaN : (float) (r.nextGaussian() * 1.0E9D);
            case 1:
                return r.nextFloat() * 2000.0F - 1000.0F;
            default:
                return r.nextFloat() * 360.0F - 180.0F;
        }
    }

    private float chaosFloat() {
        switch (r.nextInt(8)) {
            case 0:
                return Float.NaN;
            case 1:
                return r.nextBoolean() ? Float.MAX_VALUE : -Float.MAX_VALUE;
            case 2:
                return r.nextInt(20) == 0 ? Float.POSITIVE_INFINITY : 0.0F;
            default:
                return (float) (r.nextGaussian() * 2.0D);
        }
    }

    /** A block coordinate on the 1.8 wire (26 bits) near the player, or anywhere. */
    private int blockCoord(double near) {
        return r.nextInt(4) == 0 ? r.nextInt(1 << 26) - (1 << 25) : PlayerPhysics.floor(near) + r.nextInt(13) - 6;
    }

    // =====================================================================================================
    // The wire
    // =====================================================================================================

    /** One client packet (and the platform's records around it), written when it reaches the server. */
    static final class Pk {
        static final int FLY = 0;
        static final int TX = 1;
        static final int KEEPALIVE = 2;
        static final int ATTACK = 3;
        static final int INTERACT = 4;
        static final int PLACE = 5;
        static final int USE = 6;
        static final int DIG = 7;
        static final int HELD = 8;
        static final int ABILITIES = 9;
        static final int SWING = 10;
        static final int ACTION = 11;
        static final int CLICK = 12;
        static final int CLOSE = 13;
        static final int STATUS = 14;
        static final int STEER = 15;
        static final int BLOCK = 16;
        static final int USE_ROTATION = 17;
        static final int INPUT = 18;
        static final int CONFIRM = 19;
        static final int OFFHAND = 20;

        final int type;
        boolean b1;
        boolean b2;
        boolean b3;
        double x;
        double y;
        double z;
        float f1;
        float f2;
        float f3;
        long a;
        int b;
        int c;
        int d;
        int e;
        int g;
        int blockId;
        int itemId;
        /** {@link #endsTick}. */
        int tick = -1;
        int efficiency;
        int sequence;

        Pk(int type) {
            this.type = type;
        }

        static Pk flying(boolean hasPos, double x, double y, double z, boolean hasLook, float yaw, float pitch,
                         boolean onGround) {
            Pk k = new Pk(FLY);
            k.b1 = hasPos;
            k.x = hasPos ? x : 0;
            k.y = hasPos ? y : 0;
            k.z = hasPos ? z : 0;
            k.b2 = hasLook;
            k.f1 = hasLook ? yaw : 0.0F;
            k.f2 = hasLook ? pitch : 0.0F;
            k.b3 = onGround;
            return k;
        }

        static Pk confirm(int id) {
            Pk k = new Pk(CONFIRM);
            k.b = id;
            return k;
        }

        static Pk offhand(int kind, int item, int use, int x) {
            Pk k = new Pk(OFFHAND);
            k.b = kind;
            k.itemId = item;
            k.c = use;
            k.d = x;
            return k;
        }

        static Pk input(int flags) {
            Pk k = new Pk(INPUT);
            k.b = flags;
            return k;
        }

        static Pk useRotation(double x, double y, double z, float yaw, float pitch, boolean onGround) {
            Pk k = flying(true, x, y, z, true, yaw, pitch, onGround);
            Pk u = new Pk(USE_ROTATION);
            u.x = k.x;
            u.y = k.y;
            u.z = k.z;
            u.f1 = k.f1;
            u.f2 = k.f2;
            u.b3 = onGround;
            return u;
        }

        static Pk tx(int window, short id, boolean accepted) {
            Pk k = new Pk(TX);
            k.b = window;
            k.a = id;
            k.b1 = accepted;
            return k;
        }

        static Pk keepAlive(long id) {
            Pk k = new Pk(KEEPALIVE);
            k.a = id;
            return k;
        }

        static Pk attack(int id) {
            Pk k = new Pk(ATTACK);
            k.b = id;
            return k;
        }

        static Pk interact(int id, boolean at, float x, float y, float z) {
            Pk k = new Pk(INTERACT);
            k.b = id;
            k.b1 = at;
            k.f1 = x;
            k.f2 = y;
            k.f3 = z;
            return k;
        }

        static Pk place(int x, int y, int z, int face, int cx, int cy, int cz, int item) {
            Pk k = new Pk(PLACE);
            k.b = x;
            k.c = y;
            k.d = z;
            k.e = face;
            k.g = (cx & 0xFF) << 16 | (cy & 0xFF) << 8 | (cz & 0xFF);
            k.f1 = cx / 16.0F;
            k.f2 = cy / 16.0F;
            k.f3 = cz / 16.0F;
            k.itemId = item;
            return k;
        }

        /** Where the click met the block. */
        Pk point(Hit hit) {
            f1 = (float) (hit.hx - hit.x);
            f2 = (float) (hit.hy - hit.y);
            f3 = (float) (hit.hz - hit.z);
            return this;
        }

        static Pk use(int item, int kind) {
            Pk k = new Pk(USE);
            k.itemId = item;
            k.b = kind;
            return k;
        }

        static Pk dig(int action, int x, int y, int z, int face, boolean target) {
            Pk k = new Pk(DIG);
            k.a = action;
            k.b = x;
            k.c = y;
            k.d = z;
            k.e = face;
            k.b1 = target;
            k.blockId = DIRT_ID;
            return k;
        }

        static Pk held(int slot) {
            Pk k = new Pk(HELD);
            k.b = slot;
            return k;
        }

        static Pk abilities(int flags) {
            Pk k = new Pk(ABILITIES);
            k.b = flags;
            return k;
        }

        static Pk swing() {
            return new Pk(SWING);
        }

        static Pk action(int action) {
            Pk k = new Pk(ACTION);
            k.a = action;
            k.b = SELF;
            return k;
        }

        static Pk click(int window, int slot, int button, int mode, int action, int item) {
            Pk k = new Pk(CLICK);
            k.b = window;
            k.c = slot;
            k.d = button;
            k.e = mode;
            k.g = action;
            k.itemId = item;
            return k;
        }

        static Pk close(int window) {
            Pk k = new Pk(CLOSE);
            k.b = window;
            return k;
        }

        static Pk status(int action) {
            Pk k = new Pk(STATUS);
            k.b = action;
            return k;
        }

        /** Not a packet: the server's block change after a placement, written right after it. */
        static Pk block(int x, int y, int z, int state) {
            Pk k = new Pk(BLOCK);
            k.b = x;
            k.c = y;
            k.d = z;
            k.e = state;
            return k;
        }
    }

    private long upSentLast;

    private void send(long sentAt, Pk k) {
        if (k.type == Pk.FLY) {
            if (k.b1) {
                viaX = k.x;
                viaY = k.y;
                viaZ = k.z;
            }
            viaGround = k.b3;
            k.a = sentSprint ? 1 : 0;
            k.b = (keySneaks ? (sentKeys & InputKeys.SHIFT) != 0 : sentSneak) ? 1 : 0;
            k.c = sentKeys;
        }
        if (onModern && (k.type == Pk.PLACE || k.type == Pk.USE || k.type == Pk.DIG
                && (k.a == ConnectionEvents.DIG_START || k.a == ConnectionEvents.DIG_FINISH) || k.type == Pk.OFFHAND
                && (k.b == ConnectionEvents.OFFHAND_USE || k.b == ConnectionEvents.OFFHAND_USE_ON))) {
            k.sequence = ++predictions; // MultiPlayerGameMode.startPrediction
        }
        sendAt(sentAt, k);
    }

    private void sendAt(long sentAt, Pk k) {
        upSentLast = Math.max(upSentLast, sentAt);
        long arrive = Math.max(sentAt + upBase + (upJitter > 0 ? (long) (r.nextDouble() * upJitter) : 0L), upLast + 1);
        if (mode == Mode.VANILLA && arrive > stallUntil && r.nextInt(rough ? 20_000 / ROUGH : 20_000) == 0) {
            // A lost segment (TCP resend): the packets behind it arrive together.
            stallUntil = arrive + (200 + r.nextInt(600)) * MS;
            condition(arrive, stallUntil, C_UP_STALL, (stallUntil - arrive) / MS);
        }
        arrive = viaPair ? upLast + 1 : Math.max(arrive, stallUntil);
        viaPair = false;
        upLast = arrive;
        upQueued++;
        if (mode == Mode.CHAOS) {
            // Not TCP: the stream itself broken now and then (a packet dropped, sent twice, or swapped with the one
            // queued before it; arrival times keep their order).
            int fault = r.nextInt(300);
            if (fault == 0) {
                return;
            }
            if (fault == 1 && upSize > 0) {
                int prev = (upHead + upSize - 1) & (QUEUE - 1);
                Object before = upPacket[prev];
                upPacket[prev] = k;
                queueUp(arrive, before);
                return;
            }
            if (fault == 2) {
                queueUp(arrive, k);
            }
        }
        queueUp(arrive, k);
    }

    private void queueUp(long arrive, Object k) {
        if (upSize == QUEUE) {
            // Full: hand the oldest over (it is long due).
            write(upPacket[upHead], upAt[upHead]);
            upHead = (upHead + 1) & (QUEUE - 1);
            upSize--;
        }
        int i = (upHead + upSize) & (QUEUE - 1);
        upAt[i] = arrive;
        upPacket[i] = k;
        upSize++;
    }

    /** The translator's idle task ({@link #fill}): its next run, when it next writes, and the client's last ground. */
    private long fillPoll;
    private long nextFill = Long.MAX_VALUE;
    private boolean fillGround;

    /**
     * ViaVersion's {@code ViaIdleThread} up to {@code until}: every 50 ms, a status-only packet with the client's last
     * ground if no packet of the connection is ahead of its 20 per second ({@code MovementTracker}: every flying packet,
     * the client's or its own, moves the next one on by 50 ms, at most 20 behind).
     */
    private void fill(long until) {
        if (nextFill == Long.MAX_VALUE) {
            return;
        }
        for (; fillPoll <= until; fillPoll += TICK) {
            if (nextFill <= fillPoll) {
                written = Math.max(fillPoll, written);
                shownAt = -1;
                sink.clientFlying(written, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, fillGround);
                count(K_FLYING);
                nextFill(fillPoll);
            }
        }
    }

    private void nextFill(long now) {
        nextFill = Math.max(nextFill + TICK, now - 20L * TICK);
    }

    private void flushUp(long until) {
        while (upSize > 0 && upAt[upHead] <= until) {
            if (fills) {
                fill(upAt[upHead]);
            }
            write(upPacket[upHead], upAt[upHead]);
            upPacket[upHead] = null;
            upHead = (upHead + 1) & (QUEUE - 1);
            upSize--;
        }
    }

    private long written;

    private void write(Object o, long at) {
        Pk k = (Pk) o;
        upWritten++;
        long t = Math.max(at, written);
        written = t;
        if (onModern && writeModern(k, t)) {
            return;
        }
        switch (k.type) {
            case Pk.FLY:
                if (bridgeStops(k)) {
                    count(K_CHAOS);
                    break;
                }
                shownAt = k.tick;
                sink.clientFlying(t, k.b1, k.x, k.y, k.z, k.b2, k.f1, k.f2, k.b3);
                if (core != null) {
                    compareState(k, t);
                }
                if (fills) {
                    if (nextFill == Long.MAX_VALUE) {
                        nextFill = t;
                        fillPoll = t + r.nextInt((int) TICK);
                    }
                    nextFill(t);
                    fillGround = k.b3;
                }
                count(k.b1 ? (k.b2 ? K_POS_LOOK : K_POS) : (k.b2 ? K_LOOK : K_FLYING));
                break;
            case Pk.TX:
                sink.clientTransaction(t, k.b, (short) k.a, k.b1);
                count(K_TX);
                break;
            case Pk.KEEPALIVE:
                sink.clientKeepAlive(t, k.a);
                count(K_KEEPALIVE);
                break;
            case Pk.ATTACK:
                sink.clientAttack(t, k.b);
                count(K_ATTACK);
                break;
            case Pk.INTERACT:
                sink.clientInteractEntity(t, k.b, k.b1, k.f1, k.f2, k.f3);
                count(K_INTERACT);
                break;
            case Pk.PLACE:
                sink.clientRawFields(t, ConnectionEvents.RAW_PLACE, k.e, k.b, k.c, k.d, k.g);
                sink.clientBlockPlace(t, k.e);
                sink.placeTarget(t, k.b, k.c, k.d, k.g >>> 16 & 0xFF, k.g >>> 8 & 0xFF, k.g & 0xFF);
                count(K_PLACE);
                break;
            case Pk.USE:
                sink.clientRawFields(t, ConnectionEvents.RAW_PLACE, ConnectionEvents.PLACE_FACE_USE_ITEM, -1, -1, -1, 0);
                sink.traceUsedItem(t, k.itemId, 0);
                sink.traceItemUse(t, k.b);
                sink.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
                count(K_USE);
                break;
            case Pk.DIG:
                sink.clientRawFields(t, ConnectionEvents.RAW_DIG, (int) k.a, k.b, k.c, k.d, k.e);
                sink.clientDigging(t, (int) k.a);
                if (k.b1 && (k.a == ConnectionEvents.DIG_START || k.a == ConnectionEvents.DIG_FINISH)) {
                    sink.digTarget(t, k.b, k.c, k.d, k.blockId, k.itemId, k.efficiency);
                }
                count(K_DIG);
                break;
            case Pk.HELD:
                serverSlot = k.b;
                sink.clientHeldItemChange(t, k.b);
                count(K_HELD);
                break;
            case Pk.ABILITIES:
                sink.clientAbilities(t, k.b);
                count(K_ABILITIES);
                break;
            case Pk.SWING:
                sink.clientSwing(t);
                count(K_SWING);
                break;
            case Pk.ACTION:
                sink.clientRawFields(t, ConnectionEvents.RAW_ENTITY_ACTION, (int) k.a, k.b, k.c, 0, 0);
                if (k.a == 5) {
                    sink.clientRidingJump(t, k.c);
                } else if (k.a != 2) {
                    sink.clientEntityAction(t, (int) k.a);
                }
                count(K_ACTION);
                break;
            case Pk.CLICK:
                sink.clientClickAction(t, k.g);
                sink.clientClickedItem(t, k.itemId);
                sink.clientWindowClick(t, k.b, k.c, k.d, k.e);
                count(K_CLICK);
                break;
            case Pk.CLOSE:
                sink.clientCloseWindow(t, k.b);
                count(K_CLOSE);
                break;
            case Pk.STATUS:
                sink.clientStatus(t, k.b);
                if (k.b == ConnectionEvents.STATUS_PERFORM_RESPAWN && serverDead) {
                    respawnAsked = true;
                }
                count(K_STATUS);
                break;
            case Pk.STEER:
                sink.clientSteerVehicle(t, k.f1, k.f2, (k.b & 1) != 0, (k.b & 2) != 0);
                break;
            case Pk.BLOCK:
                sink.traceBlock(t, k.b, k.c, k.d, k.e);
                break;
            case Pk.INPUT:
                input(k.b, t);
                break;
            case Pk.USE_ROTATION:
                if (bridgeStops(k)) {
                    count(K_CHAOS);
                    break;
                }
                sink.clientUseRotation(t, k.x, k.y, k.z, k.f1, k.f2, k.b3);
                count(K_CHAOS);
                break;
            default:
                throw new IllegalStateException("packet " + k.type);
        }
    }

    /**
     * The kernel behind a modern server's bridge: a 1.21.6+ server's makes a sneak action of keys that differ from its
     * state, and that state must be the client's ({@link #compareState}).
     */
    private PlayerContext core;
    /** The last transaction before the last respawn packet. */
    private long respawnSeq = -1L;

    /**
     * PLAYER_INPUT, and the sneak action made of it: by ViaVersion on an older server (SneakStorage: on a modern one the
     * bridge sees it first, on 1.8.8 ViaInputTap reads the keys before), or by the bridge ({@code
     * ModernInboundBridge.input}).
     */
    private void input(int held, long t) {
        boolean shift = (held & InputKeys.SHIFT) != 0;
        boolean via = keySneaks && server < Protocols.V1_21_6 && shift != viaSneaking;
        viaSneaking = shift;
        if (via && onModern) {
            sneakAction(shift, t);
        }
        boolean bridge = server >= Protocols.V1_21_6 && shift != core.self().sneaking();
        if (keys) {
            sink.clientInput(t, held);
            count(K_INPUT);
        }
        if (via && !onModern || bridge) {
            sneakAction(shift, t);
        }
    }

    private void sneakAction(boolean start, long t) {
        sink.clientEntityAction(t, start ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING);
        count(K_ACTION);
    }

    private void compareState(Pk k, long t) {
        SelfState self = core.self();
        if (core.latency().ackedSequence() <= respawnSeq) {
            return; // the old player or the new one: no answer tells yet
        }
        boolean sprintKnown = self.sprintKnown() && !self.keysUnsure();
        if (sprintKnown) {
            stateKnown++;
        }
        String wrong = sprintKnown && self.sprinting() != (k.a != 0) ? "sprint " + self.sprinting()
                : !self.keysUnsure() && self.sneaking() != (k.b != 0) ? "sneak " + self.sneaking()
                : keys && core.keys().inputReported()
                && core.keys().inputKeys() != k.c ? "keys " + core.keys().inputKeys() + " of " + k.c : null;
        if (wrong != null && ++stateErrors == 1) {
            firstStateError = String.format(java.util.Locale.ROOT, "%.3f s: %s", t / 1e9, wrong);
        }
    }

    /** A teleport's answer that is on its way in one packet with the position ({@link Protocols#confirmsWithPosition}). */
    private boolean confirms;
    private int confirmed;

    /** The packets the modern bridge writes otherwise than the 1.8 one ({@code ModernInboundBridge}). */
    private boolean writeModern(Pk k, long t) {
        if (k.sequence != 0 && Math.min(protocol, server) >= Protocols.V1_19) {
            sink.clientBlockSequence(t, k.sequence);
        }
        switch (k.type) {
            case Pk.CONFIRM:
                if (Protocols.confirmsWithPosition(server)) {
                    confirms = true;
                    confirmed = k.b;
                    return true;
                }
                sink.clientTeleportConfirm(t, k.b);
                return true;
            case Pk.HELD:
                sink.traceUsedItem(t, k.b == 0 ? SWORD : k.b == 1 ? DIRT_ID : k.b == 2 ? ConnectionEvents.ITEM_TOTEM : 0, 0);
                sink.clientHeldItemChange(t, k.b);
                count(K_HELD);
                return true;
            case Pk.FLY:
                if (confirms) {
                    confirms = false;
                    sink.clientTeleportConfirm(t, confirmed);
                }
                return false;
            case Pk.OFFHAND:
                if (k.b == ConnectionEvents.OFFHAND_USE_ON && protocol >= Protocols.V1_11) {
                    sink.clientClickPoint(t, true, k.d, k.g, k.blockId, k.e, k.f1, k.f2, k.f3);
                }
                sink.clientOffhand(t, k.b, k.itemId, k.c, k.d, k.g, k.blockId, k.e);
                count(K_OFFHAND);
                return true;
            case Pk.PLACE:
                if (protocol >= Protocols.V1_11) {
                    sink.clientClickPoint(t, false, k.b, k.c, k.d, k.e, k.f1, k.f2, k.f3);
                }
                sink.traceUsedItem(t, k.itemId, 0);
                sink.clientBlockPlace(t, k.e);
                sink.placeTarget(t, k.b, k.c, k.d, k.g >>> 16 & 0xFF, k.g >>> 8 & 0xFF, k.g & 0xFF);
                count(K_PLACE);
                return true;
            case Pk.USE:
                sink.traceUsedItem(t, k.itemId, 0);
                sink.traceItemUse(t, k.b);
                sink.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
                count(K_USE);
                return true;
            case Pk.DIG:
                sink.clientDigging(t, (int) k.a);
                if (k.b1 && (k.a == ConnectionEvents.DIG_START || k.a == ConnectionEvents.DIG_FINISH)) {
                    sink.digTarget(t, k.b, k.c, k.d, -1, Math.max(0, k.itemId), 0);
                }
                count(K_DIG);
                return true;
            case Pk.ACTION:
                if (k.a != 2 && k.a != 5) {
                    sink.clientEntityAction(t, (int) k.a);
                }
                count(K_ACTION);
                return true;
            case Pk.CLICK:
                sink.clientWindowClick(t, k.b, k.c, k.d, k.e);
                count(K_CLICK);
                return true;
            case Pk.STEER:
            case Pk.BLOCK:
                return true; // not read
            case Pk.USE_ROTATION:
                if (!bridgeStops(k)) {
                    sink.clientUseRotation(t, k.x, k.y, k.z, k.f1, k.f2, k.b3);
                }
                return true;
            default:
                return false;
        }
    }

    /**
     * A flying packet the plugin's InboundBridge stops before the context and its trace see it (CrasherD's numbers:
     * a position outside the world, beyond {@code CrasherChecks.MAX_XZ} and {@code MAX_Y}, or a rotation that is not a
     * number): no trace of the plugin carries one, so the fuzzer's does not either. USE_ROTATION carries both too.
     */
    private static boolean bridgeStops(Pk k) {
        boolean pos = k.type == Pk.USE_ROTATION || k.b1;
        boolean look = k.type == Pk.USE_ROTATION || k.b2;
        return pos && !(Math.abs(k.x) <= 3.0E7D && Math.abs(k.z) <= 3.0E7D && Math.abs(k.y) <= 1.0E6D)
                || look && !(Float.isFinite(k.f1) && Float.isFinite(k.f2));
    }

    /** A server packet on its way to the client. */
    private void down(long t, int kind, long a, double b, double c, double d, float yawArg) {
        long arrive = Math.max(t + downBase + (downJitter > 0 ? (long) (r.nextDouble() * downJitter) : 0L),
                downLast + 1);
        if (mode == Mode.VANILLA && arrive > downStallUntil && r.nextInt(rough ? 20_000 / ROUGH : 20_000) == 0) {
            // A lost segment on the way down: the client gets everything behind it together, late.
            downStallUntil = arrive + (200 + r.nextInt(600)) * MS;
            condition(arrive, downStallUntil, C_DOWN_STALL, (downStallUntil - arrive) / MS);
        }
        arrive = Math.max(arrive, downStallUntil);
        downLast = arrive;
        if (downSize == QUEUE) {
            if (mode == Mode.VANILLA) {
                throw new IllegalStateException("downlink queue full: a TCP stream drops nothing");
            }
            downHead = (downHead + 1) & (QUEUE - 1);
            downSize--;
        }
        int i = (downHead + downSize) & (QUEUE - 1);
        downAt[i] = arrive;
        downKind[i] = kind;
        downA[i] = a;
        downB[i] = b;
        downC[i] = c;
        downD[i] = d;
        downYawQ[i] = yawArg;
        downSize++;
    }

    private final float[] downYawQ = new float[QUEUE];

    private void count(int kind) {
        counts[kind]++;
    }

    // =====================================================================================================
    // The world
    // =====================================================================================================

    /** A stone floor with the blocks the client placed; air above. */
    static final class World implements BlockStates {
        private final java.util.HashMap<Long, Integer> changed = new java.util.HashMap<>();
        /** The client's protocol: 1.7 moves by 1.7.10's rules; 1.9+ by its release's where the physics has them. */
        int protocol = Protocols.V1_8;

        @Override
        public boolean legacy() {
            return Protocols.legacy(protocol);
        }

        /** The client's release for {@link PlayerPhysics}' version branches. */
        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            return missing ? 0 : sent(x, y, z);
        }

        /** The client has no chunk of its new world yet. */
        boolean missing;

        @Override
        public boolean columnLoaded(int x, int z) {
            return !missing;
        }

        /** The server's block. */
        int sent(int x, int y, int z) {
            Integer c = changed.get(key(x, y, z));
            if (c != null) {
                return c;
            }
            return y <= 63 ? STONE : 0;
        }

        void set(int x, int y, int z, int state) {
            changed.put(key(x, y, z), state);
        }

        /** No block in the player's box at these feet. */
        boolean empty(double x, double y, double z) {
            for (int bx = PlayerPhysics.floor(x - 0.3D); bx <= PlayerPhysics.floor(x + 0.3D); bx++) {
                for (int bz = PlayerPhysics.floor(z - 0.3D); bz <= PlayerPhysics.floor(z + 0.3D); bz++) {
                    for (int by = PlayerPhysics.floor(y); by <= PlayerPhysics.floor(y + 1.8D); by++) {
                        if (state(bx, by, bz) != 0) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        boolean free(double x, double y, double z) {
            int bx = PlayerPhysics.floor(x);
            int by = PlayerPhysics.floor(y);
            int bz = PlayerPhysics.floor(z);
            for (int i = -1; i <= 1; i++) {
                for (int k = -1; k <= 1; k++) {
                    for (int j = 0; j <= 1; j++) {
                        if (sent(bx + i, by + j, bz + k) != 0) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
        }
    }
}
