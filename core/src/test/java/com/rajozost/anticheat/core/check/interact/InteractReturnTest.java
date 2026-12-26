package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** InteractD's exact-return rule on a silent-rotation Breaker and on a hand that turns to dig and back. */
class InteractReturnTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final InteractChecks checks = new InteractChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    InteractReturnTest() {
        ctx.addListeners(checks);
    }

    private void dig(int action, int x, int y, int z) {
        ctx.clientDigging(t, action);
        ctx.digTarget(t, x, y, z, 26, 0, 0);
    }

    private void look(float yaw, float pitch) {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    @Test
    void silentRotationDigsFailInteractD() {
        // A Breaker with silent rotations: the camera looks ahead (yaw 10.3, pitch 5.7); for the START and the FINISH
        // the module turns to the bed behind and below, and hands the camera's look back the next tick.
        float yaw = 10.3F;
        float pitch = 5.7F;
        for (int bed = 0; bed < 6; bed++) {
            look(yaw, pitch);
            look(yaw, pitch);
            look(yaw + 140.0F, 48.0F);
            dig(ConnectionEvents.DIG_START, bed, 63, 3);
            look(yaw, pitch);
            look(yaw, pitch);
            look(yaw + 140.0F, 48.0F);
            dig(ConnectionEvents.DIG_FINISH, bed, 63, 3);
            look(yaw, pitch);
            yaw += 0.15F * 3;
        }
        assertTrue(checks.returnsFailed() >= 10, "returns " + checks.returnsFailed());
        assertTrue(checks.violations(CheckType.INTERACT_D) > 0, raised.toString());
    }

    @Test
    void silentRotationsThatDigBeforeTheTurnIsOverFailInteractD() {
        // The module turns to the middle of a block at the player's feet in two ticks and digs as soon as its look is on
        // the block, half the way there.
        for (int k = 0; k < 8; k++) {
            look(34.0F, 53.0F);
            dig(ConnectionEvents.DIG_START, 0, 63, 1);
            look(17.0F, 59.0F);
            look(0.0F, 65.0F);
            look(17.0F, 59.0F);
            look(34.0F, 53.0F);
        }
        // The first is held until the second.
        assertEquals(7, checks.returnsFailed(), raised.toString());
        assertTrue(checks.violations(CheckType.INTERACT_D) > 0, raised.toString());
    }

    @Test
    void digsOnTheWayBackAreNoSilentRotation() {
        // A player digs a block, turns to a fight and digs the block again as the look comes back to it: a 0.4-degree
        // mouse stops twice within a minute on the look it left (#469).
        for (int fight = 0; fight < 2; fight++) {
            float other = 0.4F * 11 * fight;
            look(4.0F, 35.6F + other);
            dig(ConnectionEvents.DIG_START, 0, 63, 3);
            look(4.0F, 35.2F);
            dig(ConnectionEvents.DIG_ABORT, 0, 63, 3);
            look(76.0F + other, 48.0F);
            look(128.0F - other, 52.4F);
            look(60.0F + other, 41.2F);
            look(11.6F, 36.4F + other);
            dig(ConnectionEvents.DIG_START, 0, 63, 3);
            look(6.4F + other, 35.6F);
            look(4.0F, 35.2F);
        }
        assertEquals(0, raised.size(), raised.toString());
    }

    @Test
    void oneChanceReturnOfACoarseMouseIsNoFailure() {
        // A 0.4-degree mouse comes back to the exact look of a dig once (#325).
        look(10.0F, 5.6F);
        look(10.0F, 6.0F);
        look(80.0F, 28.0F);
        dig(ConnectionEvents.DIG_START, 1, 63, 3);
        look(80.0F, 28.0F);
        look(10.0F, 6.0F);
        assertEquals(0, checks.returnsFailed(), raised.toString());
        // Again right after it: no chance any more.
        look(80.0F, 28.0F);
        dig(ConnectionEvents.DIG_START, 1, 63, 3);
        look(80.0F, 28.0F);
        look(10.0F, 6.0F);
        assertEquals(1, checks.returnsFailed(), raised.toString());
    }

    @Test
    void handTurningToDigAndBackIsNoReturn() {
        // A player turns to a block, digs it, and turns back by hand: the mouse never sums to the same look again.
        Random r = new Random(7);
        float yaw = 10.3F;
        float pitch = 5.7F;
        for (int k = 0; k < 200; k++) {
            look(yaw, pitch);
            int steps = 5 + r.nextInt(3);
            float dy = 120.0F + r.nextInt(400) * 0.15F;
            float dp = 30.0F + r.nextInt(100) * 0.15F;
            for (int j = 1; j <= steps; j++) {
                look(yaw + dy * j / steps, pitch + dp * j / steps);
            }
            dig(ConnectionEvents.DIG_START, k, 63, 3);
            look(yaw + dy, pitch + dp);
            float endYaw = yaw;
            float endPitch = pitch;
            for (int j = steps - 1; j >= 0; j--) {
                endYaw = yaw + dy * j / steps + miss(r);
                endPitch = pitch + dp * j / steps + miss(r);
                look(endYaw, endPitch);
            }
            // The hand goes on from where it stopped.
            yaw = endYaw;
            pitch = endPitch;
        }
        assertEquals(0, checks.returnsFailed(), raised.toString());
        assertTrue(checks.digsJudged() >= 150, "judged " + checks.digsJudged());
    }

    /** A hand's miss of the way it came: 3 to 40 mouse steps either way. */
    private static float miss(Random r) {
        int n = 3 + r.nextInt(38);
        return (r.nextBoolean() ? n : -n) * 0.15F;
    }
}
