package com.kinetic.hitbox;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** GD656Peek 探头整体侧倾与命中窄相的离线回归，不启动 Minecraft。 */
class Gd656PeekCompatTest {
    private static final String STEVE = "misc/2_steve";

    @Test
    void absentModLeavesCandidateSearchUntouched() {
        AABB search = new AABB(-0.5, 0.0, -0.5, 0.5, 1.8, 0.5);
        if (!Gd656PeekCompat.isPresent()) {
            assertSame(search, Gd656PeekCompat.expandSearch(search),
                    "without GD656Peek the caller's search box must be passed through unchanged");
        }
    }

    @Test
    void forwardLeanMatchesGd656PoseStackOrder() {
        for (float yaw : new float[]{0, 37, 90, 180, 270}) {
            for (double angle : new double[]{-30, -15, 15, 30}) {
                float shift = (float) Gd656PeekCompat.shiftFor(angle);
                Matrix4f expected = new Matrix4f()
                        .rotateY((float) Math.toRadians(-yaw))
                        .rotateZ((float) Math.toRadians(angle))
                        .translate(shift, 0.0F, 0.0F)
                        .rotateY((float) Math.toRadians(yaw));
                for (double[] point : new double[][]{{0, 0, 0}, {0.25, 1.75, -0.1}, {-0.3, 1.2, 0.4}}) {
                    Vector3f want = expected.transformPosition(new Vector3f(
                            (float) point[0], (float) point[1], (float) point[2]));
                    double[] got = new double[3];
                    Gd656PeekCompat.forwardLean(point[0], point[1], point[2], yaw, angle, got);
                    assertEquals(want.x, got[0], 1e-5, "yaw=" + yaw + " angle=" + angle);
                    assertEquals(want.y, got[1], 1e-5, "yaw=" + yaw + " angle=" + angle);
                    assertEquals(want.z, got[2], 1e-5, "yaw=" + yaw + " angle=" + angle);
                }
            }
        }
    }

    @Test
    void forwardAndInverseRoundTripAtFeetAndHead() {
        double[] forward = new double[3];
        double[] inverse = new double[3];
        for (float yaw : new float[]{0, 90, 180, 270}) {
            for (double angle : new double[]{-30, -7.5, 12, 30}) {
                double x = 0.21;
                double y = 1.67;
                double z = -0.33;
                Gd656PeekCompat.forwardLean(x, y, z, yaw, angle, forward);
                Gd656PeekCompat.inverseLean(forward[0], forward[1], forward[2], yaw, angle, inverse);
                assertEquals(x, inverse[0], 1e-9);
                assertEquals(y, inverse[1], 1e-9);
                assertEquals(z, inverse[2], 1e-9);
            }
        }
    }

    @Test
    void leanedHeadHitboxesFollowBothDirectionsAndBodyYaw() {
        HitRig rig = HitPoseFactory.build(new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO,
                0, 0, 0, ProjectilePlayerHitQuery.SupportedPose.STANDING, STEVE,
                null, 0, false, false, false));
        assertNotNull(rig);
        double[] head = headCentre(rig);

        for (float yaw : new float[]{0, 90, 180, 270}) {
            for (double angle : new double[]{-30, 30}) {
                double[] centre = new double[3];
                double[] direction = new double[3];
                Gd656PeekCompat.forwardLean(head[0], head[1], head[2], yaw, angle, centre);
                Gd656PeekCompat.forwardLean(0, 0, 1, yaw, angle, direction);
                Vec3 hitCentre = new Vec3(centre[0], centre[1], centre[2]);
                Vec3 axis = new Vec3(direction[0], direction[1], direction[2]);
                Vec3 start = hitCentre.subtract(axis.scale(2.0));
                Vec3 end = hitCentre.add(axis.scale(2.0));

                HitRig withPeek = ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, yaw, Vec3.ZERO,
                        start, end, 0.0, false, false,
                        new Gd656PeekCompat.Lean((float) angle, 0.0f));
                assertNotNull(withPeek, "leaned head must remain hittable: yaw=" + yaw + " angle=" + angle);
                assertEquals(HitPart.HEAD, withPeek.hitPart());

                HitRig upright = ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, yaw, Vec3.ZERO,
                        start, end, 0.0, false, false);
                if (yaw == 0) {
                    assertNull(upright, "the same ray must miss the upright hitbox: angle=" + angle);
                }
            }
        }
    }

    @Test
    void feetShiftWithTheLegacyTranslate() {
        double[] out = new double[3];
        Gd656PeekCompat.forwardLean(0, 0, 0, 90, 30, out);
        float shift = (float) Gd656PeekCompat.shiftFor(30);
        Vector3f want = new Matrix4f()
                .rotateY((float) Math.toRadians(-90))
                .rotateZ((float) Math.toRadians(30))
                .translate(shift, 0.0F, 0.0F)
                .transformPosition(new Vector3f());
        assertEquals(want.x, out[0], 1e-5);
        assertEquals(want.y, out[1], 1e-5);
        assertEquals(want.z, out[2], 1e-5);
    }

    private static double[] headCentre(HitRig rig) {
        double x = 0;
        double y = 0;
        double z = 0;
        int count = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) != HitPart.HEAD) {
                continue;
            }
            x += rig.boxCenterX(i);
            y += rig.boxCenterY(i);
            z += rig.boxCenterZ(i);
            count++;
        }
        assertTrue(count > 0);
        return new double[]{x / count, y / count, z / count};
    }
}
