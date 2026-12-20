package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaczBulletSpawnTest {
    @Test
    void movingShotUsesCurrentCentreAndEyeHeight() {
        var origin = TaczBulletSpawn.position(0.216, 64.0, -0.384, 1.62f);
        assertEquals(0.216, origin.x, 1.0e-9);
        assertEquals(65.62, origin.y, 1.0e-6);
        assertEquals(-0.384, origin.z, 1.0e-9);
    }

    @Test
    void leftAndRightStrafeAreNotMirroredByHalfTickLag() {
        double right = TaczBulletSpawn.position(0.216, 64.0, 0.0, 1.62f).x;
        double left = TaczBulletSpawn.position(-0.216, 64.0, 0.0, 1.62f).x;
        assertEquals(0.216, right, 1.0e-9);
        assertEquals(-0.216, left, 1.0e-9);
    }
}
