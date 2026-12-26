package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * ScaffoldA at an exact block edge. A ray that enters a block at an edge is on two of its planes at once, and
 * {@code Block.collisionRayTrace} names the first of west, east, down, up, north, south: that may be the face whose plane
 * the eye is behind (an exact corner after a teleport to a block's centre with a yaw of 45 degrees, for one). No
 * allocation.
 */
final class EdgeTie {

    /** Double rounding only: the tie is exact, and every trig variant is tried exactly (not ScaffoldB's 0.01). */
    static final double SLACK = 1.0e-4D;
    /** Each face's place in {@code Block.collisionRayTrace}'s order: west, east, down, up, north, south. */
    private static final int[] RANK = {2, 3, 4, 5, 0, 1};

    private final Aabb edge = new Aabb();

    /**
     * A ray of click {@code i} (the candidate rotations {@code rays} holds) passes, within {@code sl}, through the edge of
     * the named face {@code f} of block {@code x, y, z} with a face that comes later in that order and that the eye
     * ({@code eyeX, eyeZ}, from {@code lowEye} to {@code highEye}) is in front of. A face that comes earlier than the one
     * the eye sees is never explained: the tie would have named the earlier one.
     */
    boolean explains(ScaffoldChecks rays, int i, int f, int x, int y, int z, double eyeX, double lowEye, double highEye,
                     double eyeZ, double sl) {
        for (int g = 0; g < 6; g++) {
            if (g >> 1 == f >> 1 || RANK[g] < RANK[f] || !inFront(g, x, y, z, eyeX, lowEye, highEye, eyeZ)) {
                continue;
            }
            FaceClick.planes(edge, x, y, z, f, g, sl);
            if (rays.enters(i, edge)) {
                return true;
            }
        }
        return false;
    }

    /** Every eye is on the outer side of the plane of face {@code g} of block {@code x, y, z}. */
    private static boolean inFront(int g, int x, int y, int z, double eyeX, double lowEye, double highEye, double eyeZ) {
        switch (g) {
            case 0:
                return highEye <= y;
            case 1:
                return lowEye >= y + 1;
            case 2:
                return eyeZ <= z;
            case 3:
                return eyeZ >= z + 1;
            case 4:
                return eyeX <= x;
            default:
                return eyeX >= x + 1;
        }
    }
}
