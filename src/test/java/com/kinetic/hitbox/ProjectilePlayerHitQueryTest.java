package com.kinetic.hitbox;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 守卫盒、可见模型原点和卧姿移动 base 的回归。 */
class ProjectilePlayerHitQueryTest {
    private static final String STEVE = "misc/2_steve";

    @Test
    void guardRejectsRayStartingInGapInsideEntityBox() {
        HitRig rig = HitPoseFactory.build(sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                null, 0.0, 0.0f, 0.0f, false));
        assertNotNull(rig);
        // z=0.2 在 0.6 宽实体 AABB 内，却在 0.25 厚的身体盒之外；向 -Z 穿过身体。
        Vec3 from = new Vec3(0.0, 1.0, 0.2);
        Vec3 to = new Vec3(0.0, 1.0, -2.0);
        AABB guard = new AABB(-0.3, 0.0, -0.3, 0.3, 1.8, 0.3);
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, Vec3.ZERO,
                        from, to, 0.0, false, false, null, null),
                "没有守卫时，AABB 缝隙内的起点仍会穿进模型盒");
        assertNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, Vec3.ZERO,
                        from, to, 0.0, false, false, null, guard),
                "原版 AABB.clip 对盒内起点判空，形状路径必须同样判空");
    }

    @Test
    void standingShapeOriginIncludesModelRenderLift() {
        HitRig rig = HitPoseFactory.build(sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                null, 0.0, 0.0f, 0.0f, false));
        assertNotNull(rig);
        double[] top = topBox(rig);
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, Vec3.ZERO,
                        new Vec3(top[0], top[1] + 0.005, top[2] - 4.0),
                        new Vec3(top[0], top[1] + 0.005, top[2] + 4.0), 0.0, false, false),
                "渲染端上移 0.01 后，旧 maxY+0.005 应落在可见模型内");
        assertNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, Vec3.ZERO,
                        new Vec3(top[0], top[1] + 0.03, top[2] - 4.0),
                        new Vec3(top[0], top[1] + 0.03, top[2] + 4.0), 0.0, false, false),
                "超过可见模型顶部后仍须落空");
    }

    @Test
    void crouchShapeOriginIncludesVanillaCrouchRenderOffset() {
        double[] scratch = new double[3];
        Vec3 origin = ProjectilePlayerHitQuery.shapeOrigin(Vec3.ZERO,
                ProjectilePlayerHitQuery.SupportedPose.CROUCHING, 0.0f, null, scratch);
        assertEquals(-0.125 + 0.01, origin.y, 1e-12,
                "蹲姿渲染前下移 0.125，模型步态后再上移 0.01");
    }

    @Test
    void leanRotatesVerticalModelOffsetInsteadOfAddingWorldY() {
        double[] scratch = new double[3];
        Gd656PeekCompat.Lean lean = new Gd656PeekCompat.Lean(30.0f, 0.0f);
        Vec3 standing = ProjectilePlayerHitQuery.shapeOrigin(Vec3.ZERO,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, lean, scratch);
        // 渲染端 translate(0, 0.01, 0) 在 GD 侧倾矩阵之后，必须先旋转再进入命中局部空间。
        double[] expected = new double[3];
        Gd656PeekCompat.forwardLeanVector(0.0, 0.01, 0.0, 0.0f, 30.0, expected);
        assertEquals(expected[0], standing.x, 1e-12);
        assertEquals(expected[1], standing.y, 1e-12);
        assertEquals(expected[2], standing.z, 1e-12);
        assertTrue(Math.abs(standing.x) > 1e-4,
                "30° 侧倾下竖直偏移应产生世界 X 分量；直接加世界 Y 会漏掉它");

        // 蹲伏的 -0.125 在侧倾之前、直接作用于世界 Y；只有模型 +0.01 被侧倾旋转。
        Vec3 crouching = ProjectilePlayerHitQuery.shapeOrigin(Vec3.ZERO,
                ProjectilePlayerHitQuery.SupportedPose.CROUCHING, 0.0f, lean, scratch);
        assertEquals(expected[0], crouching.x, 1e-12);
        assertEquals(-0.125 + expected[1], crouching.y, 1e-12);
        assertEquals(expected[2], crouching.z, 1e-12);
    }

    @Test
    void renderYawRotatesShapeWithoutChangingBodyYawLeanReference() {
        HitRig rig = HitPoseFactory.build(sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                null, 0.0, 0.0f, 0.0f, false));
        assertNotNull(rig);
        // 沿世界 X 穿过距身体中心 0.2 的厚度缝隙：renderYaw=0 时落在模型厚度外。
        Vec3 from = new Vec3(-2.0, 1.0, 0.2);
        Vec3 to = new Vec3(2.0, 1.0, 0.2);
        assertNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, 0.0f, Vec3.ZERO,
                        from, to, 0.0, false, false, null, null),
                "身体与渲染朝向都为 0 时，这条射线应落在模型厚度外");
        assertNotNull(ProjectilePlayerHitQuery.raycastWithRig(rig,
                        ProjectilePlayerHitQuery.SupportedPose.STANDING, 0.0f, 90.0f, Vec3.ZERO,
                        from, to, 0.0, false, false, null, null),
                "爬梯朝向覆盖只改模型朝向；同一射线转到模型厚度方向后应命中");
    }

    private static HitPoseSample sample(ProjectilePlayerHitQuery.SupportedPose pose, String gun,
                                        double phase, float headYaw, float pitch, boolean moving) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0.0f, headYaw, pitch, pose,
                STEVE, gun, phase, moving, moving, false);
    }

    private static double[] topBox(HitRig rig) {
        int top = -1;
        double topY = -Double.MAX_VALUE;
        for (int i = 0; i < rig.boxCount(); i++) {
            double y = rig.boxCenterY(i) + rig.boxHalfY(i);
            if (y > topY) {
                topY = y;
                top = i;
            }
        }
        if (top < 0) {
            throw new AssertionError("rig has no boxes");
        }
        return new double[]{rig.boxCenterX(top), topY, rig.boxCenterZ(top)};
    }
}
