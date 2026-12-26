package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.ClickFamily;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * ScaffoldD's second rule: a bridge built block after block straight backwards at walking speed, from the ground and
 * without shift, where every block's click hit its face only with the pitch the client turned to in that click's own
 * tick. No allocation.
 *
 * <p>Walking off an edge without shift leaves about 1.4 ticks before the player falls. With one look held still, the
 * face below the edge is under the crosshair for at most 0.115 blocks of that walk, and the edge comes 0.08 blocks later
 * in the stride with each block, so a held look places at most two blocks in a row this way. A module turns to each
 * block in the tick it clicks; a hand would need to turn onto every face in the one tick it can be hit.
 */
final class BridgeTurns {

    /** Blocks per tick along the clicked face's normal in the tick before the click (walking: 0.216, a fresh start 0.2 in its 5th tick). */
    static final double WALKING = 0.2D;
    /** Bridge blocks in a row, each turned onto in its click's tick, from which each such block fails. */
    static final int RUN = 8;
    /** Most ticks between two blocks of one run. */
    static final long MAX_GAP = 40L;
    /** Against ScaffoldD's threshold (2.5): the run's 8th block fails, its 9th confirms. */
    static final double WEIGHT = 1.25D;
    /** Earlier rotations: 3 yaws by 2 pitches. */
    private static final int MAX_EARLIER = 6;

    private final SubCheck check;
    private final Aabb face = new Aabb();
    private final float[] yaws = new float[MAX_EARLIER];
    private final float[] pitches = new float[MAX_EARLIER];

    // At each click's arrival: on the ground, upright for certain, the feet, the rotations and the last tick's step.
    private final boolean[] ground = new boolean[ClickFamily.MAX_PENDING];
    private final boolean[] upright = new boolean[ClickFamily.MAX_PENDING];
    private final double[] feetY = new double[ClickFamily.MAX_PENDING];
    private final float[] prevYaw = new float[ClickFamily.MAX_PENDING];
    private final float[] prevPitch = new float[ClickFamily.MAX_PENDING];
    private final float[] tickYaw = new float[ClickFamily.MAX_PENDING];
    private final float[] tickPitch = new float[ClickFamily.MAX_PENDING];
    private final boolean[] stepKnown = new boolean[ClickFamily.MAX_PENDING];
    private final double[] stepX = new double[ClickFamily.MAX_PENDING];
    private final double[] stepZ = new double[ClickFamily.MAX_PENDING];

    /** The position of the last tick and its step from the one before, if both were exact and no tick was skipped. */
    private double lastX;
    private double lastZ;
    private boolean lastExact;
    private double lastStepX;
    private double lastStepZ;
    private boolean lastStepKnown;

    private int run;
    private long last = Long.MIN_VALUE / 2L;
    /** Bridge blocks judged: placed from the ground without shift while walking off the edge. */
    long judged;
    /** Of those, hit only with the pitch of the click's tick; and the longest run of them. */
    long turnedBlocks;
    int longest;

    BridgeTurns(SubCheck check) {
        this.check = check;
    }

    /** A teleport, respawn, camera or vehicle: no run goes across it. */
    void reset() {
        run = 0;
    }

    /** A flying packet ended a tick; {@code unknown}: its position may not be the client's own, or ticks were skipped. */
    void tick(SelfState self, boolean unknown) {
        boolean exact = !unknown && self.hasPosition() && self.positionExact();
        lastStepKnown = exact && lastExact;
        lastStepX = self.x() - lastX;
        lastStepZ = self.z() - lastZ;
        lastX = self.x();
        lastZ = self.z();
        lastExact = exact;
    }

    /** Click {@code i} arrived, before its tick's flying packet: from the eye {@code eyeX, eyeZ}, {@code eyes} heights. */
    void arrived(int i, SelfState self, double eyeX, double eyeZ, int eyes) {
        ground[i] = self.onGround();
        upright[i] = !self.sneaking() && !self.eyeHeightUncertain() && eyes == 1;
        feetY[i] = self.baseY();
        prevYaw[i] = self.yaw();
        prevPitch[i] = self.pitch();
        tickYaw[i] = self.tickYaw();
        tickPitch[i] = self.tickPitch();
        stepKnown[i] = lastStepKnown && lastExact && eyeX == lastX && eyeZ == lastZ;
        stepX[i] = lastStepX;
        stepZ[i] = lastStepZ;
    }

    /**
     * Click {@code i} on face {@code f} of block {@code x, y, z} in tick {@code tick}, with this tick's rotation. Only a
     * bridge block counts: a side face of the block the feet stand level with. {@code looked}: ScaffoldB found a ray, the
     * rotation is the client's own and no tick was skipped. {@code slack}: how far the eye may be off.
     */
    void judge(PlayerContext player, ScaffoldChecks rays, int i, long tick, int f, int x, int y, int z, double slack,
               float curYaw, float curPitch, boolean looked) {
        if (f < 2 || y != (int) Math.floor(feetY[i]) - 1 || tick == last) {
            return; // not a bridge block, or a second click in the tick (it used the same pick)
        }
        if (tick - last > MAX_GAP) {
            run = 0;
        }
        last = tick;
        // Along the face's outward normal: north -z, south +z, west -x, east +x.
        double out = f == 2 ? -stepZ[i] : f == 3 ? stepZ[i] : f == 4 ? -stepX[i] : stepX[i];
        double speed = stepKnown[i] ? out : 0.0D;
        if (!looked || !ground[i] || !upright[i] || speed < WALKING) {
            run = 0;
            return;
        }
        judged++;
        CheckSettings s = check.settings();
        if (!turnedOnto(rays, i, f, x, y, z, slack, curYaw, curPitch, s.margin) || !s.enabled) {
            run = 0;
            check.pass();
            return;
        }
        turnedBlocks++;
        run++;
        longest = Math.max(longest, run);
        if (run >= RUN) {
            check.failWeighted(player, WEIGHT, run, String.format("bridged %d blocks in a row walking off their edges "
                    + "without shift, each hit only by a pitch turn in its click's tick (%.1f to %.1f, %.2f b/t)", run,
                    prevPitch[i], curPitch, speed));
        }
    }

    /**
     * The face is met only with the pitch of the click's own tick: no ray with an earlier pitch (the last packet's and the
     * last tick-ending one's, each moved {@code margin} degrees towards this one), with any of the candidate yaws, from
     * any of the click's eyes, meets the face (grown by {@code slack}).
     */
    private boolean turnedOnto(ScaffoldChecks rays, int i, int f, int x, int y, int z, double slack, float curYaw,
                               float curPitch, double margin) {
        float from = prevPitch[i];
        if (curPitch == from || tickPitch[i] == curPitch) {
            return false;
        }
        int n = 0;
        for (int a = 0; a < 3; a++) {
            float yaw = a == 0 ? prevYaw[i] : a == 1 ? curYaw : tickYaw[i];
            if (a == 1 && yaw == prevYaw[i] || a == 2 && (yaw == prevYaw[i] || yaw == curYaw)) {
                continue;
            }
            for (int b = 0; b < 2; b++) {
                float pitch = b == 0 ? from : tickPitch[i];
                if (b == 1 && pitch == from) {
                    continue;
                }
                double turn = curPitch - pitch;
                yaws[n] = yaw;
                pitches[n] = (float) (pitch + Math.copySign(Math.min(margin, Math.abs(turn)), turn));
                n++;
            }
        }
        FaceClick.planes(face, x, y, z, f, -1, slack);
        return !rays.enters(i, face, yaws, pitches, n);
    }
}
