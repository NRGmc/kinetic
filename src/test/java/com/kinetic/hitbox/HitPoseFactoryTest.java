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
    void everyBundledTaczGunTypeBuildsForBothSkinLayers() {
        // 1.2.0-hotfix 自带枪包实际使用这些 type；未知 type 曾让 rigFor 返回 null，
        // TaCZ 因而不是“模型未命中”，而是整组形状不可用并保留原版 AABB。
        assertEquals("pistol", TaczGunPoseProvider.animationType("PISTOL"));
        assertEquals("rpg", TaczGunPoseProvider.animationType("RPG"));
        assertEquals("rifle", TaczGunPoseProvider.animationType("unknown"));
        assertEquals("rifle", TaczGunPoseProvider.animationType(null));
        for (String type : new String[]{"rifle", "pistol", "rpg", "smg", "shotgun",
                "sniper", "dmr", "mg"}) {
            String expected = switch (type) {
                case "pistol" -> "pistol";
                case "rpg" -> "rpg";
                default -> "rifle";
            };
            assertEquals(expected, TaczGunPoseProvider.animationType(type),
                    "server animation class must match the client for " + type);
            for (String model : new String[]{STEVE, "misc/1_alex"}) {
                for (boolean outer : new boolean[]{false, true}) {
                    for (String prefix : new String[]{"tac:hold:", "tac:aim:", "tac:run:",
                            "tac:climb:", "tac:climbing:"}) {
                        boolean prone = prefix.startsWith("tac:climb");
                        HitRig rig = HitPoseFactory.build(sample(model,
                                prone ? ProjectilePlayerHitQuery.SupportedPose.PRONE
                                        : ProjectilePlayerHitQuery.SupportedPose.STANDING,
                                prefix + TaczGunPoseProvider.animationType(type),
                                0.37, 25, -10, true), outer);
                        assertNotNull(rig, model + " type=" + type + " outer=" + outer
                                + " animation=" + prefix + type);
                    }
                }
            }
        }
    }

    @Test
    void perGunCustomAnimationsBuildForBothSkinLayers() {
        // 客户端 ConditionTAC 可对具体 gun id 选中 tac:*$gunId（如内置 minigun），
        // 服务端命中姿态必须能用同一份内置动画求值，不能因为名字含 $ 就回退 AABB。
        for (String model : new String[]{STEVE, "misc/1_alex"}) {
            for (boolean outer : new boolean[]{false, true}) {
                for (String id : new String[]{"tacz:minigun", "superbwarfare:minigun",
                        "superbwarfare:m_2_hb"}) {
                    for (String prefix : new String[]{"tac:hold", "tac:aim", "tac:run",
                            "tac:climb", "tac:climbing"}) {
                        String animation = prefix + "$" + id;
                        boolean prone = prefix.equals("tac:climb")
                                || prefix.equals("tac:climbing");
                        HitRig rig = HitPoseFactory.build(sample(model,
                                prone ? ProjectilePlayerHitQuery.SupportedPose.PRONE
                                        : ProjectilePlayerHitQuery.SupportedPose.STANDING,
                                animation, 0.37, 25, -10, true), outer);
                        assertNotNull(rig, model + " outer=" + outer + " animation=" + animation);
                    }
                }
            }
        }
    }

    @Test
    void headPostRotationAppliesWithoutGunChannels() {
        HitRig straight = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, null, 0, 0, 0, false));
        HitRig turned = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, null, 0, 70, -35, false));
        assertNotNull(straight);
        assertNotNull(turned);
        assertTrue(distance(headCentre(straight), headCentre(turned)) > 0.10,
                "无枪械动画时，idle 的头部通道全为 0，只有客户端最终 headPitch/netHeadYaw "
                        + "后处理能让头转向；服务端必须复刻这一步");
    }

    @Test
    void taczGunChannelSelectionMirrorsClientPriorities() {
        var standing = ProjectilePlayerHitQuery.SupportedPose.STANDING;
        var prone = ProjectilePlayerHitQuery.SupportedPose.PRONE;
        assertEquals("tac:climb:", TaczGunPoseProvider.primaryPrefix(prone, true, false, true, 0));
        assertEquals("tac:climbing:", TaczGunPoseProvider.primaryPrefix(prone, false, false, true, 0));
        assertEquals("tac:aim:", TaczGunPoseProvider.primaryPrefix(standing, true, true, true, 0.5f));
        assertEquals("tac:run:", TaczGunPoseProvider.primaryPrefix(standing, true, true, true, 0));
        assertEquals("tac:hold:", TaczGunPoseProvider.primaryPrefix(standing, false, false, false, 0));

        // 客户端一次性频道优先级：换弹 > 近战 > 开火；开火按爬行/瞄准/静止分类。
        assertEquals("tac:reload:", TaczGunPoseProvider.overlayPrefix(standing, 0, true, true, true));
        assertEquals("tac:melee:", TaczGunPoseProvider.overlayPrefix(standing, 0, false, true, true));
        assertEquals("tac:climbing:fire:", TaczGunPoseProvider.overlayPrefix(prone, 0.5f, false, false, true));
        assertEquals("tac:aim:fire:", TaczGunPoseProvider.overlayPrefix(standing, 0.5f, false, false, true));
        assertEquals("tac:hold:fire:", TaczGunPoseProvider.overlayPrefix(standing, 0, false, false, true));
        assertNull(TaczGunPoseProvider.overlayPrefix(standing, 0, false, false, false));
    }

    @Test
    void missingOptionalGunLayerStillBuildsTheBaseBodyShape() {
        // 枪械主/覆盖动画是叠加层；资源里没有该动画时，基础姿态仍然必须提供真实受击箱，
        // 不能因为一个可选的枪械动画缺失就把整组 OBB 判成不可用并退回原版 AABB。
        HitRig primaryMissing = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.PRONE,
                "tac:hold:no_such_animation", 0.37, 0, 0, true), true);
        assertNotNull(primaryMissing);
        assertTrue(primaryMissing.isBuilt());

        HitPoseSample overlayMissing = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO,
                0.0f, 0.0f, 0.0f, 0.0f,
                ProjectilePlayerHitQuery.SupportedPose.PRONE, STEVE,
                "tac:climbing:rifle", 0.37, true, false, false,
                "tac:reload:no_such_animation", 0.1, null, null);
        HitRig overlayFallback = HitPoseFactory.build(overlayMissing, true);
        assertNotNull(overlayFallback);
        assertTrue(overlayFallback.isBuilt());
    }

    @Test
    void taczShootTimestampIsRelativeToBaseTimestamp() {
        assertEquals(0.02, TaczGunPoseProvider.elapsedShotSeconds(1000L, 900L, 80L), 1e-12);
        assertEquals(0.0, TaczGunPoseProvider.elapsedShotSeconds(1000L, 900L, -1L), 1e-12);
        assertEquals(0.0, TaczGunPoseProvider.elapsedShotSeconds(500L, 900L, 80L), 1e-12);
    }

    @Test
    void oneShotGunAnimationClampsInsteadOfWrapping() {
        HitRig early = HitPoseFactory.build(oneShotSample("tac:hold:fire:rifle", 0.0));
        HitRig mid = HitPoseFactory.build(oneShotSample("tac:hold:fire:rifle", 0.04));
        HitRig atEnd = HitPoseFactory.build(oneShotSample("tac:hold:fire:rifle", 1.0));
        HitRig late = HitPoseFactory.build(oneShotSample("tac:hold:fire:rifle", 2.0));
        assertNotNull(early);
        assertNotNull(mid);
        assertNotNull(atEnd);
        assertNotNull(late);
        assertTrue(maxBoxDelta(early, mid) > 0.01,
                "PLAY_ONCE 的枪械动画在时间推进后必须离开首帧姿态");
        assertTrue(maxBoxDelta(atEnd, late) < 1e-9,
                "PLAY_ONCE 超过动画长度后应停在末帧，不能像循环动画那样回绕");
    }

    @Test
    void crouchingUsesSneakBaseAndStaysBelowStanding() {
        HitRig standing = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, null, 0, 0, 0, false));
        HitRig crouching = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.CROUCHING, null, 0, 0, 0, false));
        assertNotNull(standing);
        assertNotNull(crouching);
        assertTrue(crouching.maxY() < standing.maxY() - 0.05,
                "蹲姿必须从 sneaking 动画求值，不能沿用站立形状");
    }

    @Test
    void movingProneUsesClimbBaseAndAdvancesWithPhase() {
        HitRig first = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.PRONE, null, 0.0, 0, 0, true));
        HitRig second = HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.PRONE, null, 0.25, 0, 0, true));
        assertNotNull(first);
        assertNotNull(second);
        assertTrue(maxBoxDelta(first, second) > 0.05,
                "移动卧姿客户端播 climb 而不是静态 climbing；旧实现固定 climbing 且时间归零，相位不会改变任何盒");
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
                new Vec3(-1.5, 100.2, 1.20), new Vec3(2.5, 100.2, 1.20), 0, false, false),
                "the real prone Root transform must cover the outstretched leg");
    }

    @Test
    void innerSkinIsDefaultBoundaryAndOuterLayerIsOptIn() {
        for (String model : new String[]{STEVE, "misc/1_alex"}) {
            HitPoseSample base = sample(model, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    null, 0, 0, 0, false);
            HitRig inner = HitPoseFactory.build(base, false);
            HitRig outer = HitPoseFactory.build(base, true);
            assertNotNull(inner, model + " inner layer");
            assertNotNull(outer, model + " outer layer");
            assertTrue(outer.boxCount() > inner.boxCount(),
                    model + " outer layer must add overlay boxes: " + inner.boxCount() + " -> " + outer.boxCount());

            java.util.Set<String> innerNames = boxNames(inner);
            java.util.Set<String> outerNames = boxNames(outer);
            assertFalse(innerNames.contains("Hat"), model + " default inner must exclude Hat");
            assertFalse(innerNames.contains("Jacket"), model + " default inner must exclude Jacket");
            assertTrue(innerNames.contains("RightHand"), model + " base hands remain in inner layer");
            assertTrue(outerNames.contains("Hat"), model + " outer must include Hat");
            assertTrue(outerNames.contains("Jacket"), model + " outer must include Jacket");
            assertTrue(outerNames.contains("RightSleeve"), model + " outer must include sleeves");
            assertTrue(outerNames.containsAll(innerNames),
                    model + " outer must be an additive extension containing every inner box");

            double innerTop = maxTop(inner, true);
            double outerTop = maxTop(outer, true);
            assertTrue(outerTop > innerTop + 0.02,
                    model + " hat must raise the HEAD top: " + innerTop + " -> " + outerTop);
            double[] centre = headCentre(inner);
            double probeY = (innerTop + outerTop) * 0.5;
            assertFalse(inner.raycastSegment(centre[0], probeY, centre[2] - 4.0,
                    centre[0], probeY, centre[2], 0.0),
                    model + " inner boundary must miss the hat-only band");
            assertTrue(outer.raycastSegment(centre[0], probeY, centre[2] - 4.0,
                    centre[0], probeY, centre[2], 0.0),
                    model + " outer boundary must hit the hat-only band");
            // 外层模式是“内层 + 外层”的并集扩展，只增大可命中体积，不把命中限制到外层。
            assertTrue(inner.raycastSegment(centre[0], centre[1], centre[2] - 4.0,
                    centre[0], centre[1], centre[2], 0.0),
                    model + " inner center must remain hittable");
            assertTrue(outer.raycastSegment(centre[0], centre[1], centre[2] - 4.0,
                    centre[0], centre[1], centre[2], 0.0),
                    model + " inner center must also remain hittable when outer is enabled");
        }
    }

    @Test
    void unsupportedModelNeverFallsBackToNeutralSteve() {
        assertNull(HitPoseFactory.build(sample("custom/other_model",
                ProjectilePlayerHitQuery.SupportedPose.STANDING, "tac:hold:rifle", 0, 0, 0, false)));
    }

    @Test
    void elytraBuildsBothLayersAndTracksWingSpringAndHeadState() {
        for (String model : new String[]{STEVE, "misc/1_alex"}) {
            for (boolean outer : new boolean[]{false, true}) {
                HitPoseSample base = elytraSample(model, 0.0, 0, -45.0f,
                        -90.0, 0.0, 45.0);
                HitRig neutral = HitPoseFactory.build(base, outer);
                HitRig wing = HitPoseFactory.build(elytraSample(model, 0.0, 0, -45.0f,
                        -15.0, 0.0, 45.0), outer);
                HitRig yawed = HitPoseFactory.build(elytraSample(model, 0.0, 70, -45.0f,
                        -90.0, 60.0, 45.0), outer);
                HitRig pitched = HitPoseFactory.build(elytraSample(model, 0.0, 0, 45.0f,
                        -90.0, 0.0, -45.0), outer);
                HitRig later = HitPoseFactory.build(elytraSample(model, 0.1667, 0, -45.0f,
                        -90.0, 0.0, 45.0), outer);
                assertNotNull(neutral, model + " outer=" + outer + " elytra_fly must be evaluable");
                assertNotNull(wing);
                assertNotNull(yawed);
                assertNotNull(pitched);
                assertNotNull(later);
                assertTrue(neutral.boxCount() > 30, "per-cube elytra coverage must remain");
                assertTrue(maxBoxDelta(neutral, wing) > 0.05,
                        "elytra_rot_z must drive both arm orientations");
                assertTrue(maxBoxDelta(neutral, yawed) > 0.5,
                        "second_order('鞘翅yaw') must move AllBody, not fall through to zero");
                assertTrue(maxBoxDelta(neutral, pitched) > 0.05,
                        "second_order('鞘翅pitch') must drive MAllBody");
                double loopDelta = maxBoxDelta(neutral, later);
                assertTrue(loopDelta > 0.001,
                        "elytra_fly is a looping animation and must advance without walk speed: " + loopDelta);
            }
        }
    }

    @Test
    void ladderBuildsAllThreeDirectionsForBothSkinsAndLayers() {
        for (String model : new String[]{STEVE, "misc/1_alex"}) {
            for (boolean outer : new boolean[]{false, true}) {
                HitRig up = HitPoseFactory.build(ladderSample(model, 0.10, 0.25), outer);
                HitRig still = HitPoseFactory.build(ladderSample(model, 0.0, 0.25), outer);
                HitRig down = HitPoseFactory.build(ladderSample(model, -0.10, 0.25), outer);
                HitRig upLater = HitPoseFactory.build(ladderSample(model, 0.10, 0.75), outer);
                assertNotNull(up, model + " ladder_up outer=" + outer);
                assertNotNull(still, model + " ladder_stillness outer=" + outer);
                assertNotNull(down, model + " ladder_down outer=" + outer);
                assertNotNull(upLater);
                assertTrue(up.boxCount() > 30, "ladder must retain per-cube coverage");
                assertTrue(maxBoxDelta(up, still) > 0.1,
                        "vertical speed sign must select ladder_up/stillness/down");
                assertTrue(maxBoxDelta(up, down) > 0.1);
                assertTrue(maxBoxDelta(up, upLater) > 0.05,
                        "ladder loop must advance without walk speed; old moving gate froze it at 0");
            }
        }
    }

    @Test
    void elytraWithoutServerStateFailsClosed() {
        assertNull(HitPoseFactory.build(sample(STEVE,
                ProjectilePlayerHitQuery.SupportedPose.ELYTRA, null, 0.25, 0, 0, true)));
    }

    private static HitPoseSample sample(String model, ProjectilePlayerHitQuery.SupportedPose pose,
                                        String gun, double phase, float headYaw, float pitch,
                                        boolean moving) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, headYaw, pitch, pose, model, gun,
                phase, moving, moving, false);
    }

    private static HitPoseSample oneShotSample(String animation, double time) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, 0, 0,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, STEVE, null,
                0.0, false, false, false, animation, time, null, null);
    }

    private static HitPoseSample elytraSample(String model, double phase, float headYaw,
                                              float pitch, double rotZ, double yawSpring,
                                              double pitchSpring) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, headYaw, pitch,
                ProjectilePlayerHitQuery.SupportedPose.ELYTRA, model, null, phase,
                true, false, false, null, 0.0, null,
                new HitPoseSample.ElytraPose(rotZ, yawSpring, pitchSpring));
    }

    private static HitPoseSample ladderSample(String model, double verticalVelocity, double phase) {
        return new HitPoseSample(20, Vec3.ZERO, new Vec3(0.0, verticalVelocity, 0.0),
                0, 0, 0, 0, ProjectilePlayerHitQuery.SupportedPose.LADDER, model, null,
                phase, false, false, false, null, 0.0, null, null);
    }

    private static java.util.Set<String> boxNames(HitRig rig) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (int i = 0; i < rig.boxCount(); i++) {
            names.add(rig.boxBoneName(i));
        }
        return names;
    }

    private static double maxTop(HitRig rig, boolean headOnly) {
        double top = -Double.MAX_VALUE;
        for (int i = 0; i < rig.boxCount(); i++) {
            if (headOnly && rig.boxPart(i) != HitPart.HEAD) {
                continue;
            }
            top = Math.max(top, rig.boxCenterY(i) + rig.boxHalfY(i));
        }
        return top;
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
