package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** ScaffoldD's second rule ({@link BridgeTurns}) and ScaffoldA at an exact block edge. */
class BridgeTurnsTest {

    private static final long MS = 1_000_000L;
    private static final double EYE = (double) 1.62F;
    /** Walking speed on the ground (0.098 / (1 - 0.546)). */
    private static final double WALK = 0.21585D;
    /** Facing -x: walking backwards goes +x, off the east faces of the bridge's blocks. */
    private static final float YAW = 90.0F;
    /** The look held between blocks: it meets the top of the last block, not its east face. */
    private static final float HELD = 80.0F;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final ScaffoldChecks checks = new ScaffoldChecks(CheckConfig::defaults, violations::add);
    private long t;
    private double x = 0.5D;
    private final double y = 64.0D;
    private double z = 0.5D;
    private float pitch = HELD;
    /** The bridge's last block: x of the block at y 63, z 0. */
    private int last;

    BridgeTurnsTest() {
        player.addListeners(checks);
    }

    private void flying(float yaw, float pitch) {
        t += 50 * MS;
        player.clientFlying(t, true, x, y, z, true, yaw, pitch, true);
        this.pitch = pitch;
    }

    private void click(int bx, int by, int bz, int face, double hx, double hy, double hz) {
        player.clientBlockPlace(t, face);
        player.placeTarget(t, bx, by, bz, (int) ((float) (hx - bx) * 16.0F) & 0xFF,
                (int) ((float) (hy - by) * 16.0F) & 0xFF, (int) ((float) (hz - bz) * 16.0F) & 0xFF);
    }

    /**
     * Walks backwards at {@code speed} until the eye is past the east face of the last block, then clicks it with a pitch
     * aimed from that eye at the face's middle, sent in the click's own tick ({@code turn}) or already in the tick before.
     */
    private void bridgeBlock(double speed, boolean turn, boolean sneak) {
        double plane = last + 1.0D;
        while (x + speed - plane <= 0.01D) {
            x += speed;
            flying(YAW, HELD);
        }
        x += speed;
        float aim = (float) Math.toDegrees(Math.atan2(y + EYE - 63.5D, x - plane));
        if (!turn) {
            flying(YAW, aim); // the look reached the face a tick before the click
        } else {
            flying(YAW, HELD);
        }
        if (sneak) {
            player.clientEntityAction(t, ConnectionEvents.ACTION_START_SNEAKING);
        }
        Vec3 d = LookVector.vanilla(YAW, aim, new Vec3());
        double k = (plane - x) / d.x;
        double eyeY = y + (sneak ? (double) 1.54F : EYE);
        click(last, 63, 0, 5, plane, eyeY + d.y * k, z + d.z * k);
        // The click's tick: the look of its flying packet, from the eye the click came from.
        x += speed;
        flying(YAW, aim);
        if (sneak) {
            player.clientEntityAction(t, ConnectionEvents.ACTION_STOP_SNEAKING);
        }
        last++;
    }

    @Test
    void aModuleTurningOntoEachFaceInItsClickTickFailsScaffoldD() {
        flying(YAW, HELD);
        for (int b = 0; b < 7; b++) {
            bridgeBlock(WALK, true, false);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_D), violations.toString());
        bridgeBlock(WALK, true, false);
        assertEquals(1, checks.failures(CheckType.SCAFFOLD_D), violations.toString());
        bridgeBlock(WALK, true, false);
        assertEquals(1, checks.violations(CheckType.SCAFFOLD_D), violations.toString());
        assertEquals(9, checks.bridgeBlocksJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_A) + checks.failures(CheckType.SCAFFOLD_B));
    }

    @Test
    void aLookOnTheFaceBeforeTheClickTickPasses() {
        flying(YAW, HELD);
        for (int b = 0; b < 20; b++) {
            bridgeBlock(WALK, false, false);
        }
        assertEquals(20, checks.bridgeBlocksJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_D), violations.toString());
    }

    @Test
    void aBlockPlacedWithShiftOrSlowerEndsTheRun() {
        flying(YAW, HELD);
        for (int round = 0; round < 3; round++) {
            for (int b = 0; b < 7; b++) {
                bridgeBlock(WALK, true, false);
            }
            if (round == 0) {
                bridgeBlock(WALK, true, true);
            } else if (round == 1) {
                bridgeBlock(0.15D, true, false);
            }
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_D), violations.toString());
        // The block placed sneaking and the slow one are not judged.
        assertEquals(21, checks.bridgeBlocksJudged());
    }

    @Test
    void aClickExactlyOnAnEdgeNamesTheFaceVanillaNames() {
        // After a teleport to a block's centre with yaw 225: the ray meets the corner of (3, 65, -1) exactly, on its east
        // and its south plane at once; Block.collisionRayTrace names the east face (x before z), behind the eye's x.
        x = 3.5D;
        flying(225.0F, 0.0F);
        click(3, 65, -1, 5, 4.0D, 65.62D, 0.0D);
        flying(225.0F, 0.0F);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_A), violations.toString());
        // The same corner from the east side, behind the south plane: the tie names the east face, which the eye sees, so
        // a client that names the south face did not pick it.
        x = 4.5D;
        z = -0.5D;
        flying(45.0F, 0.0F);
        click(3, 65, -1, 3, 4.0D, 65.62D, 0.0D);
        flying(45.0F, 0.0F);
        assertEquals(1, checks.failures(CheckType.SCAFFOLD_A), violations.toString());
    }
}
