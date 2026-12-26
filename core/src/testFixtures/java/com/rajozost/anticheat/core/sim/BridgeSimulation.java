package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;

/**
 * Tick-stepped simulation of one 1.8.9 client building a bridge over the void (or a tower), for the Scaffold, Tower and
 * FastPlace checks end to end, with PredictionA judging the same ticks. Deterministic for a seed.
 *
 * <p>The client is 1.8.9's: {@link PlayerPhysics} moves it; the camera turns by whole mouse counts per frame
 * ({@code EntityRenderer.updateCameraAndRender}: {@code f = sens * 0.6 + 0.2}, {@code f1 = f^3 * 8}, {@code Entity.setAngles}
 * adds {@code counts * f1 * 0.15} as a float, pitch clamped to 90); {@code Minecraft.runTick} picks the block once at
 * the start of the tick ({@code getMouseOver(1.0F)}: from the eye at the end of the previous tick, along the yaw of the
 * previous tick ({@code rotationYawHead}; the live yaw with a mouse-delay fix) and the live pitch, up to 4.5), then
 * right-clicks once per press and once more while the button is held and {@code rightClickDelayTimer} is 0 (4 ticks
 * after every click). A click on a face whose neighbour cell is air and clear of the player places the block on the
 * client at once and sends {@code C08} with the face and the cursor bytes ({@code (int) ((float) (hit - block) * 16)})
 * and a swing; any other click sends a use-item {@code C08} (face 255). Then the move, the sprint and sneak actions and
 * the flying packet as {@code EntityPlayerSP.onUpdateWalkingPlayer} sends them (position after 0.03 or 20 ticks, look
 * only when it changed). The server places the block when the click arrives ({@code traceBlock}) and writes one
 * transaction per tick; ping 50-200 ms round trip with jitter, now and then a stall. A fall into the void is caught by
 * the server with a teleport back onto the bridge.
 *
 * <p>{@link Technique}: how a human builds (sneak bridge, speed bridge with sneak taps, telly bridge, tower) or a
 * Scaffold module ({@link Technique#SCAFFOLD}): the camera stays ahead where the human looks and steers, and the module
 * places under the player with aim computed to the supporting face, turning the look the server sees
 * ({@link Rotations}) and choosing the keys for it ({@link #movefix}). The module's knobs are the red team's.
 */
public final class BridgeSimulation {

    /** How the bridge is built. */
    public enum Technique {
        /** Backwards, looking down at the edge, sneak held at the edge until the block is down (ninja bridge). */
        NINJA,
        /** Backwards, a short sneak tap at each edge (speed bridge). */
        SPEED,
        /** Sprint-jumps forward, flicks round in the air to place under itself, flicks back before landing. */
        TELLY,
        /** Looks down, jumps and places under itself. */
        TOWER,
        /** A Scaffold module places under the player while the camera looks ahead. */
        SCAFFOLD
    }

    /** How the module turns the look the server sees. */
    public enum Rotations {
        /** To the aim for the place tick only (plus {@link #keepTicks}), then straight back to the camera. */
        SNAP,
        /** At most {@link #turnSpeed} degrees per tick to the aim and back to the camera. */
        SMOOTH,
        /** At most {@link #turnSpeed} degrees per tick to the aim, and stays there. */
        KEEP,
        /**
         * Keep rotations as bridging modules aim them ("backwards"): the yaw straight behind the camera and the pitch
         * whose ray meets the outward face of the bridge's last block at one point per block, turned to at most
         * {@link #turnSpeed} degrees per tick and kept between the blocks; the keys follow the camera (movefix) and the
         * hand keeps the camera on the bridge's line. A walking bridge: {@link #keepY}, telly, expand and AirPlace do
         * not apply.
         */
        BACKWARDS
    }

    /** Where on the supporting face the module aims. */
    public enum Aim {
        CENTER,
        /** The point of the face nearest to the eye (kept 0.05 inside its edges). */
        NEAREST,
        /** A random point of the face (kept 0.1 inside its edges). */
        RANDOM
    }

    public static final int SELF = 1;
    private static final long TICK = 50_000_000L;
    private static final long JITTER_STEP = 10_000_000L;
    private static final int STONE = 1 << 4;
    /** White wool: a full cube. */
    public static final int WOOL = 35 << 4;
    /** Bridge level: the blocks are at y 63, the player walks at 64. */
    private static final int LEVEL = 63;
    private static final double REACH = 4.5D;
    private static final float EYE = 1.62F;
    private static final float EYE_SNEAK = 1.62F - 0.08F;
    /** The void: a fall below this is caught by the server (teleport onto the bridge). */
    private static final double VOID_Y = 58.0D;
    private static final int[] DX = {1, 0, -1, 0};
    private static final int[] DZ = {0, 1, 0, -1};

    private final ConnectionEvents sink;
    private final Technique technique;
    private final Random r;
    /** The module's own random numbers (aim offsets): the human stays the same when a knob changes. */
    private final Random mr;
    private final int ticks;

    // ---- module knobs (red team) ---------------------------------------------------------------------------------
    public Rotations rotations = Rotations.SNAP;
    /** Degrees per tick the module turns at most (SMOOTH, KEEP). */
    public double turnSpeed = 180.0D;
    /** Ticks the module holds the aim after a placement before it turns back (SNAP, SMOOTH). */
    public int keepTicks;
    public Aim aim = Aim.NEAREST;
    /** Sprint-jumps and places at the bridge's level (keep-Y). */
    public boolean keepY;
    /** Telly: the module turns to the aim only from this air tick on (0: off); sprint-jumps forward. */
    public int tellyTicks;
    /** Eagle: the human's bridge (NINJA/SPEED) with the sneak pressed exactly while the cell under the player is air. */
    public boolean eagle;
    /** Eagle on this share of the edges (drawn again at each placement); the hand times the others. */
    public double eagleShare;
    /** The module picks the keys for the turned look so the player still moves where the camera points. */
    public boolean movefix = true;
    /** The module sprints: 0 no, 1 as vanilla allows (forward key, no sneak), 2 always (keep sprint). */
    public int sprint = 1;
    /** The module turns in whole mouse steps of the camera's sensitivity ("GCD fix"). */
    public boolean gcdFix;
    /** Share of ticks the human moves the camera a little while the module bridges. */
    public double steer;
    /** Ticks between the module's placements (1: as often as it can). */
    public int placeEvery = 1;
    /** Tower module: a jump again from the block just placed (motion tower). */
    public boolean towerMotion;
    /** Tower module: the jump again from the block just placed on this share of the placements. */
    public double towerMotionChance;
    /**
     * Tower module: on this share of the placements, the feet are moved straight up onto the level above the block just
     * placed (clip/teleport tower: a one-tick rise of up to a block, then the next block at once).
     */
    public double towerClipChance;
    /**
     * The module places up to this many cells ahead of the player ("expand"): it clicks the outer face of the bridge's
     * last block, whatever its own ray would hit.
     */
    public int expand;
    /** The module clicks the empty cell itself (AirPlace); the server puts the block there, as air is replaceable. */
    public boolean airPlace;
    /** The human's held button clicks again after this many ticks: 4 in vanilla, less with FastPlace (then always held). */
    public int clickDelay = 4;
    /**
     * The trace names the boxes the platform read ({@code traceScan}) and only the blocks in them, so a click on air is
     * judged. The boxes reach {@value #SCAN_AHEAD} cells ahead: a cell counts as known 3 s after it was read.
     */
    public boolean scans;
    private static final int SCAN_AHEAD = 24;

