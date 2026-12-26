package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ClickFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * Block clicks ({@code C08} with a face) whose target the client could not have picked: ScaffoldA, B and C here, D and I
 * in {@link LookBack} (D's second rule in {@link BridgeTurns}), E in {@link AnchorRule}, F and H in {@link ClickedBlocks}.
 * See {@code docs/checks/scaffold.md}.
 */
public final class ScaffoldChecks extends ClickFamily
        implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    private static final CheckType[] TYPES = {CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C,
            CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_F,
            CheckType.SCAFFOLD_H, CheckType.SCAFFOLD_I, CheckType.SCAFFOLD_D};
    /** ScaffoldA, B and C: this many blocks off count a failure twice. */
    private static final double[] FULL_WEIGHT_AT = {0.5D, 0.5D, 1.0D};

    private final LookBack looks = new LookBack(sub(CheckType.SCAFFOLD_D), sub(CheckType.SCAFFOLD_I));
    private final AnchorRule anchor = new AnchorRule(sub(CheckType.SCAFFOLD_E));
    private final ClickedBlocks blocks = new ClickedBlocks(sub(CheckType.SCAFFOLD_F), sub(CheckType.SCAFFOLD_H));
    /** ScaffoldD's second rule, with its own buffer (the last of {@link #TYPES}). */
    private final BridgeTurns turns = new BridgeTurns(checks[TYPES.length - 1]);
    private final EdgeTie edgeTie = new EdgeTie();
    private final FaceClick click = new FaceClick();
    private final Aabb cube = new Aabb();
    private final Aabb grown = new Aabb();
    /** A click of this span was picked with the previous flying packet's look (1.11+): in a skipped tick. */
    private boolean pickedIdle;

    private int pendingFace = -1;
    private final int[] faces = new int[MAX_PENDING];
    private final int[] cursorX = new int[MAX_PENDING];
    private final int[] cursorY = new int[MAX_PENDING];
    private final int[] cursorZ = new int[MAX_PENDING];

    /** The skipped ticks counted in {@link #maxTicks}, and those ScaffoldB's clicks were picked in. */
    private final SkipClock skips = new SkipClock();
    private final SkipClock pickSkips = new SkipClock();
    /** The most client ticks so far: one per flying packet plus the ticks each span may have skipped. */
    private long maxTicks;
    private long judged;

    public ScaffoldChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cx, int cy, int cz) {
        int face = pendingFace;
        pendingFace = -1;
        SelfState self = player.self();
        if (face < 0 || face > 5 || pending == MAX_PENDING || !self.hasPosition() || !self.hasLook()
                || player.selfPossiblyRiding() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        // State at arrival: the eye of the previous tick and its rotation, before this tick's flying packet.
        int i = keep(player, x, y, z, player.gameMode().possibly(GameModeTracker.CREATIVE));
        faces[i] = face;
        cursorX[i] = cx;
        cursorY[i] = cy;
        cursorZ[i] = cz;
        turns.arrived(i, self, eyeX[i], eyeZ[i], eyeCount[i]);
        double lying = lowers[i] ? pick.lowerEye(SwimPose.LYING) : Double.NaN;
        if (pick.insideHits() && eyeInBlock(i, slack[i], lying < lowestEye(i) ? lying : lowestEye(i))) {
            // 1.14+: a pick that starts inside the block hits it there (VoxelShape.clip, "inside"), off every face.
            blocks.insideOf(x, y, z);
        }
        looks.click();
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        // A client that skips idle ticks (1.9-1.21.1): the span may hold ticks without a packet, which did not turn.
        int gap = 0;
        int pickGap = 0;
        if (skipping) {
            gap = skips.most(player, nanos);
            skips.take(gap);
            skips.settle(player);
            pickGap = pickSkips.most(player, nanos);
        }
        maxTicks += 1L + gap;
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick()
                || player.selfPossiblyRiding();
        looks.tick(player, maxTicks, blind);
        turns.tick(player.self(), blind || gap > 0);
        if (blind) {
            // Teleport, respawn, world change, camera or vehicle: E never chains a click across it, clicked or not.
            anchor.reset();
            turns.reset();
        }
        if (poseClicks != null) {
            judgeAnswered(player);
        }
        looks.judgeSnaps(player);
        int n = pending;
        pending = 0;
        pendingFace = -1;
        looks.judgeReturn(player, n > 0 && !blind);
        if (n == 0 || player.camera().cameraAwayThisTick()) {
            if (skipping) {
                pickSkips.settle(player);
            }
            return;
        }
        boolean rotationKnown = !player.rotationForcedThisTick();
        float curYaw = player.self().yaw();
        float curPitch = player.self().pitch();
        CheckConfig c = config.get();
        pickedIdle = false;
        for (int i = 0; i < n; i++) {
            judged++;
            setCube(i);
            judgeFace(player, i, c.get(CheckType.SCAFFOLD_A), curYaw, curPitch, pickGap > 0);
            boolean looked = rotationKnown
                    && judgeRay(player, i, curYaw, curPitch, pickGap > 0, c.get(CheckType.SCAFFOLD_B));
            judgeReach(player, i, c.get(CheckType.SCAFFOLD_C));
            if (looked) {
                judgeAnchor(player, i, pickGap > 0);
            } else {
                anchor.reset();
            }
            turns.judge(player, this, i, maxTicks, faces[i], blockX[i], blockY[i], blockZ[i], slack[i], curYaw, curPitch,
                    looked && gap == 0 && pickGap == 0);
        }
        if (skipping) {
            if (pickedIdle) {
                pickSkips.take(1);
            }
            pickSkips.settle(player);
        }
    }

    /** {@link #cube}: the 1/16 cell the click's cursor names. */
    private void setCube(int i) {
        double cell = FaceClick.CUBE;
        cube.set(blockX[i] + cursorX[i] * cell, blockY[i] + cursorY[i] * cell, blockZ[i] + cursorZ[i] * cell,
                blockX[i] + (cursorX[i] + 1) * cell, blockY[i] + (cursorY[i] + 1) * cell,
                blockZ[i] + (cursorZ[i] + 1) * cell);
    }

    // ---- ScaffoldE's part of a click -------------------------------------------------------------------------------

    /** The click with the ray ScaffoldB found for it. */
    private FaceClick faceClick(int i) {
        FaceClick c = click;
        c.face = faces[i];
        c.block[0] = blockY[i];
        c.block[1] = blockZ[i];
        c.block[2] = blockX[i];
        c.cursor[0] = cursorY[i];
        c.cursor[1] = cursorZ[i];
        c.cursor[2] = cursorX[i];
        c.eye[0] = eyeBaseY[i] + eyeHeights[i * BlockPick.MAX_EYES + hitEye];
        c.eye[1] = eyeZ[i];
        c.eye[2] = eyeX[i];
        c.slack = slack[i];
        c.lookFormula = pick.lookFormula();
        c.yaw = hitYaw;
        c.pitch = hitPitch;
        c.trig = hitTrig;
        return c;
    }

    private void judgeAnchor(PlayerContext player, int i, boolean idlePossible) {
        FaceClick c = faceClick(i);
        if (!c.onCubeFace() || !eyeKnown(i) || !c.findPoint()) {
            // A smaller shape (ladder, slab, chest, ...): its face is not the cube's plane the miss is measured on. Or
            // the eye height or the hit point is not certain.
            anchor.reset();
        } else if (idlePossible && c.grazes(settings(CheckType.SCAFFOLD_E).margin)) {
            // Not the look that clicked: another one did, in a tick the client skipped.
            pickedIdle = true;
            anchor.reset();
        } else {
            anchor.click(player, c, maxTicks);
        }
    }

    /**
     * The eye height of the ray ScaffoldB found is the only one the client's packets allow, or the upright one of a
     * sprinting 1.13+ client. A swimmer's or a crawling client's own ray (eye at 0.4) meets the face elsewhere, so its
     * points computed from the upright eye repeat no more than chance.
     */
    private boolean eyeKnown(int i) {
        return eyeCount[i] == 1
                || eyeCount[i] == 2 && hitEye == 1 && lowestEye(i) == BlockPick.SWIM_EYE_HEIGHT;
    }

    /** The eye ({@code low} to the highest one above the feet) may be inside the clicked block's cube, {@code sl} grown. */
    private boolean eyeInBlock(int i, double sl, double low) {
        return eyeX[i] > blockX[i] - sl && eyeX[i] < blockX[i] + 1 + sl
                && eyeZ[i] > blockZ[i] - sl && eyeZ[i] < blockZ[i] + 1 + sl
                && eyeBaseY[i] + highestEye(i) > blockY[i] - sl && eyeBaseY[i] + low < blockY[i] + 1 + sl;
    }

    /** ScaffoldA: how far the eye is behind the clicked face's plane, or 0. */
    private void judgeFace(PlayerContext player, int i, CheckSettings s, float curYaw, float curPitch,
                           boolean idlePossible) {
        double high = eyeBaseY[i] + highestEye(i);
        double sl = slack[i] + s.margin;
        if (eyeInBlock(i, sl, lowestEye(i))) {
            // The eye may be inside the clicked block: the ray then starts inside it and leaves through any face.
            pass(0, s);
            return;
        }
        double behind;
        switch (faces[i]) {
            case 0: // down: the ray comes from below
                behind = eyeBaseY[i] + lowestEye(i) - cube.maxY;
                break;
            case 1: // up
                behind = cube.minY - high;
                break;
            case 2: // north (-z)
                behind = eyeZ[i] - cube.maxZ;
                break;
            case 3: // south (+z)
                behind = cube.minZ - eyeZ[i];
                break;
            case 4: // west (-x)
                behind = eyeX[i] - cube.maxX;
                break;
            default: // east (+x)
                behind = cube.minX - eyeX[i];
                break;
        }
        behind -= sl;
        if (behind <= 0.0D || !s.enabled) {
            pass(0, s);
            return;
        }
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            double eye = lowerEye(i, p) ? oneEye[0] : Double.NaN;
            if (eyeInBlock(i, sl, eye) || faces[i] == 0 && eyeBaseY[i] + eye - cube.maxY <= sl) {
                ask(player, i, 0, p, behind);
                return;
            }
        }
        rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i], idlePossible,
                yaws, pitches);
        if (edgeTie.explains(this, i, faces[i], blockX[i], blockY[i], blockZ[i], eyeX[i], eyeBaseY[i] + lowestEye(i),
                eyeBaseY[i] + highestEye(i), eyeZ[i], slack[i] - NUMERIC_SLACK + EdgeTie.SLACK + s.margin)) {
            pass(0, s);
            return;
        }
        failFace(player, s, behind, FaceClick.name(faces[i]), blockX[i], blockY[i], blockZ[i], behind + sl);
    }

    private void failFace(PlayerContext player, CheckSettings s, double behind, String face, int x, int y, int z,
                          double by) {
        fail(player, 0, s, behind, weight(0, behind), String.format("clicked face %s of %d,%d,%d from %.2f behind it",
                face, x, y, z, by));
    }

    /** ScaffoldB: no candidate ray passes through the hit point. */
    private boolean judgeRay(PlayerContext player, int i, float curYaw, float curPitch, boolean idlePossible,
                             CheckSettings s) {
        if (eyeInBlock(i, slack[i] + s.margin, lowestEye(i))) {
            // Head inside the clicked block (suffocating, glitched into a wall): the pick starts inside it, where a
            // position off by the omitted-move radius moves the exit point along the face. Not judged.
            return false;
        }
        grown.copyFrom(cube).expand(slack[i] + s.margin);
        rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i],
                idlePossible, yaws, pitches);
        ownEyes(i);
        if (rays(i, grown, false) == 0.0D) {
            // From 1.11 only a tick without a flying packet picks with the look before this packet's.
            // From 1.21.11 its yaw alone goes with every pick.
            pickedIdle |= idlePossible && !pick.headYaw()
                    && (hitPitch != curPitch || hitYaw != curYaw && !pick.itemPick());
            pass(1, s);
            return true;
        }
        if (!s.enabled) {
            pass(1, s);
        } else {
            double miss = rays(i, grown, true);
            int pose = lowerPose(i, slack[i] + s.margin);
            if (pose != SwimPose.OWN) {
                ask(player, i, 1, pose, miss);
                return false;
            }
            fail(player, 1, s, miss, weight(1, miss), String.format("look missed the clicked point of %d,%d,%d by %.2f "
                    + "(yaw %.1f, pitch %.1f)", blockX[i], blockY[i], blockZ[i], miss, curYaw, curPitch));
        }
        return false;
    }

    // ---- rays for BridgeTurns and EdgeTie -------------------------------------------------------------------------------

    /** Whether a ray from click {@code i}'s own eyes along the candidate rotations set last enters {@code box}. */
    boolean enters(int i, Aabb box) {
        ownEyes(i);
        return rays(i, box, false) == 0.0D;
    }

    /** As {@link #enters(int, Aabb)} along the first {@code n} of these rotations instead. */
    boolean enters(int i, Aabb box, float[] yawsIn, float[] pitchesIn, int n) {
        System.arraycopy(yawsIn, 0, yaws, 0, n);
        System.arraycopy(pitchesIn, 0, pitches, 0, n);
        rotations = n;
        return enters(i, box);
    }

    // ---- ScaffoldA-C, 1.9+: clicks only the eye of a lower pose explains ----------------------------------------------

    /**
     * The first lower pose from whose eye a candidate ray enters {@link #grown}, or whose eye may be inside the clicked
     * block, {@code sl} grown; {@link SwimPose#OWN} if there is none.
     */
    private int lowerPose(int i, double sl) {
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (lowerEye(i, p) && (eyeInBlock(i, sl, oneEye[0]) || rays(i, grown, false) == 0.0D)) {
                return p;
            }
        }
        return SwimPose.OWN;
    }

    /**
     * Click {@code i} passes {@code check} (0-2: A, B, C) from the eye of {@code pose} and is {@code miss} off without: the
     * main thread looks whether the client can have had that pose. Neither a pass nor a failure if too many already wait.
     */
    private void ask(PlayerContext player, int i, int check, int pose, double miss) {
        int slot = askPose(i, pose, player.latency().ackedSequence());
        if (slot < 0) {
            return;
        }
        PoseClicks clicks = poseClicks;
        clicks.check[slot] = check;
        clicks.miss[slot] = miss;
        clicks.blockX[slot] = blockX[i];
        clicks.blockY[slot] = blockY[i];
        clicks.blockZ[slot] = blockZ[i];
        clicks.face[slot] = faces[i];
        clicks.ask(slot);
    }

    /** Whether clicks wait for {@link #drain}. Any thread. */
    public boolean hasQueued() {
        PoseClicks clicks = poseClicks;
        return clicks != null && clicks.waiting();
    }

    /**
     * Main thread: whether the player can have had the lower pose at the clicks only its eye explains. They are judged on
     * its next tick, on its network thread.
     */
    public void drain(MotionView world) {
        PoseClicks clicks = poseClicks;
        if (clicks != null && clicks.waiting()) {
            clicks.answer(world::lowestPose);
        }
    }

    /** Judges the clicks {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        PoseClicks clicks = poseClicks;
        for (int k = clicks.take(); k >= 0; k = clicks.take()) {
            int check = clicks.check[k];
            CheckSettings s = settings(TYPES[check]);
            double miss = clicks.miss[k];
            if (clicks.possible(k) || !s.enabled) {
                pass(check, s);
            } else if (check == 0) {
                failFace(player, s, miss, FaceClick.name(clicks.face[k]), clicks.blockX[k], clicks.blockY[k], clicks.blockZ[k], miss);
            } else if (check == 1) {
                fail(player, 1, s, miss, weight(1, miss), String.format("look missed the clicked point of %d,%d,%d by "
                        + "%.2f, with room to stand and no water around", clicks.blockX[k], clicks.blockY[k],
                        clicks.blockZ[k], miss));
            } else {
                fail(player, 2, s, miss, weight(2, miss), String.format("clicked %d,%d,%d from %.2f blocks over the "
                        + "reach, with room to stand and no water around", clicks.blockX[k], clicks.blockY[k],
                        clicks.blockZ[k], miss));
            }
        }
    }

    /** ScaffoldC: the hit point lies beyond the block reach from both eye heights. */
    private void judgeReach(PlayerContext player, int i, CheckSettings s) {
        double nearest = Double.POSITIVE_INFINITY;
        for (int e = eyeCount[i] - 1; e >= 0; e--) {
            nearest = Math.min(nearest, eyeDistance(i, eyeHeights[i * BlockPick.MAX_EYES + e]));
        }
        double excess = nearest - reach[i] - slack[i] - s.margin;
        if (excess <= 0.0D || !s.enabled) {
            pass(2, s);
            return;
        }
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (lowerEye(i, p) && eyeDistance(i, oneEye[0]) <= reach[i] + slack[i] + s.margin) {
                ask(player, i, 2, p, excess);
                return;
            }
        }
        fail(player, 2, s, excess, weight(2, excess), String.format("clicked %d,%d,%d from %.2f blocks (reach %.1f)", blockX[i],
                blockY[i], blockZ[i], nearest, reach[i]));
    }

    /** From an eye {@code height} above the feet of click {@code i} to the nearest point of its 1/16 cell. */
    private double eyeDistance(int i, double height) {
        return Intersections.pointDistance(eyeX[i], eyeBaseY[i] + height, eyeZ[i], cube);
    }

    private void pass(int i, CheckSettings s) {
        checks[i].pass(s);
    }

    private static double weight(int i, double magnitude) {
        return 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT[i]);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, double weight, String detail) {
        checks[i].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    // ---- ScaffoldF and H (main thread) -------------------------------------------------------------------------------

    /**
     * Main thread: the client clicked ({@code C08} with a face) the block at {@code x, y, z}, which held {@code state}
     * ({@code id << 4 | data}) on its screen at the click for certain (the platform's {@code BlockSync} decides that).
     * {@code info}: the click's face and cursor, {@code face << 24 | cx << 16 | cy << 8 | cz}, or -1 if not known.
     */
    public void clickedBlock(PlayerContext player, int x, int y, int z, int state, int info) {
        blocks.clicked(player, x, y, z, state, info);
    }

    /**
     * Main thread: as {@link #clickedBlock} for a block the client placed itself, which held {@code state} on its screen
     * or air. ScaffoldF does not judge it (the block is not settled); ScaffoldH holds for both, since a block click on air
     * is not possible.
     */
    public void ownBlockClicked(PlayerContext player, int x, int y, int z, int state, int info) {
        blocks.ownClicked(player, x, y, z, state, info);
    }

    /** ScaffoldH: block clicks on a full cube or a slab-like box the client held, judged for their hit point. */
    public long facesJudged() {
        return blocks.facesJudged;
    }

    /** ScaffoldF: block clicks whose block was certain on the client. */
    public long clicksJudged() {
        return blocks.clicksJudged;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.SCAFFOLD_A || type == CheckType.SCAFFOLD_B || type == CheckType.SCAFFOLD_C
                || type == CheckType.SCAFFOLD_D || type == CheckType.SCAFFOLD_E || type == CheckType.SCAFFOLD_F
                || type == CheckType.SCAFFOLD_H || type == CheckType.SCAFFOLD_I;
    }

    /** Block clicks judged. */
    public long judged() {
        return judged;
    }

    /** ScaffoldI: block clicks whose excursion was decided (an exact return covered them or the window passed). */
    public long returnsJudged() {
        return looks.returnsJudged;
    }

    /** ScaffoldD's second rule: bridge blocks placed from the ground without shift while walking off the edge. */
    public long bridgeBlocksJudged() {
        return turns.judged;
    }

    /** ScaffoldD's second rule: judged bridge blocks hit only with their click tick's pitch. */
    public long bridgeBlocksTurned() {
        return turns.turnedBlocks;
    }

    /** ScaffoldD's second rule: the longest run of turned bridge blocks. */
    public int longestBridgeRun() {
        return turns.longest;
    }

    /** ScaffoldD: click ticks whose looks around them were judged. */
    public long snapsJudged() {
        return looks.snapsJudged;
    }

    /** ScaffoldE: clicks whose aim had to move from the previous click's look to hit their cell. */
    public long anchorsJudged() {
        return anchor.judged;
    }
}
