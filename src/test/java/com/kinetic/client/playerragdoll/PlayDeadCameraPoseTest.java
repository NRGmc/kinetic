package com.kinetic.client.playerragdoll;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 装死相机绑定必须和 Minecraft 的相机 yaw/pitch/roll 约定一致，并随头部姿态翻转。 */
class PlayDeadCameraPoseTest {
    @Test
    void uprightHeadLooksAlongModelForward() {
        var pose = PlayDeadCameraPose.compute(0, 1, 0, new Quaternionf(), 1f, 1f);
        // 模型面朝 -Z：Minecraft yaw ±180 朝 -Z，pitch 0 水平。
        assertEquals(180f, Math.abs(pose.yaw()), 1.0e-3f);
        assertEquals(0f, pose.pitch(), 1.0e-3f);
        assertEquals(0f, pose.roll(), 1.0e-3f);
        // 眼睛在头中心前上方：z 向 -Z 偏 0.25 格，y 低 1/16 格。
        assertEquals(-0.25, pose.position().z, 1.0e-4);
        assertEquals(1.0 - 1.0 / 16.0, pose.position().y, 1.0e-4);
    }

    @Test
    void headYawTurnsCameraAndRollFollowsSideTilt() {
        Quaternionf turned = new Quaternionf().rotationY((float) Math.toRadians(90));
        var pose = PlayDeadCameraPose.compute(0, 1, 0, turned, 1f, 1f);
        // 头部绕 Y 转 90° 后面朝 -X，Minecraft yaw 90 朝 -X。
        assertEquals(90f, pose.yaw(), 1.0e-3f);
        Quaternionf tilted = new Quaternionf().rotationZ((float) Math.toRadians(30));
        var rolled = PlayDeadCameraPose.compute(0, 1, 0, tilted, 1f, 1f);
        assertTrue(Math.abs(rolled.roll()) > 20f, "头部侧倾必须反映到画面 roll: " + rolled.roll());
    }

    @Test
    void combinedHeadRotationMapsForwardAndUpToTheViewAxes() {
        for (Quaternionf head : new Quaternionf[]{
                new Quaternionf().rotationYXZ(1.13f, -0.47f, 0.61f),
                new Quaternionf().rotationYXZ(-2.8f, 1.31f, -0.93f)}) {
            var pose = PlayDeadCameraPose.compute(0, 1, 0, head, 1f, 1f);
            var view = new Quaternionf().rotationZ((float) Math.toRadians(pose.roll()))
                    .rotateX((float) Math.toRadians(pose.pitch()))
                    .rotateY((float) Math.toRadians(pose.yaw() + 180f));
            var forward = new Vector3f(0, 0, -1).rotate(head).rotate(view);
            var up = new Vector3f(0, 1, 0).rotate(head).rotate(view);
            assertEquals(0f, forward.x, 1e-5f);
            assertEquals(0f, forward.y, 1e-5f);
            assertEquals(-1f, forward.z, 1e-5f);
            assertEquals(0f, up.x, 1e-5f);
            assertEquals(1f, up.y, 1e-5f);
            assertEquals(0f, up.z, 1e-5f);
        }
    }

    @Test
    void eyeOffsetFollowsHeadWorldOrientation() {
        // 面朝下躺倒：头部绕 X -90°，眼睛（模型 -Z 正面）应随头部转向世界 -Y 侧。
        Quaternionf lying = new Quaternionf().rotateX((float) -Math.PI / 2);
        var pose = PlayDeadCameraPose.compute(1, 0.2, 2, lying, 1f, 1f);
        assertTrue(pose.position().y < 0.2, "prone eye must be below head center");
        assertTrue(pose.position().z > 2.0, "eye offset must rotate with the head");
    }
}