    /**
     * SafeWalk (NINJA/SPEED) on this share of the edges (drawn again at each placement): the hand does not sneak there;
     * the module holds the player at the edge as sneaking would ({@code moveEntity}'s edge stop), without the sneak's
     * slower input and without a sneak action.
     */
    public double safewalkShare;
    /**
     * A legit hand that tries the bridge without shift on this share of the edges (NINJA/SPEED, drawn again at each
     * placement): no sneak and nothing that holds it at the edge, so it falls whenever its click misses.
     */
    public double bareEdgeShare;
    /**
     * Silent slot switch on this share of the placing clicks (any technique): the blocks' slot before the click and the
     * hand's slot back after it, in the same tick, or with {@link #slotSpoofLate} at the start of the next tick.
     */
    public double slotSpoofShare;
    public boolean slotSpoofLate;
    /** The hotbar slot the hand holds while {@link #slotSpoofShare} switches to the blocks for a click. */
    private static final int WEAPON_SLOT = 0;
    private static final int BLOCK_SLOT = 1;
    private boolean slotBack;
    private boolean safeEdge;
    private boolean bareEdge;
    /** {@link Rotations#BACKWARDS}: the support the aim point was drawn for, and the point's height on its face. */
    private long keepKey = Long.MIN_VALUE;
    private double keepY0;

    /** Research: one line per tick (null: none). */
    public java.io.PrintStream debug;

    // ---- the client's release (version) ------------------------------------------------------------------------------
    private int protocol = Protocols.V1_8;
    private boolean modern;
    /** 1.21.2+ with ViaVersion 5.13+: every tick ends with a flying packet (the tick end turned into one). */
    private boolean tickEnd;
    private double sneakEye = EYE_SNEAK;
    private boolean headYaw = true;
    private int formula = LookVector.FORMULA_LEGACY;
    private double thresholdSquared = 9.0E-4D;

    // ---- results ---------------------------------------------------------------------------------------------------
    public int placed;
    public int falls;
    public int clicks;
    public int sneakTicks;
    public int airPlacements;
    /** 1.9+: ticks that sent no flying packet. */
    public int skippedTicks;
    private boolean sentGround;
    /** The rotation and position of the tick's clicks (the use-item position-and-look packet). */
    private float useYaw;
    private float usePitch;
    private double useX;
    private double useY;
    private double useZ;

    // ---- the human (from the seed) ---------------------------------------------------------------------------------
    private final float f1;
    private final int fps;
    private final boolean holdButton;
    private final boolean mouseDelayFix;
    private final double pitchBase;
    /** Telly: the share of the way to the look the hand covers per tick when it turns around (0.4-0.65). */
    private final double flickShare;
    /** Telly: the jump key held through the jump (else let go in the air and pressed again on landing). */
    private final boolean holdJump;

    // ---- world ---------------------------------------------------------------------------------------------------
    private final LongIntMap blocks = new LongIntMap();
    private final LongIntMap written = new LongIntMap();
    private int lastWrittenX = Integer.MIN_VALUE;
    private int lastWrittenY;
    private int lastWrittenZ;

    private final BlockStates world = (x, y, z) -> blocks.get(key(x, y, z), 0);

    public BridgeSimulation(long seed, int ticks, Technique technique, ConnectionEvents sink) {
        this.sink = sink;
        this.technique = technique;
        this.ticks = ticks;
        this.r = new Random(seed);
        this.mr = new Random(seed * 31L + 17L);
        float sens = 0.2F + r.nextFloat() * 0.8F;
        float f = sens * 0.6F + 0.2F;
        this.f1 = f * f * f * 8.0F;
        this.fps = 60 + r.nextInt(181);
        this.holdButton = r.nextBoolean();
        this.mouseDelayFix = r.nextInt(3) == 0;
        this.pitchBase = 80.0D + r.nextDouble() * 4.0D;
        this.flickShare = 0.4D + r.nextDouble() * 0.25D;
        this.holdJump = r.nextBoolean();
    }

