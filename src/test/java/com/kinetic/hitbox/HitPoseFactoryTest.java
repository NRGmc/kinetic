package com.kinetic.hitbox;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 真实内置几何与 TaCZ 动画的离线命中回归，不启动 Minecraft。 */
class HitPoseFactoryTest {
    private static final String STEVE = "misc/2_steve";

    @Test
    void commonGunPosesBuildForSteveAndAlex() {
        for (String model : new String[]{STEVE, "misc/1_alex"}) {
            for (String type : new String[]{"rifle", "pistol", "rpg"}) {
                for (String prefix : new String[]{"tac:hold:", "tac:aim:", "tac:run:",
                        "tac:climb:", "tac:climbing:"}) {
                    boolean prone = prefix.equals("tac:climb:") || prefix.equals("tac:climbing:");
                    HitRig rig = HitPoseFactory.build(sample(model, prone ? ProjectilePlayerHitQuery.SupportedPose.PRONE
                                    : ProjectilePlayerHitQuery.SupportedPose.STANDING,
                            prefix + type, 0.37, 25, -10, true));
                    assertNotNull(rig, model + " must evaluate " + prefix + type);
                    assertTrue(rig.isBuilt());
                    assertTrue(rig.boxCount() > 30, "per-cube body coverage must remain present");
                    assertTrue(Double.isFinite(rig.minY()) && Double.isFinite(rig.maxY()));
                }
            }
        }
    }

    @Test
    void standingHeadTurnMovesTheActualHeadHitRegion() {
        HitRig straight = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                "tac:hold:rifle", 0, 0, 0, false));
        HitRig turned = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                "tac:hold:rifle", 0, 70, -20, false));
        assertNotNull(straight);
        assertNotNull(turned);
        double[] a = headCentre(straight);
        double[] b = headCentre(turned);
        assertTrue(distance(a, b) > 0.10, "head turn must move the head hit region, not the neutral rig");
        Vec3 centre = new Vec3(b[0], b[1], b[2]);
        boolean hit = turned.raycastSegment(b[0], b[1], b[2] - 4.0, centre.x, centre.y, centre.z, 0.0);
        assertTrue(hit, "a ray reaching the turned head must register");
        assertEquals(HitPart.HEAD, turned.hitPart());
    }

    @Test
    void proneChestBendFollowsServerHeadYaw() {
        HitRig left = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                "tac:climbing:rifle", 0, -65, 0, false));
        HitRig right = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                "tac:climbing:rifle", 0, 65, 0, false));
        assertNotNull(left);
        assertNotNull(right);
        assertTrue(distance(headCentre(left), headCentre(right)) > 0.10,
                "prone chest/head bend must follow the server-known head yaw");
        double[] centre = headCentre(right);
        assertTrue(right.raycastSegment(centre[0], centre[1], centre[2] - 4.0,
                centre[0], centre[1], centre[2], 0.0), "the bent prone head must remain hittable");
        assertEquals(HitPart.HEAD, right.hitPart());
    }

    @Test
    void runPhaseMovesLegsAndAllFourBodyDirectionsRegister() {
        HitRig first = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                "tac:run:rifle", 0.0, 0, 0, true));
        HitRig second = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                "tac:run:rifle", 0.5, 0, 0, true));
        assertNotNull(first);
        assertNotNull(second);
        assertTrue(maxBoxDelta(first, second) > 0.05,
                "run phase must change the limb hit geometry");

        double[] centre = firstHeadCentre(first);
        for (float yaw : new float[]{0, 90, 180, 270}) {
            double angle = -Math.toRadians(180.0 - yaw);
            double cos = Math.cos(angle);
            double sin = Math.sin(angle);
            double wx = centre[0] * cos - centre[2] * sin;
            double wz = centre[0] * sin + centre[2] * cos;
            double startZ = centre[2] - 4.0;
            double startXWorld = centre[0] * cos - startZ * sin;
            double startZWorld = centre[0] * sin + startZ * cos;
            HitRig hit = ProjectilePlayerHitQuery.raycastWithRig(first,
                    ProjectilePlayerHitQuery.SupportedPose.STANDING, yaw, Vec3.ZERO,
                    new Vec3(startXWorld, centre[1], startZWorld), new Vec3(wx, centre[1], wz),
                    0.0, false, false);
            assertNotNull(hit, "body yaw " + yaw + " must not lose the running head");
        }
    }

    @Test
    void previousTopArmAndProneLegFixturesStillRegister() {
        HitRig standing = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                null, 0, 0, 0, false));
        assertNotNull(standing);
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(standing,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, 0, new Vec3(0.5, 100, 0.5),
                new Vec3(0.5, 101.9, -2), new Vec3(0.5, 101.9, 3), 0, false, false),
                "model top above the physical 1.8m AABB must remain hittable");
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(standing,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, 0, new Vec3(0.5, 100, 0.5),
                new Vec3(0.95, 101.3, -2), new Vec3(0.95, 101.3, 3), 0, false, false),
                "outer arm must remain hittable");

        HitRig prone = HitPoseFactory.build(sample(STEVE, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                null, 0, 0, 0, false));
        assertNotNull(prone);
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(prone,
                ProjectilePlayerHitQuery.SupportedPose.PRONE, 0, new Vec3(0.5, 100, 0.5),
                new Vec3(-1.5, 100.2, 1.25), new Vec3(2.5, 100.2, 1.25), 0, false, false),
                "the real prone Root transform must cover the outstretched leg");
    }

    @Test
    void unsupportedModelNeverFallsBackToNeutralSteve() {
        assertNull(HitPoseFactory.build(sample("custom/other_model",
                ProjectilePlayerHitQuery.SupportedPose.STANDING, "tac:hold:rifle", 0, 0, 0, false)));
    }

    private static HitPoseSample sample(String model, ProjectilePlayerHitQuery.SupportedPose pose,
                                        String gun, double phase, float headYaw, float pitch,
                                        boolean moving) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, headYaw, pitch, pose, model, gun,
                phase, moving, moving, false);
    }

    private static double[] firstHeadCentre(HitRig rig) {
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) == HitPart.HEAD) {
                return new double[]{rig.boxCenterX(i), rig.boxCenterY(i), rig.boxCenterZ(i)};
            }
        }
        fail("rig has no head boxes");
        return null;
    }

    private static double[] headCentre(HitRig rig) {
        return centre(rig, true);
    }

    private static double[] limbCentre(HitRig rig) {
        return centre(rig, false);
    }

    private static double[] centre(HitRig rig, boolean head) {
        double x = 0, y = 0, z = 0;
        int count = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            if ((rig.boxPart(i) == HitPart.HEAD) == head) {
                x += rig.boxCenterX(i);
                y += rig.boxCenterY(i);
                z += rig.boxCenterZ(i);
                count++;
            }
        }
        assertTrue(count > 0);
        return new double[]{x / count, y / count, z / count};
    }

    private static double maxBoxDelta(HitRig a, HitRig b) {
        double best = 0;
        for (int i = 0; i < Math.min(a.boxCount(), b.boxCount()); i++) {
            best = Math.max(best, Math.abs(a.boxCenterX(i) - b.boxCenterX(i)));
            best = Math.max(best, Math.abs(a.boxCenterY(i) - b.boxCenterY(i)));
            best = Math.max(best, Math.abs(a.boxCenterZ(i) - b.boxCenterZ(i)));
        }
        return best;
    }

    private static double distance(double[] a, double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1])
                + (a[2] - b[2]) * (a[2] - b[2]));
    }
}
