package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ClickFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.LookReturns;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.scaffold.ClickedBlocks;
import com.rajozost.anticheat.core.check.wall.BlockCache;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.LineOfSight;
import com.rajozost.anticheat.core.check.wall.LowPose;
import com.rajozost.anticheat.core.check.wall.PlayerCovers;
import com.rajozost.anticheat.core.check.wall.AttackBoxes;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Block clicks and digs the client could not have made from where it stood. They come from one pick: a ray from the eye
 * of the previous tick along the look, up to the block reach, that stops at the first block or entity it enters. Model,
 * measurements and limits: {@code docs/checks/interact.md}.
 */
public final class InteractChecks extends ClickFamily
        implements PlayerContext.PlaceListener, PlayerContext.DigListener,
        PlayerContext.TickListener, PlayerContext.PacketFieldListener {

    static final int MAX_QUEUED = 64;
    /** Interactions this close to a server teleport, respawn or world change are not judged by InteractA. */
    public static final long GRACE_NANOS = WallChecks.GRACE_NANOS;
    public static final long SETTLE_NANOS = WallChecks.SETTLE_NANOS;
    public static final long NEVER = WallChecks.NEVER;
    private static final double CUBE = 1.0D / 16.0D;
    /** The cursor byte is {@code (int) ((float) f * 16)}: float rounding may put the true point just outside. */
    private static final double CURSOR_SLACK = 1.0e-4D;
    /** As {@code AttackBoxes.eyeBox}: float rounding of the eye. */
    private static final double EYE_SLACK = 1.0e-3D;

    private static final int KIND_PLACE = 0;
    private static final int KIND_DIG = 1;

    /** One block interaction for InteractA, captured on the network thread and judged on the main thread. */
    private static final class Query {
        final long nanos;
        final boolean dig;
        final int x;
        final int y;
        final int z;
        /** The eyes of the poses the client's packets say; with a lower one's too once {@link #seenLower} let it in. */
        double[] eye;
        final double[] target;
        final long ackedSequence;
        final UUID player;
        final String name;
        final long pingNanos;
        /** 1.9+: how low {@link #eye} goes if the world allows the crouching or the swimming pose. */
        double crouchedEye = Double.NaN;
        double lyingEye = Double.NaN;
        double feetY;
        double slack;
        boolean maySwim;
        LineOfSight.Proof proof;
        /**
         * A dig: the client's own look rays to the block ({@link #RAY} doubles each: origin, unit direction, distance at which it
         * reaches the target, how far a wall may be shrunk), or null: every one crosses a full block first.
         */
        double[] rays;
        /** The block a ray was stopped at, for the report. */
        int wallX;
        int wallY;
        int wallZ;
        long mark;

        Query(long nanos, boolean dig, int x, int y, int z, double[] eye, double[] target, long ackedSequence,
              UUID player, String name, long pingNanos) {
            this.nanos = nanos;
            this.dig = dig;
            this.x = x;
            this.y = y;
            this.z = z;
            this.eye = eye;
            this.target = target;
            this.ackedSequence = ackedSequence;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }

    /** The view without the interacted block itself: the ray ends in it. Main thread. */
    private static final class Without implements BlockView {
        BlockView view;
        int x;
        int y;
        int z;

        @Override
        public boolean solid(int bx, int by, int bz, long ackedSequence) {
            return !(bx == x && by == y && bz == z) && view.solid(bx, by, bz, ackedSequence);
        }
    }

    private final EntityWallChecks.Occluders occluders;
    private final SubCheck wallCheck = sub(CheckType.INTERACT_A);
    private final SubCheck playerCheck = sub(CheckType.INTERACT_B);
    private final SubCheck reachCheck = sub(CheckType.INTERACT_C);
    private final SubCheck lookCheck = sub(CheckType.INTERACT_D);
    private final SubCheck faceCheck = sub(CheckType.INTERACT_E);
    // InteractD, silent rotations: the looks of the last RING ticks, whether a dig came in each, and whether the look
    // was the client's own.
    /** InteractD: the looks of the last ticks and the digs in them. */
    private final LookReturns returns = new LookReturns();
    private long tick;
    private boolean dugThisTick;
    private long returnsFailed;
    private final PlayerCovers covers = new PlayerCovers();

    // ---- network thread state ----
    /** InteractE: the face of the {@code C07} START/FINISH whose raw fields came last (-1: none). */
    private int rawDigFace = -1;
    private final int[] digFace = new int[MAX_PENDING];
    private final boolean[] digFullCube = new boolean[MAX_PENDING];
    private volatile long facesJudged;
    private int pendingFace = -1;
    private int pendingDig = -1;
    private long pendingNanos;
    private final int[] kinds = new int[MAX_PENDING];
    private final double[][] eyes = new double[MAX_PENDING][];
    private final double[][] targets = new double[MAX_PENDING][];
    /** InteractB: the lower pose from whose eye nothing covers the target ({@link SwimPose#OWN}: none). */
    private final int[] coverPose = new int[MAX_PENDING];
    private final int[] coverOutcome = new int[MAX_PENDING];
    private final int[] coverKind = new int[MAX_PENDING];
    private final long[] acked = new long[MAX_PENDING];
    private final long[] arrival = new long[MAX_PENDING];
    private final Aabb cell = new Aabb();
    private final Aabb reachCell = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb work = new Aabb();
    /** Network thread: the rays of one dig before they are copied into its query. */
    private double[] rayScratch = new double[0];
    /** Main thread: a wall cell, shrunk. */
    private final Aabb wall = new Aabb();
    private final double[][] oneTarget = new double[1][];
    /** Arrival time of the last tick in which a server-set rotation (teleport, respawn) may have been applied. */
    private volatile long lastForcedNanos = NEVER;
    private volatile long playerJudged;
    private volatile long digsJudged;

    // ---- main thread state ----
    private final ConcurrentLinkedQueue<Query> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<Query> proven = new ArrayDeque<>();
    private final BlockCache cache = new BlockCache();
    private final Without without = new Without();
    private final LineOfSight sight = new LineOfSight();
    private long wallJudged;

    /** For replays and tests: every other player counts as cover. */
    public InteractChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, EntityWallChecks.Occluders.PACKETS_ONLY);
    }

    public InteractChecks(Supplier<CheckConfig> config, ViolationSink sink, EntityWallChecks.Occluders occluders) {
        super(config, sink, CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C,
                CheckType.INTERACT_D, CheckType.INTERACT_E);
        this.occluders = occluders;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
        pendingNanos = nanos;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cx, int cy, int cz) {
        int face = pendingFace;
        pendingFace = -1;
        if (face < 0 || face > 5) {
            return;
        }
        // The cursor's 1/16 cube, inside the clicked block (the hit point lies on the block's own box).
        double[] target = {
                clamp(x + cx * CUBE - CURSOR_SLACK, x), clamp(y + cy * CUBE - CURSOR_SLACK, y),
                clamp(z + cz * CUBE - CURSOR_SLACK, z),
                clamp(x + (cx + 1) * CUBE + CURSOR_SLACK, x), clamp(y + (cy + 1) * CUBE + CURSOR_SLACK, y),
                clamp(z + (cz + 1) * CUBE + CURSOR_SLACK, z)};
        capture(player, KIND_PLACE, x, y, z, target);
    }

    private static double clamp(double v, int block) {
        return Math.max(block, Math.min(block + 1.0D, v));
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingDig = action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH ? action : -1;
        pendingNanos = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        int action = pendingDig;
        pendingDig = -1;
        if (action < 0) {
            return;
        }
        dugThisTick = true;
        int before = pending;
        capture(player, KIND_DIG, x, y, z, new double[]{x, y, z, x + 1.0D, y + 1.0D, z + 1.0D});
        if (pending > before) {
            digFace[before] = rawDigFace;
            digFullCube[before] = ClickedBlocks.pickFullCube(blockId);
        }
        rawDigFace = -1;
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (kind == ConnectionEvents.RAW_DIG) {
            rawDigFace = a == ConnectionEvents.DIG_START || a == ConnectionEvents.DIG_FINISH ? e : -1;
        }
    }

    /** The state at arrival: the eye of the previous tick and its rotation, before this tick's flying packet. */
    private void capture(PlayerContext player, int kind, int x, int y, int z, double[] target) {
        SelfState self = player.self();
        boolean legacy = player.legacyClient();
        if (pending == MAX_PENDING || !self.hasPosition() || !self.hasLook() || player.selfPossiblyRiding()
                || player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return;
        }
        int i = keep(player, x, y, z, player.gameMode().possiblyAtPick(GameModeTracker.CREATIVE, legacy));
        kinds[i] = kind;
        targets[i] = target;
        if (pick.modern()) {
            // Every eye of the release's pick (lowest first), within its move threshold.
            double box = unreported(i) + EYE_SLACK;
            eyes[i] = new double[]{self.baseX() - box, self.baseY() + lowestEye(i) - box, self.baseZ() - box,
                    self.baseX() + box, self.baseY() + highestEye(i) + box, self.baseZ() + box};
        } else {
            eyes[i] = AttackBoxes.eyeBox(self);
        }
        acked[i] = player.latency().ackedSequence();
        arrival[i] = pendingNanos;
        if (settings(CheckType.INTERACT_B).enabled) {
            // A client that skips idle ticks may have moved the others on through ticks without a flying packet before
            // this one, which the model only follows at the next: players are covers only where the span is certainly
            // one tick, end crystals (never moved) always.
            oneTarget[0] = target;
            covers.setBorder(Protocols.pickBorder(player.protocol()));
            covers.setCrystalsOnly(player.spans().tickGapAt(pendingNanos) != 0);
            coverOutcome[i] = covers.hiddenBehind(player, -1, eyes[i], oneTarget, occluders, false);
            coverKind[i] = coverOutcome[i] >= 0 ? covers.kind(coverOutcome[i]) : 0;
            coverPose[i] = coverOutcome[i] >= 0 ? uncovered(player, i) : SwimPose.OWN;
        } else {
            coverOutcome[i] = PlayerCovers.SKIP;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean forced = player.rotationForcedThisTick();
        if (forced) {
            lastForcedNanos = nanos;
        }
        int n = pending;
        pending = 0;
        pendingFace = -1;
        pendingDig = -1;
        boolean dug = dugThisTick;
        dugThisTick = false;
        if (poseClicks != null) {
            judgeAnswered(player);
        }
        judgeReturn(player, dug);
        judgeFaces(player, n, forced);
        if (n == 0 || player.camera().cameraAwayThisTick()) {
            return;
        }
        CheckConfig c = config.get();
        CheckSettings sa = c.get(CheckType.INTERACT_A);
        CheckSettings sb = c.get(CheckType.INTERACT_B);
        CheckSettings sc = c.get(CheckType.INTERACT_C);
        CheckSettings sd = c.get(CheckType.INTERACT_D);
        float curYaw = player.self().yaw();
        float curPitch = player.self().pitch();
        for (int i = 0; i < n; i++) {
            boolean dig = kinds[i] == KIND_DIG;
            judgeCover(player, i, sb, dig);
            if (dig) {
                digsJudged++;
                cell.set(blockX[i], blockY[i], blockZ[i], blockX[i] + 1, blockY[i] + 1, blockZ[i] + 1);
                rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i],
                        player.spans().tickGap() > 0, yaws, pitches);
                judgeReach(player, i, sc, !forced);
                if (!forced) {
                    judgeLook(player, i, sd, curYaw, curPitch);
                }
            }
            if (sa.enabled && queued.get() < MAX_QUEUED && !near(arrival[i], lastForcedNanos)) {
                Query q = new Query(arrival[i], dig, blockX[i], blockY[i], blockZ[i], eyes[i], targets[i], acked[i],
                        player.uuid(), player.name(), player.latency().medianRttNanos());
                q.rays = dig && !forced ? lookRays(i) : null;
                if (lowers[i]) {
                    q.feetY = eyeBaseY[i];
                    q.slack = unreported(i);
                    q.maySwim = maySwim[i];
                    q.crouchedEye = eyeBaseY[i] + pick.lowestEye(SwimPose.CROUCHED) - q.slack - EYE_SLACK;
                    q.lyingEye = eyeBaseY[i] + pick.lowestEye(SwimPose.LYING) - q.slack - EYE_SLACK;
                }
                queue.add(q);
                queued.incrementAndGet();
            }
            eyes[i] = null;
            targets[i] = null;
        }
    }

    // ---- InteractE: the dug face ---------------------------------------------------------------------------------

    /**
     * InteractE: for each dig of a full cube this tick, fails if every eye point (both heights, with the position's
     * slack and {@code margin}) lies behind the plane of the face the {@code C07} named. O(1) per dig, no allocation.
     */
    private void judgeFaces(PlayerContext player, int n, boolean forced) {
        CheckSettings s = settings(CheckType.INTERACT_E);
        if (n == 0 || !s.enabled || forced || player.camera().cameraAwayThisTick()) {
            return;
        }
        for (int i = 0; i < n; i++) {
            int face = digFace[i];
            if (kinds[i] != KIND_DIG || !digFullCube[i] || face < 0 || face > 5) {
                continue;
            }
            double pad = slack[i] + s.margin;
            double minX = eyeX[i] - pad;
            double maxX = eyeX[i] + pad;
            double minY = eyeBaseY[i] + lowestEye(i) - pad;
            double maxY = eyeBaseY[i] + highestEye(i) + pad;
            double minZ = eyeZ[i] - pad;
            double maxZ = eyeZ[i] + pad;
            int x = blockX[i];
            int y = blockY[i];
            int z = blockZ[i];
            if (maxX > x && minX < x + 1 && maxY > y && minY < y + 1 && maxZ > z && minZ < z + 1) {
                continue; // the ray may start inside the block and leave through any face
            }
            facesJudged++;
            double behind = behind(face, x, y, z, minX, maxX, minY, maxY, minZ, maxZ);
            if (behind <= 0.0D) {
                faceCheck.pass(s);
                continue;
            }
            int pose = SwimPose.OWN;
            for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && face == 0 && pose == SwimPose.OWN; p++) {
                if (lowerEye(i, p) && eyeBaseY[i] + oneEye[0] - pad <= y) {
                    pose = p;
                }
            }
            fail(player, i, faceCheck, s, pose, behind, String.format(
                    "dug %d,%d,%d on its %s face from %.2f blocks behind that face", x, y, z, FACE_NAMES[face], behind));
        }
    }

    static final String[] FACE_NAMES = {"bottom", "top", "north", "south", "west", "east"};

    /**
     * How far the eye box lies behind the plane of {@code face} (1.8 {@code EnumFacing} index) of the cell at
     * {@code x, y, z}: positive only if every point of it is on the inner side.
     */
    static double behind(int face, int x, int y, int z, double minX, double maxX, double minY, double maxY,
                         double minZ, double maxZ) {
        switch (face) {
            case 0:
                return minY - y;
            case 1:
                return y + 1 - maxY;
            case 2:
                return minZ - z;
            case 3:
                return z + 1 - maxZ;
            case 4:
                return minX - x;
            default:
                return x + 1 - maxX;
        }
    }

    // ---- InteractD: the exact look back after the dig (silent rotations) -----------------------------------------------------------------

    /** InteractD: a dig between a look and the exact way back to it ({@link LookReturns}). */
    private void judgeReturn(PlayerContext player, boolean dug) {
        long now = ++tick;
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick()
                || player.selfPossiblyRiding() || !player.self().hasLook();
        returns.add(now, player.self().yaw(), player.self().pitch(), blind);
        // A dig no return covered is no evidence: its own look already passed or failed the ray test.
        returns.click(now, dug && !blind);
        CheckSettings s = settings(CheckType.INTERACT_D);
        int covered = returns.covered(now, s.margin);
        // Silent rotations look at the block they dig. A hand that looked elsewhere digs its block again on the way back to
        // it, close to the look it left, and may stop on that look (#469).
        if (covered == 0 || !returns.turnedToClick() || !s.enabled) {
            return;
        }
        double weight = returns.weight(now);
        if (weight > 0.0D) {
            returnsFailed += covered;
            lookCheck.failWeighted(player, s, sink, weight, 0.0D, returns.describe(now, "dig(s)"));
        }
    }

    /** InteractB. */
    private void judgeCover(PlayerContext player, int i, CheckSettings s, boolean dig) {
        int outcome = coverOutcome[i];
        if (!s.enabled || outcome == PlayerCovers.SKIP || outcome == PlayerCovers.EYE_INSIDE) {
            return;
        }
        playerJudged++;
        if (outcome == PlayerCovers.PASS) {
            playerCheck.pass(s);
            return;
        }
        fail(player, i, playerCheck, s, coverPose[i], 1.0D, String.format(
                "%s %d,%d,%d through %s #%d: every line of sight enters its box first",
                dig ? "dug" : "clicked", blockX[i], blockY[i], blockZ[i],
                PlayerCovers.name(coverKind[i]), outcome));
    }

    /**
     * InteractC: the dug block lies beyond the block reach: the nearest entry of a candidate look ray when the look is
     * the client's own and a ray enters, else the block's nearest point from both eye heights.
     */
    private void judgeReach(PlayerContext player, int i, CheckSettings s, boolean lookKnown) {
        ownEyes(i);
        double distance = lookKnown ? entry(i) : Intersections.MISS;
        if (distance == Intersections.MISS) {
            // No candidate look enters the block (InteractD judges that) or the look is the server's: the nearest point.
            distance = nearest(i);
        }
        double excess = distance - reach[i] - NUMERIC_SLACK - s.margin;
        if (!s.enabled) {
            return;
        }
        if (excess <= 0.0D) {
            reachCheck.pass(s);
            return;
        }
        int pose = SwimPose.OWN;
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && pose == SwimPose.OWN; p++) {
            // Along its own look, if the look is known: InteractD's eye must be the same one.
            if (lowerEye(i, p) && (lookKnown ? entry(i) : nearest(i)) <= reach[i] + NUMERIC_SLACK + s.margin) {
                pose = p;
            }
        }
        fail(player, i, reachCheck, s, pose, excess, String.format("dug %d,%d,%d from %.2f blocks (reach %.1f)",
                blockX[i], blockY[i], blockZ[i], distance, reach[i]));
    }

    /** The block's nearest point from the eyes looked from. */
    private double nearest(int i) {
        double distance = Intersections.MISS;
        for (int e = eyeFrom; e < eyeTo; e++) {
            distance = Math.min(distance, Intersections.pointDistance(eyeX[i], eyeBaseY[i] + heights[e], eyeZ[i], cell));
        }
        return distance - unreported(i);
    }

    /** How far dig {@code i}'s eye may be from the last sent position: 0, or 0.03 when the client left its move out. */
    private double unreported(int i) {
        return slack[i] - NUMERIC_SLACK;
    }

    /**
     * InteractC: the shortest distance at which a candidate look ray enters the dug block's cell (the client's pick
     * stops at the block reach, and every 1.8 block box lies in its cell), or {@link Intersections#MISS}. The cell is
     * grown by {@link #unreported}: from an eye that far off, the ray enters it no later than the client's own ray
     * entered the cell. Taking it off the distance instead is too little along a wall, where an eye 0.03 to the side
     * moves the entry by several times that.
     */
    private double entry(int i) {
        scratch.copyFrom(cell).expand(unreported(i));
        double best = Intersections.MISS;
        int formula = pick.lookFormula();
        for (int e = eyeFrom; e < eyeTo; e++) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    best = Math.min(best, Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y,
                            look.z, scratch));
                }
            }
        }
        return best;
    }

    /** InteractD: no candidate ray enters the dug block. */
    private void judgeLook(PlayerContext player, int i, CheckSettings s, float curYaw, float curPitch) {
        if (!s.enabled) {
            return;
        }
        scratch.copyFrom(cell).expand(slack[i] + s.margin);
        ownEyes(i);
        if (rays(i, scratch, false) == 0.0D) {
            lookCheck.pass(s);
            return;
        }
        double miss = rays(i, scratch, true);
        int pose = SwimPose.OWN;
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && pose == SwimPose.OWN; p++) {
            if (lowerEye(i, p) && rays(i, scratch, false) == 0.0D) {
                pose = p;
            }
        }
        fail(player, i, lookCheck, s, pose, miss, String.format(
                "dug %d,%d,%d, the look missed the block by %.2f (yaw %.1f, pitch %.1f)",
                blockX[i], blockY[i], blockZ[i], miss, curYaw, curPitch));
    }

    // ---- 1.9+: what only the eye of a lower pose explains ------------------------------------------------------------

    /** InteractB: the first lower pose from whose eye interaction {@code i}'s target is not covered. At the arrival. */
    private int uncovered(PlayerContext player, int i) {
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (!lowerEye(i, p)) {
                continue;
            }
            double[] eye = eyes[i].clone();
            eye[1] = eyeBaseY[i] + oneEye[0] - unreported(i) - EYE_SLACK;
            if (covers.hiddenBehind(player, -1, eye, oneTarget, occluders, false) < 0) {
                return p;
            }
        }
        return SwimPose.OWN;
    }

    /**
     * A failed judgement of interaction {@code i}. With a {@code pose} whose eye passes it, the world is asked first
     * whether the client can have had it ({@link #drain}, at most a tick later).
     */
    private void fail(PlayerContext player, int i, SubCheck check, CheckSettings s, int pose, double magnitude,
                      String detail) {
        if (pose == SwimPose.OWN) {
            check.fail(player, s, sink, magnitude, detail);
            return;
        }
        int slot = askPose(i, pose, acked[i]);
        if (slot < 0) {
            return; // too many wait: neither a pass nor a failure
        }
        PoseClicks clicks = poseClicks;
        clicks.check[slot] = check.type.ordinal();
        clicks.miss[slot] = magnitude;
        clicks.detail[slot] = detail;
        clicks.ask(slot);
    }

    /** The judgements {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        PoseClicks clicks = poseClicks;
        for (int k = clicks.take(); k >= 0; k = clicks.take()) {
            SubCheck check = sub(TYPES[clicks.check[k]]);
            CheckSettings s = config.get().get(check.type);
            if (clicks.possible(k) || !s.enabled) {
                check.pass(s);
            } else {
                check.fail(player, s, sink, clicks.miss[k], clicks.detail[k] + ", with room to stand and no water around");
            }
            clicks.detail[k] = null;
        }
    }

    private static final CheckType[] TYPES = CheckType.values();

    // ---- InteractA by the client's own lines -------------------------------------------------------------------------

    /** Doubles per ray in {@link Query#rays}. */
    static final int RAY = 8;
    /** Cells a ray may cross before its target (reach 5 over a diagonal). */
    private static final int MAX_CELLS = 24;

    /**
     * A dig: every candidate look (InteractD's eye heights and rotations, all trig variants) that enters the
     * block's cell within the block reach, up to where it enters. The pick stops at the first block the ray enters, so
     * one of them must reach the block unblocked. Null if none reaches it (InteractC/D judge that). The eye may lie
     * up to the slack from the reported one, so a look counts when it enters the cell grown by the slack, and walls
     * are shrunk by it: the ray from the real eye is this one shifted by at most the slack.
     */
    private double[] lookRays(int i) {
        ownEyes(i);
        // Sized by the candidates seen so far: most digs have one eye and a few rotations, and a player who never digs
        // needs none (MAX_EYES x MAX_ROTATIONS would be 7 KB for every player).
        int most = eyeCount[i] * rotations * LookVector.TRIG_VARIANTS * RAY;
        if (rayScratch.length < most) {
            rayScratch = new double[most];
        }
        double[] out = rayScratch;
        int n = 0;
        reachCell.set(cell.minX - slack[i], cell.minY - slack[i], cell.minZ - slack[i], cell.maxX + slack[i],
                cell.maxY + slack[i], cell.maxZ + slack[i]);
        int formula = pick.lookFormula();
        for (int e = eyeFrom; e < eyeTo; e++) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    double d = Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z,
                            reachCell);
                    if (d == Intersections.MISS || d > reach[i] + slack[i]) {
                        continue;
                    }
                    n = ray(out, n, eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, d, slack[i]);
                }
            }
        }
        return n == 0 ? null : java.util.Arrays.copyOf(out, n);
    }

    private static int ray(double[] out, int n, double ox, double oy, double oz, double dx, double dy, double dz,
                           double distance, double shrink) {
        out[n] = ox;
        out[n + 1] = oy;
        out[n + 2] = oz;
        out[n + 3] = dx;
        out[n + 4] = dy;
        out[n + 5] = dz;
        out[n + 6] = distance;
        out[n + 7] = shrink;
        return n + RAY;
    }

    /** Main thread: true if every ray of {@code q} enters a full block (shrunk) before its target. */
    private boolean raysBlocked(Query q, BlockView view) {
        double[] r = q.rays;
        if (r == null) {
            return false;
        }
        for (int k = 0; k < r.length; k += RAY) {
            if (!rayBlocked(q, view, r[k], r[k + 1], r[k + 2], r[k + 3], r[k + 4], r[k + 5], r[k + 6], r[k + 7])) {
                return false;
            }
        }
        return true;
    }

    /** Walks the cells along one ray (Amanatides-Woo) up to {@code distance}. */
    private boolean rayBlocked(Query q, BlockView view, double ox, double oy, double oz, double dx, double dy,
                               double dz, double distance, double shrink) {
        int x = (int) Math.floor(ox);
        int y = (int) Math.floor(oy);
        int z = (int) Math.floor(oz);
        int sx = dx > 0 ? 1 : dx < 0 ? -1 : 0;
        int sy = dy > 0 ? 1 : dy < 0 ? -1 : 0;
        int sz = dz > 0 ? 1 : dz < 0 ? -1 : 0;
        double tdx = sx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dx);
        double tdy = sy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dy);
        double tdz = sz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dz);
        double tx = sx == 0 ? Double.POSITIVE_INFINITY : ((sx > 0 ? x + 1 - ox : ox - x) * tdx);
        double ty = sy == 0 ? Double.POSITIVE_INFINITY : ((sy > 0 ? y + 1 - oy : oy - y) * tdy);
        double tz = sz == 0 ? Double.POSITIVE_INFINITY : ((sz > 0 ? z + 1 - oz : oz - z) * tdz);
        double t = 0.0D;
        for (int c = 0; c < MAX_CELLS && t < distance; c++) {
            if (view.solid(x, y, z, q.ackedSequence)) {
                wall.set(x + shrink, y + shrink, z + shrink, x + 1 - shrink, y + 1 - shrink, z + 1 - shrink);
                double enter = Intersections.rayEntryDistance(ox, oy, oz, dx, dy, dz, wall);
                if (enter != Intersections.MISS && enter < distance - 1.0e-9D) {
                    q.wallX = x;
                    q.wallY = y;
                    q.wallZ = z;
                    return true;
                }
            }
            if (tx <= ty && tx <= tz) {
                t = tx;
                tx += tdx;
                x += sx;
            } else if (ty <= tz) {
                t = ty;
                ty += tdy;
                y += sy;
            } else {
                t = tz;
                tz += tdz;
                z += sz;
            }
        }
        return false;
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    /**
     * InteractA: judges every captured interaction at least {@link #SETTLE_NANOS} old, as {@link WallChecks#drain}
     * (same marks, same teleport grace). Call from the thread that may read {@code blocks}, once per server tick.
     */
    public void drain(BlockView blocks, long now, long serverTeleportNanos, long mark, long markDone) {
        PoseClicks clicks = poseClicks;
        if (clicks != null && clicks.waiting()) {
            clicks.answer((x, y, z, swims, off, acked) -> LowPose.lowest(blocks, x, y, z, swims, off, acked));
        }
        CheckSettings s = settings(CheckType.INTERACT_A);
        for (Iterator<Query> it = proven.iterator(); it.hasNext(); ) {
            Query q = it.next();
            if (q.mark == 0) {
                q.mark = mark;
            }
            if (!s.enabled || near(q.nanos, serverTeleportNanos) || near(q.nanos, lastForcedNanos)
                    || now - q.nanos >= GRACE_NANOS) {
                it.remove();
                continue;
            }
            if (markDone >= q.mark) {
                it.remove();
                confirm(s, q, blocks);
            }
        }
        Query q;
        while ((q = queue.peek()) != null && now - q.nanos >= SETTLE_NANOS) {
            queue.poll();
            queued.decrementAndGet();
            if (!s.enabled || near(q.nanos, serverTeleportNanos) || near(q.nanos, lastForcedNanos)) {
                continue;
            }
            BlockView view = view(blocks, q);
            q.proof = sight.hiddenByBlocks(q.eye, q.target, view, q.ackedSequence);
            if (q.proof == null && !raysBlocked(q, view) || seenLower(q, blocks, view)) {
                wallJudged++;
                wallCheck.pass(s);
            } else if (proven.size() < MAX_QUEUED) {
                proven.add(q);
            }
        }
    }

    /**
     * True if the client can have had a lower pose there and sees the target from its eye. {@code q} goes on with that eye,
     * and without its look rays, which are the upright eyes'.
     */
    private boolean seenLower(Query q, BlockView blocks, BlockView view) {
        double bottom = q.lyingEye;
        if (!(bottom < q.eye[1])) {
            return false;
        }
        int pose = LowPose.lowest(blocks, (q.eye[0] + q.eye[3]) * 0.5D, q.feetY, (q.eye[2] + q.eye[5]) * 0.5D, q.maySwim,
                q.slack, q.ackedSequence);
        if (pose == SwimPose.OWN) {
            return false;
        }
        if (pose == SwimPose.CROUCHED) {
            bottom = q.crouchedEye;
        }
        if (!(bottom < q.eye[1])) {
            return false;
        }
        q.eye = q.eye.clone();
        q.eye[1] = bottom;
        q.rays = null;
        q.proof = sight.hiddenByBlocks(q.eye, q.target, view, q.ackedSequence);
        return q.proof == null;
    }

    private BlockView view(BlockView blocks, Query q) {
        without.view = cache.reset(blocks, q.nanos);
        without.x = q.x;
        without.y = q.y;
        without.z = q.z;
        return without;
    }

    private void confirm(CheckSettings s, Query q, BlockView blocks) {
        wallJudged++;
        BlockView view = view(blocks, q);
        if (seenLower(q, blocks, view)) {
            wallCheck.pass(s);
            return;
        }
        if (q.proof != null && LineOfSight.holds(q.eye, q.proof, view, q.ackedSequence)) {
            wallCheck.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "%s %d,%d,%d through a solid wall: every line of sight crosses the full blocks at %s",
                    q.dig ? "dug" : "clicked", q.x, q.y, q.z, q.proof.describe()));
            return;
        }
        if (raysBlocked(q, view)) {
            wallCheck.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "dug %d,%d,%d through a solid wall: every look that reaches it crosses the full block at %d,%d,%d "
                    + "first", q.x, q.y, q.z, q.wallX, q.wallY, q.wallZ));
            return;
        }
        wallCheck.pass(s);
    }

    /** True if interactions wait for {@link #drain}. Main thread only. */
    public boolean hasQueued() {
        PoseClicks clicks = poseClicks;
        return queued.get() > 0 || !proven.isEmpty() || clicks != null && clicks.waiting();
    }

    /** Drops interactions not judged yet (world change, quit). Main thread only. */
    public void clear() {
        while (queue.poll() != null) {
            queued.decrementAndGet();
        }
        proven.clear();
        PoseClicks clicks = poseClicks;
        if (clicks != null) {
            clicks.answer(null);
        }
    }

    private static boolean near(long nanos, long event) {
        return event != NEVER && nanos - event < GRACE_NANOS;
    }

    // ---- results ----------------------------------------------------------------------------------------------------

    /** InteractA: interactions judged against the blocks (main thread). */
    public long wallJudged() {
        return wallJudged;
    }

    /** InteractB: interactions with another player that might have stood in the way. */
    public long playerJudged() {
        return playerJudged;
    }

    /** InteractD: digs a bit-exact return to the look before them failed (silent rotations). */
    public long returnsFailed() {
        return returnsFailed;
    }

    /** InteractE: digs of full cubes whose face was judged (the eye outside the block). */
    public long facesJudged() {
        return facesJudged;
    }

    /** InteractC/D: digs judged. */
    public long digsJudged() {
        return digsJudged;
    }
}
