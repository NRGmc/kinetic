package com.kinetic.client.playerragdoll;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 装死相机绑定到头部刚体时的纯数学：头部中心 + 模型空间眼睛偏移 → 相机位置与 Minecraft 的
 * yaw/pitch/roll。抽出来是为了能在没有 Minecraft 客户端的单元测试里和相机公式逐项核对。
 */
final class PlayDeadCameraPose {
    /** 头部立方体中心 (0,28,0)；眼睛相对刚体中心 (0,-1,-4) 模型单位（面朝 -Z 的正面）。 */
    private static final float EYE_X = 0f;
    private static final float EYE_Y = -1.0f;
    private static final float EYE_Z = -4.0f;

    private PlayDeadCameraPose() {
    }

    record Pose(Vec3 position, float yaw, float pitch, float roll, Quaternionf rotation) {
    }

    static Pose compute(double headX, double headY, double headZ, Quaternionf headRotation,
                        float widthScale, float heightScale) {
        Quaternionf rotation = new Quaternionf(headRotation).normalize();
        Vector3f eye = new Vector3f(
                EYE_X * PlayerRagdollRig.MODEL_UNIT * widthScale,
                EYE_Y * PlayerRagdollRig.MODEL_UNIT * heightScale,
                EYE_Z * PlayerRagdollRig.MODEL_UNIT * widthScale).rotate(rotation);
        Vec3 position = new Vec3(headX + eye.x, headY + eye.y, headZ + eye.z);
        // 模型面朝 -Z：forward = rotation * (0,0,-1)。Minecraft 相机正向：
        // forward = (-sin(yaw)·cos(pitch), -sin(pitch), cos(yaw)·cos(pitch))。
        Vector3f forward = new Vector3f(0f, 0f, -1f).rotate(rotation);
        float yaw = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
        float pitch = (float) -Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, forward.y))));
        // 画面 roll：视图旋转 V = Rz(roll)·Rx(pitch)·Ry(yaw+180)；把头部 up 投到 V0=Rx·Ry 下。
        Vector3f up = new Vector3f(0f, 1f, 0f).rotate(rotation);
        Quaternionf view0 = new Quaternionf().rotationY((yaw + 180f) * ((float) Math.PI / 180f));
        view0.premul(new Quaternionf().rotationX(pitch * ((float) Math.PI / 180f)));
        up.rotate(view0.conjugate());
        float roll = (float) Math.toDegrees(Math.atan2(up.x, up.y));
        return new Pose(position, yaw, pitch, roll, rotation);
    }
}