    /**
     * Builds as a client of {@code protocol} joined through ViaVersion (docs/CLIENT-1.9.md): the release's sneaking eye
     * (1.27 from 1.14), pick rotation (the tick's own from 1.11), look formula (1.13+) and move threshold (2.0E-4 from
     * 1.18.2); a tick that moved less than that, turned nothing and kept its ground sends no flying packet (1.9+;
     * 1.21.2+ with {@code tickEnd} sends a status-only one instead, as ViaVersion 5.13+ writes it for the tick end); and
     * from 1.17 a use-item click comes with the position-and-look packet the client (1.17-1.20.6) or ViaVersion (1.21+)
     * writes before it. Physics, clicks and cursor bytes stay as they are (the same for these blocks in every release;
     * ViaVersion turns the 1.11+ float cursor into {@code (short) (f * 16)}, 1.8's byte).
     */
    public BridgeSimulation version(int protocol, boolean tickEnd) {
        this.protocol = protocol;
        modern = Protocols.newerThan18(protocol);
        this.tickEnd = tickEnd && Protocols.sendsTickEnd(protocol);
        sneakEye = modern ? Protocols.sneakEyeHeight(protocol) : EYE_SNEAK;
        headYaw = !modern || Protocols.picksWithHeadYaw(protocol);
        formula = Protocols.lookFormula(protocol);
        thresholdSquared = modern ? Protocols.movementThresholdSquared(protocol) : 9.0E-4D;
        return this;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int fl(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private boolean solid(int x, int y, int z) {
        return blocks.get(key(x, y, z), 0) != 0;
    }

    private void set(int x, int y, int z, int state) {
        blocks.put(key(x, y, z), state, 0);
    }

    /** Writes every cell around the player not written yet (air too: a cell the trace never named is unknown). */
    private void cover(long nanos, double px, double py, double pz) {
        int cx = fl(px);
        int cy = fl(py);
        int cz = fl(pz);
        if (cx == lastWrittenX && cy == lastWrittenY && cz == lastWrittenZ) {
            return;
        }
        lastWrittenX = cx;
        lastWrittenY = cy;
        lastWrittenZ = cz;
        if (scans) {
            sink.traceScan(nanos, false, cx - 4, cy - 4, cz - 4, cx + 4, cy + 4, cz + 4);
            int ax = cx + DX[dir] * SCAN_AHEAD;
            int az = cz + DZ[dir] * SCAN_AHEAD;
            sink.traceScan(nanos, false, Math.min(cx, ax) - 3, LEVEL - 1, Math.min(cz, az) - 3, Math.max(cx, ax) + 3,
                    LEVEL + 1, Math.max(cz, az) + 3);
        }
        for (int x = cx - 4; x <= cx + 4; x++) {
            for (int z = cz - 4; z <= cz + 4; z++) {
                for (int y = cy - 4; y <= cy + 4; y++) {
                    long k = key(x, y, z);
                    if (written.get(k, 0) == 0 && !(scans && blocks.get(k, 0) == 0)) {
                        written.put(k, 1, 0);
                        sink.traceBlock(nanos, x, y, z, blocks.get(k, 0));
                    }
                }
            }
        }
    }

    // ---- the network ---------------------------------------------------------------------------------------------

    private static final int QUEUE = 64;
    private static final int KIND_TX = 0;
    private static final int KIND_TP = 1;
    private static final int KIND_S20 = 2;
    private static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    private static final long SPRINT_LEAST = 0x881396EA6097278DL;
    /** The client's sprint modifier ({@code setSprinting} on a change, the server's {@code S20} on arrival). */
    private boolean modSprint;
    /** The server's sprint and an {@code S20} its tracker owes at the end of the tick. */
    private boolean srvSprint;
    private boolean s20Dirty;
    private final long[] qTick = new long[QUEUE];
    private final int[] qKind = new int[QUEUE];
    private final int[] qA = new int[QUEUE];
    private final double[] qPos = new double[QUEUE * 3];
    private int qHead;
    private int qSize;
    private long lastDelivery;
    private short tx = -1;

    /** The server's teleport (absolute, pitch 0 then the hand's pitch): written now, applied after the ping. */
    private long teleport(long nextServer, long at, long half, double x, double y, double z, float yaw) {
        long next = serverUntil(nextServer, at, half);
        int whole = Math.round(yaw);
        sink.serverPlayerPosLook(at, x, y, z, whole, 0.0F, 0);
        int qi = (qHead + qSize) % QUEUE;
        qPos[qi * 3] = x;
        qPos[qi * 3 + 1] = y;
        qPos[qi * 3 + 2] = z;
        lastDelivery = queue(KIND_TP, Math.max(lastDelivery, at + half), whole);
        return next;
    }

    private boolean towerDone;
    /** {@link #airPlace}: the block of this tick's click, not in the world's record yet. */
    private boolean airPlaced;

    private long queue(int kind, long at, int a) {
        if (qSize == QUEUE) {
            throw new IllegalStateException("queue full");
        }
        int i = (qHead + qSize) % QUEUE;
        qTick[i] = at;
        qKind[i] = kind;
        qA[i] = a;
        qSize++;
        return at;
    }

    private long serverUntil(long next, long until, long half) {
        while (next <= until) {
            sink.serverTransaction(next, 0, tx, false);
            lastDelivery = queue(KIND_TX, Math.max(lastDelivery, next + half + JITTER_STEP * r.nextInt(4)), tx);
            tx = (short) (tx == -30_000 ? -1 : tx - 1);
            if (s20Dirty) {
                // EntityTrackerEntry: the attribute that setSprinting marked, sent at the end of the server tick.
                s20Dirty = false;
                long[] most = srvSprint ? new long[]{SPRINT_MOST} : new long[0];
                long[] least = srvSprint ? new long[]{SPRINT_LEAST} : new long[0];
                double[] amounts = srvSprint ? new double[]{0.30000001192092896D} : new double[0];
                int[] ops = srvSprint ? new int[]{2} : new int[0];
                sink.serverMovementSpeed(next + 1, 0.10000000149011612D, most, least, amounts, ops);
                lastDelivery = queue(KIND_S20, Math.max(lastDelivery, next + 1 + half), srvSprint ? 1 : 0);
            }
            next += TICK;
        }
        return next;
    }

    // ---- the camera ----------------------------------------------------------------------------------------------

    private float camYaw;
    private float camPitch;

    /** One frame of mouse movement: whole counts, as {@code Entity.setAngles} adds them. */
    private void mouseCounts(int cx, int cy) {
        float f2 = (float) cx * f1;
        float f3 = (float) cy * f1;
        camYaw = (float) ((double) camYaw + (double) f2 * 0.15D);
        camPitch = (float) ((double) camPitch + (double) f3 * 0.15D);
        camPitch = Math.max(-90.0F, Math.min(90.0F, camPitch));
    }

    /** The degrees one mouse count turns. */
    private double step() {
        return (double) f1 * 0.15D;
    }

    /**
     * The frames between two ticks: the hand moves the camera {@code share} of the way to the target per tick (a
     * flick slows as it arrives), with tremor, in whole counts per frame.
     */
    /** Sub-count hand movement the mouse has not reported yet (the sensor keeps the remainder). */
    private double accYaw;
    private double accPitch;

    /**
     * One tick of the hand toward a look: per frame a share of the remaining way at this tick's speed (it varies by
     * about 15 % from tick to tick, a little more in one axis than the other) plus tremor; the mouse reports whole
     * counts and keeps the rest for the next frame.
     */
    private void hand(double wantYaw, double wantPitch, double share, double tremorDeg) {
        int frames = Math.max(1, (int) Math.round(fps / 20.0D + r.nextGaussian() * 0.5D));
        double perFrame = 1.0D - Math.pow(1.0D - Math.min(0.999D, share), 1.0D / frames);
        double s = step();
        double gain = Math.max(0.3D, 1.0D + r.nextGaussian() * 0.15D);
        double gainPitch = gain * Math.max(0.3D, 1.0D + r.nextGaussian() * 0.1D);
        for (int k = 0; k < frames; k++) {
            double ey = wrap(wantYaw - camYaw);
            double ep = wantPitch - camPitch;
            accYaw += (ey * perFrame * gain + r.nextGaussian() * tremorDeg / Math.sqrt(frames)) / s;
            accPitch += (ep * perFrame * gainPitch + r.nextGaussian() * tremorDeg / Math.sqrt(frames)) / s;
            int cx = (int) accYaw;
            int cy = (int) accPitch;
            accYaw -= cx;
            accPitch -= cy;
            mouseCounts(cx, cy);
        }
    }

    private static double wrap(double d) {
        d %= 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    /**
     * The yaw a human aims along the bridge: at a point two blocks past the last block on the bridge's centre line, so
     * a sideways drift is steered back.
     */
    private double lineYaw(PlayerPhysics p) {
        double tx = lastX + 0.5D + DX[dir] * 2.0D;
        double tz = lastZ + 0.5D + DZ[dir] * 2.0D;
        double yaw = Math.toDegrees(Math.atan2(tz - p.z, tx - p.x)) - 90.0D;
        return camYaw + wrap(yaw - camYaw);
    }

    /** The face of a block that points along direction {@code dir} (5 east, 3 south, 4 west, 2 north). */
    private static final int[] OUTWARD_FACE = {5, 3, 4, 2};

    /** The yaw looking along direction {@code dir} (0 +x, 1 +z, 2 -x, 3 -z). */
    private static double yawOf(int dir) {
        return dir == 0 ? -90.0D : dir == 1 ? 0.0D : dir == 2 ? 90.0D : 180.0D;
    }

    // ---- the pick ------------------------------------------------------------------------------------------------

    /** Result of the last {@link #pick}: block, face, hit point; {@code pickHit} false on a miss. */
    private boolean pickHit;
    private int pickX;
    private int pickY;
    private int pickZ;
    private int pickFace;
    private double hitX;
    private double hitY;
    private double hitZ;
    private final Vec3 look = new Vec3();

    /**
     * {@code Entity.rayTrace(4.5, 1.0F)}: the first full block along the ray, its entered face and hit point, with
     * {@code Block.collisionRayTrace}'s arithmetic ({@code Vec3.getIntermediateWith*Value}, the nearest of the six; on a
     * tie the first in its order west, east, down, up, north, south, as at an exact corner).
     */
    private boolean pick(double ex, double ey, double ez, float yaw, float pitch) {
        LookVector.variant(formula, 0, yaw, pitch, look);
        double tx = ex + look.x * REACH;
        double ty = ey + look.y * REACH;
        double tz = ez + look.z * REACH;
        pickHit = false;
        double best = Double.MAX_VALUE;
        for (int x = fl(Math.min(ex, tx)); x <= fl(Math.max(ex, tx)); x++) {
            for (int y = fl(Math.min(ey, ty)); y <= fl(Math.max(ey, ty)); y++) {
                for (int z = fl(Math.min(ez, tz)); z <= fl(Math.max(ez, tz)); z++) {
                    if (!solid(x, y, z)) {
                        continue;
                    }
                    double sx = ex - x;
                    double sy = ey - y;
                    double sz = ez - z;
                    double dx = tx - x - sx;
                    double dy = ty - y - sy;
                    double dz = tz - z - sz;
                    for (int f = 0; f < 6; f++) {
                        int face = PICK_ORDER[f];
                        int axis = face >> 1; // 0 y, 1 z, 2 x
                        double plane = (face & 1) == 0 ? 0.0D : 1.0D;
                        double d = axis == 0 ? dy : axis == 1 ? dz : dx;
                        if (d * d < 1.0E-7D) {
                            continue;
                        }
                        double k = (plane - (axis == 0 ? sy : axis == 1 ? sz : sx)) / d;
                        if (k < 0.0D || k > 1.0D) {
                            continue;
                        }
                        double hx = sx + dx * k;
                        double hy = sy + dy * k;
                        double hz = sz + dz * k;
                        boolean inside = axis == 0 ? hx >= 0 && hx <= 1 && hz >= 0 && hz <= 1
                                : axis == 1 ? hx >= 0 && hx <= 1 && hy >= 0 && hy <= 1
                                : hy >= 0 && hy <= 1 && hz >= 0 && hz <= 1;
                        if (!inside) {
                            continue;
                        }
                        double dist = (hx - sx) * (hx - sx) + (hy - sy) * (hy - sy) + (hz - sz) * (hz - sz);
                        if (dist < best) {
                            best = dist;
                            pickHit = true;
                            pickX = x;
                            pickY = y;
                            pickZ = z;
                            // Block face ids: 0 down, 1 up, 2 north (-z), 3 south (+z), 4 west (-x), 5 east (+x).
                            pickFace = face;
                            hitX = hx + x;
                            hitY = hy + y;
                            hitZ = hz + z;
                        }
                    }
                }
            }
        }
        return pickHit;
    }

    /** {@code Block.collisionRayTrace}'s order of the faces (minX, maxX, minY, maxY, minZ, maxZ). */
    private static final int[] PICK_ORDER = {4, 5, 0, 1, 2, 3};

    private static int faceDx(int face) {
        return face == 4 ? -1 : face == 5 ? 1 : 0;
    }

    private static int faceDy(int face) {
        return face == 0 ? -1 : face == 1 ? 1 : 0;
    }

    private static int faceDz(int face) {
        return face == 2 ? -1 : face == 3 ? 1 : 0;
    }

    /** True if a block in the cell would not overlap the player's box ({@code World.canBlockBePlaced}). */
    private static boolean clear(PlayerPhysics p, int x, int y, int z) {
        double h = PlayerPhysics.HALF_WIDTH;
        return !(p.x + h > x && p.x - h < x + 1 && p.z + h > z && p.z - h < z + 1 && p.y + PlayerPhysics.HEIGHT > y
                && p.y < y + 1);
    }

    // ---- one run -------------------------------------------------------------------------------------------------

    private int dir;
    private int lastX;
    private int lastY;
    private int lastZ;
    private int segmentLeft;
    /** Tower: layers left in this tower. */
    private int layersLeft;

    public void run() {
        long nanos = 1_000_000_000L;
        sink.serverJoinGame(nanos, SELF);
        if (modern) {
            sink.clientVersion(nanos, protocol);
            if (tickEnd) {
                sink.clientTickEnd(nanos);
            }
        }
        sink.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        sink.serverHealth(nanos, 20.0F, 20);
        // The start: a 5 x 5 stone platform at the bridge's level.
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                set(x, LEVEL, z, STONE);
            }
        }
        dir = r.nextInt(4);
        lastX = 2 * DX[dir];
        lastY = LEVEL;
        lastZ = 2 * DZ[dir];
        segmentLeft = 20 + r.nextInt(40);
        layersLeft = 6 + r.nextInt(10);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.y = LEVEL + 1.0D;
        p.z = 0.5D;
        p.onGround = true;
        cover(nanos, p.x, p.y, p.z);
        boolean backwards = technique == Technique.NINJA || technique == Technique.SPEED;
        camYaw = (float) (yawOf(backwards ? (dir + 2) % 4 : dir) + r.nextGaussian() * 5.0D);
        camPitch = backwards || technique == Technique.TOWER ? (float) pitchBase : 25.0F;
        float sentYaw = camYaw;
        float sentPitch = camPitch;
        float reportedYaw = Float.NaN;
        float reportedPitch = Float.NaN;
        double reportedX = Double.NaN;
        double reportedY = 0;
        double reportedZ = 0;
        int positionTicks = 0;
        sentGround = p.onGround;
        boolean sentSprint = false;
        boolean sentSneak = false;
        boolean sneak = false;
        int rightClickDelay = 0;
        // Ping: half of a round trip of 50-200 ms each way, plus up to 30 ms of jitter per packet (kept in order).
        long half = (1 + r.nextInt(4)) * TICK / 2;
        double clientT = nanos;
        long nextServer = nanos + TICK;
        long lastArrival = nanos;
        long stallUntil = 0;
        // Human state.
        double stance = r.nextGaussian() * 2.0D;
        double sneakAt = -0.2D;
        int unsneakAfter = 2;
        int sinceStepPlace = -1;
        int pressIn = -1;
        boolean eagleEdge = eagleShare > 0.0D && mr.nextDouble() < eagleShare;
        safeEdge = safewalkShare > 0.0D && mr.nextDouble() < safewalkShare;
        bareEdge = bareEdgeShare > 0.0D && mr.nextDouble() < bareEdgeShare;
        // Backward bridging: a hand stuck at the edge with no face in the crosshair looks steeper until it has one.
        double pitchAdj = 0.0D;
        int stuck = 0;
        boolean lastValid = false;
        int airTicks = 0;
        boolean turned = false;
        boolean turnDone = false;
        boolean jumped = false;
        boolean jumpKey = false;
        int jumpWait = -1;
        int turnAt = 1 + r.nextInt(2);
        double aimYawErr = 0.0D;
        double aimPitchErr = 0.0D;
        // Module state.
        boolean override = false;
        float srvYaw = camYaw;
        float srvPitch = camPitch;
        int keepLeft = 0;
        int placeWait = 0;
        boolean awaitingTeleport = false;
        for (int i = 0; i < ticks; i++) {
            clientT += TICK;
            long now = (long) clientT;
            if (now >= stallUntil && r.nextInt(1500) == 0) {
                stallUntil = now + half + (300 + r.nextInt(1200)) * 1_000_000L;
            }
            long at = Math.max(Math.max(lastArrival + 4, now + half + JITTER_STEP * r.nextInt(4)), stallUntil);
            lastArrival = at;
            nextServer = serverUntil(nextServer, at, half);
            // Packets that arrived are handled before the tick (a transaction answered at once, a teleport applied).
            while (qSize > 0 && qTick[qHead] <= now) {
                if (qKind[qHead] == KIND_TX) {
                    sink.clientTransaction(at, 0, (short) qA[qHead], true);
                } else if (qKind[qHead] == KIND_S20) {
                    // NetHandlerPlayClient.handleEntityProperties: the modifiers become the server's, sprint included.
                    modSprint = qA[qHead] == 1;
                } else {
                    // NetHandlerPlayClient.handlePlayerPosLook (absolute): position and look, no motion, answered at
                    // once.
                    p.x = qPos[qHead * 3];
                    p.y = qPos[qHead * 3 + 1];
                    p.z = qPos[qHead * 3 + 2];
                    camYaw = (float) qA[qHead] % 360.0F; // Entity.setPositionAndRotation
                    p.motionX = 0.0D;
                    p.motionY = 0.0D;
                    p.motionZ = 0.0D;
                    p.onGround = false;
                    camPitch = 0.0F;
                    override = false;
                    srvYaw = camYaw;
                    srvPitch = camPitch;
                    sentYaw = camYaw;
                    sentPitch = camPitch;
                    // NetHandlerPlayClient.handlePlayerPosLook answers at once and leaves lastReportedPos, the
                    // last reported look and positionUpdateTicks alone: the next tick sends its position again.
                    sink.clientFlying(at, true, p.x, p.y, p.z, true, camYaw, camPitch, false);
                    awaitingTeleport = false;
                }
                qHead = (qHead + 1) % QUEUE;
                qSize--;
            }
            if (rightClickDelay > 0) {
                rightClickDelay--;
            }
            if (slotBack) {
                // PlayerControllerMP.updateController at the tick's start (syncCurrentPlayItem).
                slotBack = false;
                sink.clientHeldItemChange(at, WEAPON_SLOT);
            }
            float prevSentYaw = sentYaw;
            double edge = (p.x - (lastX + 0.5D)) * DX[dir] + (p.z - (lastZ + 0.5D)) * DZ[dir] - 0.5D;
            boolean underAir = !solid(fl(p.x), fl(p.y - 1.0D), fl(p.z));
            // ---- the hand: camera, keys, clicks ----
            int forward = 0;
            int strafe = 0;
            boolean jump = false;
            boolean wantSprint = false;
            int presses = 0;
            boolean held = false;
            switch (technique) {
                case NINJA:
                case SPEED: {
                    double wantYaw = lineYaw(p) + 180.0D + stance;
                    stuck = lastValid ? 0 : (sneak || safeEdge) && edge > 0.1D ? stuck + 1 : stuck;
                    if (stuck > 3) {
                        // The top face in the crosshair: look steeper; nothing (the ray passes under): flatter.
                        pitchAdj = pickHit && pickFace == 1 ? Math.min(pitchAdj + 0.4D, 6.0D)
                                : Math.max(pitchAdj - 0.4D, -6.0D);
                    }
                    hand(wantYaw, pitchBase + pitchAdj + r.nextGaussian() * 0.3D, 0.25D, 0.15D);
                    forward = -1;
                    boolean speed = technique == Technique.SPEED;
                    if (sinceStepPlace >= 0) {
                        sinceStepPlace++;
                    }
                    if (eagle || eagleEdge) {
                        // The module: sneak exactly while the cell under the player (last position) is air.
                        sneak = underAir;
                    } else if (!sneak) {
                        // The hand sneaks ahead of the edge it will reach with this tick's step.
                        if (sinceStepPlace < 0 && edge + 0.2D > sneakAt) {
                            sneak = true;
                        }
                    } else if (sinceStepPlace >= unsneakAfter) {
                        sneak = false;
                        sinceStepPlace = -1;
                        unsneakAfter = speed ? r.nextInt(2) : 1 + r.nextInt(5);
                        sneakAt = speed ? -0.15D + r.nextDouble() * 0.1D : -0.35D + r.nextDouble() * 0.3D;
                    }
                    if (safeEdge || bareEdge) {
                        // The module stops at this edge, or the hand tries it without: no shift key for it.
                        sneak = false;
                        sinceStepPlace = -1;
                    }
                    held = holdButton || clickDelay < 4;
                    break;
                }
                case TELLY: {
                    boolean air = !p.onGround;
                    airTicks = air ? airTicks + 1 : 0;
                    if (!air) {
                        jumped = false;
                        turned = false;
                        turnDone = false;
                    }
                    // Around after the jump, once the body is past the end of the bridge; forward again before landing.
                    if (air && jumped && !turned && !turnDone && airTicks >= turnAt && edge > 0.0D) {
                        turned = true;
                        turnDone = true;
                    }
                    // Forward again once the bridge reaches past the body (the face is then out of sight), or late in
                    // the fall.
                    if (turned && (edge < -0.1D || p.motionY < -0.45D)) {
                        turned = false;
                    }
                    double wantYaw;
                    double wantPitch;
                    if (turned) {
                        // The crosshair on the outward face of the last block.
                        double eye = p.y + EYE;
                        double fx = lastX + 0.5D + DX[dir] * 0.5D - p.x;
                        double fy = LEVEL + 0.5D - eye;
                        double fz = lastZ + 0.5D + DZ[dir] * 0.5D - p.z;
                        wantYaw = camYaw + wrap(Math.toDegrees(Math.atan2(fz, fx)) - 90.0D - camYaw) + aimYawErr;
                        wantPitch = -Math.toDegrees(Math.atan2(fy, Math.sqrt(fx * fx + fz * fz))) + aimPitchErr;
                    } else {
                        wantYaw = lineYaw(p) + stance;
                        wantPitch = 20.0D;
                        aimYawErr = r.nextGaussian() * 2.0D;
                        aimPitchErr = r.nextGaussian() * 2.0D;
                    }
                    hand(wantYaw, wantPitch, turned || camPitch > 30.0F ? flickShare : 0.5D, 0.3D);
                    forward = 1;
                    wantSprint = true;
                    // The jump key: pressed at the edge of the bridge (a reaction of 0-2 ticks after landing when it
                    // was let go), held through the jump by some players.
                    boolean atEdge = edge > -0.35D;
                    if (!jumpKey && p.onGround && atEdge) {
                        jumpWait = jumpWait < 0 ? r.nextInt(3) : jumpWait - 1;
                        jumpKey = jumpWait == 0;
                    } else if (jumpKey && air && !holdJump) {
                        jumpKey = false;
                        jumpWait = -1;
                    } else if (jumpKey && !atEdge && p.onGround) {
                        jumpKey = false;
                        jumpWait = -1;
                    }
                    jump = jumpKey;
                    jumped |= jump && p.onGround;
                    held = false;
                    break;
                }
                case TOWER: {
                    hand(camYaw, 89.0D + r.nextDouble() * 2.0D, 0.5D, 0.1D);
                    jump = true;
                    held = (holdButton || clickDelay < 4) && !towerMotion && towerMotionChance <= 0.0D && towerClipChance <= 0.0D;
                    break;
                }
                default: {
                    // SCAFFOLD: the camera ahead, steered now and then; under backwards rotations the hand keeps the
                    // camera on the bridge's line (no turned look ever brings the player back to it).
                    if (rotations == Rotations.BACKWARDS) {
                        hand(lineYaw(p), 25.0D + r.nextGaussian() * 0.3D, 0.25D, 0.15D);
                    } else if (steer > 0.0D && r.nextDouble() < steer) {
                        mouseCounts(r.nextInt(7) - 3, r.nextInt(5) - 2);
                    }
                    forward = 1;
                    wantSprint = sprint > 0;
                    jump = (keepY || tellyTicks > 0) && p.onGround && rotations != Rotations.BACKWARDS;
                    break;
                }
            }
            // ---- the module: target, aim, server look, placement ----
            boolean modulePlaced = false;
            boolean placeNow = false;
            int supX = 0;
            int supY = 0;
            int supZ = 0;
            int supFace = -1;
            float aimYaw = srvYaw;
            float aimPitch = srvPitch;
            if (technique == Technique.SCAFFOLD) {
                airTicks = p.onGround ? 0 : airTicks + 1;
                int ty = keepY || tellyTicks > 0 ? LEVEL : fl(p.y) - 1;
                int tx = fl(p.x);
                int tz = fl(p.z);
                boolean need = !solid(tx, ty, tz) && clear(p, tx, ty, tz);
                for (int k = 1; k <= expand && !need; k++) {
                    tx = fl(p.x) + DX[dir] * k;
                    tz = fl(p.z) + DZ[dir] * k;
                    need = !solid(tx, ty, tz) && clear(p, tx, ty, tz);
                }
                boolean keepAim = rotations == Rotations.BACKWARDS;
                if (keepAim) {
                    // Keep rotations: the look stays on the outward face of the bridge's last block, the next block's
                    // support, from before the edge (it is placed as soon as the ray finds that face).
                    int nx = lastX + DX[dir];
                    int nz = lastZ + DZ[dir];
                    need = false;
                    if (!solid(nx, LEVEL, nz) && clear(p, nx, LEVEL, nz)) {
                        supX = lastX;
                        supY = LEVEL;
                        supZ = lastZ;
                        supFace = OUTWARD_FACE[dir];
                    }
                }
                if (need && airPlace) {
                    supX = tx;
                    supY = ty;
                    supZ = tz;
                    supFace = 1;
                } else if (need) {
                    // The supporting face: the cell behind along the bridge, else any solid neighbour.
                    int[] order = {(dir + 2) % 4, (dir + 1) % 4, (dir + 3) % 4, dir};
                    for (int o : order) {
                        int sx = tx + DX[o];
                        int sz = tz + DZ[o];
                        if (solid(sx, ty, sz)) {
                            supX = sx;
                            supY = ty;
                            supZ = sz;
                            supFace = o == 0 ? 4 : o == 1 ? 2 : o == 2 ? 5 : 3;
                            break;
                        }
                    }
                }
                double eyeY = p.y + (sentSneak ? sneakEye : EYE);
                boolean allowed = tellyTicks <= 0 || airTicks >= tellyTicks;
                if (supFace >= 0 && allowed) {
                    double[] pt = aimPoint(p.x, eyeY, p.z, supX, supY, supZ, supFace);
                    double dx = pt[0] - p.x;
                    double dy = pt[1] - eyeY;
                    double dz = pt[2] - p.z;
                    float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
                    float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                    aimYaw = srvYaw + (float) wrap(yaw - srvYaw);
                    aimPitch = Math.max(-90.0F, Math.min(90.0F, pitch));
                }
                if (keepAim) {
                    // "Backwards" rotations: the yaw straight behind the camera, the pitch the one whose ray meets the
                    // support's outward face at the aim point's height (one point per block), from beyond its plane.
                    if (keepKey != key(lastX, LEVEL, lastZ)) {
                        keepKey = key(lastX, LEVEL, lastZ);
                        keepY0 = aimPoint(p.x, eyeY, p.z, lastX, LEVEL, lastZ, OUTWARD_FACE[dir])[1];
                    }
                    aimYaw = srvYaw + (float) wrap(camYaw + 180.0F - srvYaw);
                    double plane = DX[dir] != 0 ? lastX + (DX[dir] > 0 ? 1 : 0) : lastZ + (DZ[dir] > 0 ? 1 : 0);
                    double beyond = ((DX[dir] != 0 ? p.x : p.z) - plane) * (DX[dir] != 0 ? DX[dir] : DZ[dir]);
                    // Until its plane is behind the eye no ray meets the face: the pitch of the last block is held.
                    aimPitch = beyond > 0.01D ? (float) Math.toDegrees(Math.atan2(eyeY - keepY0, beyond))
                            : override ? srvPitch : 82.0F;
                }
                float goalYaw;
                float goalPitch;
                boolean toAim = supFace >= 0 && allowed || keepLeft > 0
                        || (rotations == Rotations.KEEP || rotations == Rotations.BACKWARDS) && override;
                if (toAim) {
                    goalYaw = supFace >= 0 && allowed ? aimYaw : srvYaw;
                    goalPitch = supFace >= 0 && allowed ? aimPitch : srvPitch;
                } else {
                    goalYaw = srvYaw + (float) wrap(camYaw - srvYaw);
                    goalPitch = camPitch;
                }
                float fromYaw = override ? srvYaw : camYaw;
                float fromPitch = override ? srvPitch : camPitch;
                double limit = rotations == Rotations.SNAP ? 360.0D : turnSpeed;
                double dyaw = wrap(goalYaw - fromYaw);
                double dpitch = goalPitch - fromPitch;
                double len = Math.sqrt(dyaw * dyaw + dpitch * dpitch);
                if (!toAim && len <= limit) {
                    // Back at the camera: the module lets go, the client sends the camera's own look again.
                    override = false;
                    srvYaw = camYaw;
                    srvPitch = camPitch;
                } else {
                    double k = len <= limit ? 1.0D : limit / len;
                    float ny = (float) (fromYaw + dyaw * k);
                    float np = (float) (fromPitch + dpitch * k);
                    if (gcdFix) {
                        double s = step();
                        ny = fromYaw + (float) (Math.round((ny - fromYaw) / s) * s);
                        np = fromPitch + (float) (Math.round((np - fromPitch) / s) * s);
                    }
                    srvYaw = ny;
                    srvPitch = Math.max(-90.0F, Math.min(90.0F, np));
                    override = true;
                }
                if (keepLeft > 0) {
                    keepLeft--;
                }
                if (placeWait > 0) {
                    placeWait--;
                }
                if (supFace >= 0 && allowed && placeWait == 0 && (expand > 0 || airPlace)) {
                    // Click packets built by hand: the aim point, not what a ray would hit.
                    double[] pt = aimPoint(p.x, eyeY, p.z, supX, supY, supZ, supFace);
                    pickHit = true;
                    pickX = supX;
                    pickY = supY;
                    pickZ = supZ;
                    pickFace = supFace;
                    hitX = pt[0];
                    hitY = pt[1];
                    hitZ = pt[2];
                    placeNow = true;
                } else if (supFace >= 0 && allowed && placeWait == 0 && pick(p.x, eyeY, p.z, srvYaw, srvPitch)
                        && pickX == supX && pickY == supY && pickZ == supZ && pickFace == supFace) {
                    // The module's own ray along the look it sends this tick.
                    placeNow = true;
                }
            }
            float yawNow = override ? srvYaw : camYaw;
            float pitchNow = override ? srvPitch : camPitch;
            useYaw = yawNow;
            usePitch = pitchNow;
            useX = Protocols.useCarriesRotation(protocol) && !Double.isNaN(reportedX) ? reportedX : p.x;
            useY = Protocols.useCarriesRotation(protocol) && !Double.isNaN(reportedX) ? reportedY : p.y;
            useZ = Protocols.useCarriesRotation(protocol) && !Double.isNaN(reportedX) ? reportedZ : p.z;
            // ---- clicks (Minecraft.runTick: the pick first, then the presses and the held button) ----
            if (placeNow) {
                // The module's click: its own ray's block, face and point.
                clickOnce(at, p, true);
                modulePlaced = true;
                keepLeft = keepTicks;
                placeWait = placeEvery;
            } else if (technique != Technique.SCAFFOLD) {
                double eyeY = p.y + (sentSneak ? sneakEye : EYE);
                // Up to 1.10 the head yaw of the previous tick (the live one with a mouse-delay fix); 1.11+ the live.
                pick(p.x, eyeY, p.z, mouseDelayFix || !headYaw ? camYaw : prevSentYaw, camPitch);
                boolean valid = validPick(p);
                lastValid = valid;
                if (technique == Technique.TELLY) {
                    // Clicks while the crosshair is on the face that extends the bridge; now and then one at nothing.
                    boolean onFace = valid && pickX == lastX && pickY == LEVEL && pickZ == lastZ
                            && pickFace == OUTWARD_FACE[dir];
                    if (turned && onFace) {
                        presses = r.nextInt(3) == 0 ? 0 : 1;
                    } else if (!valid && r.nextInt(12) == 0) {
                        presses = 1;
                    }
                } else if (!held) {
                    if (valid && pressIn < 0) {
                        pressIn = r.nextInt(3);
                    }
                    if (pressIn >= 0 && pressIn-- == 0) {
                        presses = 1;
                    } else if (r.nextInt(25) == 0) {
                        presses = 1;
                    }
                }
                boolean placedNow = false;
                for (int c = 0; c < presses; c++) {
                    rightClickDelay = clickDelay;
                    placedNow |= clickOnce(at, p, false);
                }
                if (held && rightClickDelay == 0) {
                    rightClickDelay = clickDelay;
                    placedNow |= clickOnce(at, p, false);
                }
                if (placedNow) {
                    pressIn = -1;
                    sinceStepPlace = 0;
                    eagleEdge = eagleShare > 0.0D && mr.nextDouble() < eagleShare;
                    safeEdge = safewalkShare > 0.0D && mr.nextDouble() < safewalkShare;
                    bareEdge = bareEdgeShare > 0.0D && mr.nextDouble() < bareEdgeShare;
                    if (technique == Technique.TOWER
                            && (towerMotion || towerMotionChance > 0.0D && mr.nextDouble() < towerMotionChance)) {
                        // Motion tower: up again at once from the block just placed.
                        p.motionY = 0.42D;
                    }
                    if (technique == Technique.TOWER && towerClipChance > 0.0D && mr.nextDouble() < towerClipChance) {
                        // Clip tower: the feet onto the top of the next level at once, no motion left.
                        p.y = Math.max(p.y, lastY + 2.0D);
                        p.motionY = 0.0D;
                        p.onGround = false;
                    }
                }
            }
            // ---- the move ----
            int keyForward = forward;
            int keyStrafe = strafe;
            float moveYaw = camYaw;
            if (technique == Technique.SCAFFOLD && override && movefix) {
                // Keys for the turned look that move closest to where the camera points.
                double want = Math.toRadians(camYaw);
                double wx = -Math.sin(want);
                double wz = Math.cos(want);
                double bestDot = -2.0D;
                double a = Math.toRadians(srvYaw);
                double fx = -Math.sin(a);
                double fz = Math.cos(a);
                for (int f = -1; f <= 1; f++) {
                    for (int s = -1; s <= 1; s++) {
                        if (f == 0 && s == 0) {
                            continue;
                        }
                        // Strafe +1 is left: (fz, -fx) rotated.
                        double mx = fx * f + fz * s;
                        double mz = fz * f - fx * s;
                        double norm = Math.sqrt(mx * mx + mz * mz);
                        double dot = (mx * wx + mz * wz) / norm;
                        if (dot > bestDot + 1e-9) {
                            bestDot = dot;
                            keyForward = f;
                            keyStrafe = s;
                        }
                    }
                }
                moveYaw = srvYaw;
            }
            boolean sprintNow;
            if (technique == Technique.SCAFFOLD && sprint == 2) {
                sprintNow = keyForward != 0 || keyStrafe != 0;
            } else {
                sprintNow = wantSprint && keyForward > 0 && !sneak && !p.collidedHorizontally;
            }
            p.yaw = moveYaw;
            p.airSprinting = p.sprinting;
            p.sprinting = sprintNow;
            // SafeWalk: moveEntity's edge stop on the ground (isSneaking() for the move only). The input keeps its
            // full length: the sneak's x0.3 is undone through the speed (exact for one key, the bridge's input).
            boolean safe = safeEdge && !sneak && p.onGround && (keyForward == 0 || keyStrafe == 0);
            p.sneaking = sneak || safe;
            if (sprintNow != p.airSprinting) {
                modSprint = sprintNow;
            }
            p.moveSpeed = modSprint ? (float) (0.10000000149011612D * (1.0D + 0.30000001192092896D))
                    : (float) 0.10000000149011612D;
            if (safe) {
                p.moveSpeed = p.moveSpeed / 0.3F;
            }
            double bx = p.x;
            double by = p.y;
            double bz = p.z;
            p.tick(world, keyForward, keyStrafe, jump, false);
            if (debug != null) {
                debug.printf(java.util.Locale.ROOT, "T %d at %d pos %.4f %.4f %.4f -> %.4f %.4f %.4f mot %.4f %.4f %.4f "
                                + "yaw %.3f/%.3f pitch %.3f keys %d/%d jump %b sprint %b sneak %b ground %b placed %d%n",
                        i, at + 1, bx, by, bz, p.x, p.y, p.z, p.motionX, p.motionY, p.motionZ, moveYaw, yawNow,
                        pitchNow, keyForward, keyStrafe, jump, sprintNow, sneak, p.onGround, placed);
            }
            if (sneak) {
                sneakTicks++;
            }
            // ---- sends (EntityPlayerSP.onUpdateWalkingPlayer) ----
            if (sprintNow != sentSprint) {
                sink.clientEntityAction(at, sprintNow ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
                sentSprint = sprintNow;
                srvSprint = sprintNow;
                s20Dirty = true;
            }
            if (sneak != sentSneak) {
                sink.clientEntityAction(at, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING);
                sentSneak = sneak;
            }
            double dx = p.x - reportedX;
            double dy = p.y - reportedY;
            double dz = p.z - reportedZ;
            boolean hasPos = Double.isNaN(reportedX) || dx * dx + dy * dy + dz * dz > thresholdSquared
                    || positionTicks >= 20;
            boolean hasLook = yawNow != reportedYaw || pitchNow != reportedPitch;
            positionTicks++;
            if (hasPos) {
                reportedX = p.x;
                reportedY = p.y;
                reportedZ = p.z;
                positionTicks = 0;
            }
            if (hasLook) {
                reportedYaw = yawNow;
                reportedPitch = pitchNow;
            }
            sentYaw = yawNow;
            sentPitch = pitchNow;
            // 1.9+ (LocalPlayer.sendPosition): nothing for a tick that moved, turned and grounded nothing, unless the
            // translator ends every tick with a flying packet (1.21.2+ CLIENT_TICK_END through ViaVersion 5.13+).
            if (!modern || hasPos || hasLook || p.onGround != sentGround || tickEnd) {
                sink.clientFlying(at + 1, hasPos, reportedX, reportedY, reportedZ, hasLook, reportedYaw, reportedPitch,
                        p.onGround);
            } else {
                skippedTicks++;
            }
            sentGround = p.onGround;
            if (airPlaced) {
                airPlaced = false;
                sink.traceBlock(at + 1, pickX, pickY, pickZ, WOOL);
            }
            cover(at + 1, p.x, p.y, p.z);
            if (!awaitingTeleport && p.y < VOID_Y) {
                // The server catches the fall: a teleport onto the last block of the bridge.
                falls++;
                awaitingTeleport = true;
                nextServer = teleport(nextServer, at + 2, half, lastX + 0.5D, lastY + 1.0D, lastZ + 0.5D, sentYaw);
                sinceStepPlace = -1;
            } else if (!awaitingTeleport && towerDone) {
                // The tower is high enough: the server moves the player to a new column on the floor.
                towerDone = false;
                awaitingTeleport = true;
                lastX += 6;
                lastY = LEVEL;
                set(lastX, LEVEL, lastZ, STONE);
                written.put(key(lastX, LEVEL, lastZ), 1, 0);
                sink.traceBlock(at + 2, lastX, LEVEL, lastZ, STONE);
                nextServer = teleport(nextServer, at + 2, half, lastX + 0.5D, LEVEL + 1.0D, lastZ + 0.5D, sentYaw);
            }
        }
    }

    /** The pick is a face whose neighbour cell ({@link #airPlace}: the cell itself) is air and clear of the player. */
    private boolean validPick(PlayerPhysics p) {
        if (!pickHit) {
            return false;
        }
        int side = airPlace ? -1 : pickFace;
        int nx = pickX + faceDx(side);
        int ny = pickY + faceDy(side);
        int nz = pickZ + faceDz(side);
        return !solid(nx, ny, nz) && clear(p, nx, ny, nz) && ny < 256;
    }

    /**
     * {@code Minecraft.rightClickMouse} with the last pick: a place on a valid face (client places at once, server on
     * arrival), else a use-item click. Returns true if a block was placed.
     */
    private boolean clickOnce(long at, PlayerPhysics p, boolean module) {
        clicks++;
        if (pickHit && validPick(p)) {
            int side = airPlace ? -1 : pickFace;
            int nx = pickX + faceDx(side);
            int ny = pickY + faceDy(side);
            int nz = pickZ + faceDz(side);
            boolean spoof = slotSpoofShare > 0.0D && mr.nextDouble() < slotSpoofShare;
            if (spoof) {
                sink.clientHeldItemChange(at, BLOCK_SLOT);
            }
            sink.clientBlockPlace(at, pickFace);
            sink.placeTarget(at, pickX, pickY, pickZ, (int) ((float) (hitX - pickX) * 16.0F) & 0xFF,
                    (int) ((float) (hitY - pickY) * 16.0F) & 0xFF, (int) ((float) (hitZ - pickZ) * 16.0F) & 0xFF);
            sink.clientSwing(at);
            if (spoof && !slotSpoofLate) {
                sink.clientHeldItemChange(at, WEAPON_SLOT);
            } else if (spoof) {
                slotBack = true;
            }
            set(nx, ny, nz, WOOL);
            long k = key(nx, ny, nz);
            written.put(k, 1, 0);
            if (airPlace) {
                // The server's next tick puts the block into the clicked cell, after the client's tick is judged.
                airPlaced = true;
            } else {
                sink.traceBlock(at, nx, ny, nz, WOOL);
            }
            if (debug != null) {
                debug.printf(java.util.Locale.ROOT, "P %d %d %d on %d %d %d face %d%n", nx, ny, nz, pickX, pickY, pickZ, pickFace);
            }
            placed++;
            if (!p.onGround) {
                airPlacements++;
            }
            advance(nx, ny, nz);
            return true;
        }
        if (module) {
            return false;
        }
        sink.traceItemUse(at, ConnectionEvents.USE_NONE);
        if (Protocols.useSendsPosition(protocol) || Protocols.useCarriesRotation(protocol)) {
            // The position-and-look packet before USE_ITEM (the client's own 1.17-1.20.6, ViaVersion's from 1.21).
            sink.clientUseRotation(at, useX, useY, useZ, useYaw, usePitch, Protocols.useCarriesRotation(protocol)
                    ? sentGround : p.onGround);
        }
        sink.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
        return false;
    }

    /** A new block: the bridge's end moves, a segment may turn, a tower may end. */
    private void advance(int x, int y, int z) {
        if (technique == Technique.TOWER) {
            lastX = x;
            lastY = y;
            lastZ = z;
            if (--layersLeft <= 0) {
                layersLeft = 6 + r.nextInt(10);
                towerDone = true;
            }
            return;
        }
        if (y != LEVEL) {
            return;
        }
        int along = (x - lastX) * DX[dir] + (z - lastZ) * DZ[dir];
        if (along < 1) {
            return;
        }
        lastX = x;
        lastY = y;
        lastZ = z;
        if (--segmentLeft <= 0 && technique != Technique.SCAFFOLD && technique != Technique.TELLY) {
            segmentLeft = 20 + r.nextInt(40);
            dir = (dir + (r.nextBoolean() ? 1 : 3)) % 4;
        }
    }

    /** The module's aim point on face {@code face} of the block at {@code bx, by, bz}. */
    private double[] aimPoint(double ex, double ey, double ez, int bx, int by, int bz, int face) {
        double[] pt = new double[3];
        double inset = aim == Aim.RANDOM ? 0.1D : 0.05D;
        for (int a = 0; a < 3; a++) {
            double lo = (a == 0 ? bx : a == 1 ? by : bz);
            double eye = a == 0 ? ex : a == 1 ? ey : ez;
            int axis = face >> 1 == 0 ? 1 : face >> 1 == 1 ? 2 : 0;
            if (a == axis) {
                pt[a] = lo + ((face & 1) == 0 ? 0.0D : 1.0D);
            } else if (aim == Aim.CENTER) {
                pt[a] = lo + 0.5D;
            } else if (aim == Aim.NEAREST) {
                pt[a] = Math.max(lo + inset, Math.min(lo + 1.0D - inset, eye));
            } else {
                pt[a] = lo + inset + mr.nextDouble() * (1.0D - 2.0D * inset);
            }
        }
        return pt;
    }
}
