package com.kinetic.playdead;

import com.kinetic.client.playerragdoll.PlayerRagdollRig;
import com.kinetic.hitbox.HitBonePose;
import com.kinetic.hitbox.RigBone;

/**
 * 从服务端可信的命中骨架姿态求 15 个布娃娃刚体的初始位姿。
 *
 * <p>坐标与命中盒一致：取模型渲染空间（X 已镜像），刚体位置按模板的宽/高缩放换到格。
 * 初始刚体朝向用「当前骨骼世界旋转 × 静止骨骼世界旋转⁻¹」；局部朝向直接取骨骼相对父级的
 * 旋转，客户端渲染时据此反解回 KINETIC 骨骼属性。
 */
public final class PlayDeadBodyPose {
    public final float[] positions = new float[PlayerRagdollRig.BODY_COUNT * 3];
    public final float[] rotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
    public final float[] localRotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
    public final float[] restPositions = new float[PlayerRagdollRig.BODY_COUNT * 3];
    public final float[] anchorsX = new float[PlayerRagdollRig.BODY_COUNT];
    public final float[] anchorsY = new float[PlayerRagdollRig.BODY_COUNT];
    public final float[] anchorsZ = new float[PlayerRagdollRig.BODY_COUNT];
    /** 模型层级里最近的被驱动刚体祖先；没有则 -1（腿在 DownBody 下，无被驱动祖先）。 */
    public final int[] parentBodies = new int[PlayerRagdollRig.BODY_COUNT];

    private PlayDeadBodyPose() {
    }

    public static PlayDeadBodyPose capture(HitBonePose pose) {
        if (pose == null) {
            return null;
        }
        var result = new PlayDeadBodyPose();
        var template = pose.template();
        double[] cur = pose.currentWorld();
        double[] rest = pose.restWorld();
        java.util.Arrays.fill(result.parentBodies, -1);
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            var body = PlayerRagdollRig.BODIES[i];
            int bone = template.indexOf(body.boneName());
            if (bone < 0) {
                return null;
            }
            // 按命中骨架（=模型骨骼层级）找最近的本表刚体祖先，不能直接用物理关节父级。
            for (int p = template.bones()[bone].parent(); p >= 0; p = template.bones()[p].parent()) {
                String parentName = template.bones()[p].name();
                int parentBody = -1;
                for (int j = 0; j < PlayerRagdollRig.BODY_COUNT; j++) {
                    if (PlayerRagdollRig.BODIES[j].boneName().equals(parentName)) {
                        parentBody = j;
                        break;
                    }
                }
                if (parentBody >= 0) {
                    result.parentBodies[i] = parentBody;
                    break;
                }
            }
            // 命中骨架已镜像 X；布娃娃的解剖中心仍按模型 JSON 原始符号书写。
            double cx = -body.cx();
            double cy = body.cy();
            double cz = body.cz();
            double[] p = transformPoint(cur, bone, cx, cy, cz);
            result.positions[i * 3] = (float) (p[0] * template.scaleX());
            result.positions[i * 3 + 1] = (float) (p[1] * template.scaleY());
            result.positions[i * 3 + 2] = (float) (p[2] * template.scaleZ());
            double[] rp = transformPoint(rest, bone, cx, cy, cz);
            result.restPositions[i * 3] = (float) (rp[0] * template.scaleX());
            result.restPositions[i * 3 + 1] = (float) (rp[1] * template.scaleY());
            result.restPositions[i * 3 + 2] = (float) (rp[2] * template.scaleZ());

            double[] currentRotation = matrix(cur, bone);
            double[] restRotation = matrix(rest, bone);
            double[] global = multiply(currentRotation, transpose(restRotation));
            writeQuaternion(global, result.rotations, i * 4);

            RigBone rigBone = template.bones()[bone];
            int parent = rigBone.parent();
            if (parent < 0) {
                writeQuaternion(currentRotation, result.localRotations, i * 4);
            } else {
                double[] local = multiply(transpose(matrix(cur, parent)), currentRotation);
                writeQuaternion(local, result.localRotations, i * 4);
            }
            RigBone anchorBone = rigBone;
            result.anchorsX[i] = Float.NaN;
            result.anchorsY[i] = Float.NaN;
            result.anchorsZ[i] = Float.NaN;
            if (i > 0) {
                result.anchorsX[i] = (float) anchorBone.pivotX();
                result.anchorsY[i] = (float) anchorBone.pivotY();
                result.anchorsZ[i] = (float) anchorBone.pivotZ();
            }
        }
        return result;
    }

    private static double[] transformPoint(double[] world, int bone, double x, double y, double z) {
        int b = bone * 12;
        return new double[]{
                world[b] * x + world[b + 1] * y + world[b + 2] * z + world[b + 9],
                world[b + 3] * x + world[b + 4] * y + world[b + 5] * z + world[b + 10],
                world[b + 6] * x + world[b + 7] * y + world[b + 8] * z + world[b + 11]};
    }

    private static double[] matrix(double[] world, int bone) {
        int b = bone * 12;
        return new double[]{world[b], world[b + 1], world[b + 2],
                world[b + 3], world[b + 4], world[b + 5],
                world[b + 6], world[b + 7], world[b + 8]};
    }

    private static double[] transpose(double[] m) {
        return new double[]{m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]};
    }

    private static double[] multiply(double[] a, double[] b) {
        return new double[]{
                a[0] * b[0] + a[1] * b[3] + a[2] * b[6],
                a[0] * b[1] + a[1] * b[4] + a[2] * b[7],
                a[0] * b[2] + a[1] * b[5] + a[2] * b[8],
                a[3] * b[0] + a[4] * b[3] + a[5] * b[6],
                a[3] * b[1] + a[4] * b[4] + a[5] * b[7],
                a[3] * b[2] + a[4] * b[5] + a[5] * b[8],
                a[6] * b[0] + a[7] * b[3] + a[8] * b[6],
                a[6] * b[1] + a[7] * b[4] + a[8] * b[7],
                a[6] * b[2] + a[7] * b[5] + a[8] * b[8]};
    }

    /** 从行主序旋转矩阵写入四元数（x,y,z,w）。 */
    private static void writeQuaternion(double[] m, float[] out, int offset) {
        double trace = m[0] + m[4] + m[8];
        double x;
        double y;
        double z;
        double w;
        if (trace > 0.0) {
            double s = Math.sqrt(trace + 1.0) * 2.0;
            w = 0.25 * s;
            x = (m[7] - m[5]) / s;
            y = (m[2] - m[6]) / s;
            z = (m[3] - m[1]) / s;
        } else if (m[0] > m[4] && m[0] > m[8]) {
            double s = Math.sqrt(1.0 + m[0] - m[4] - m[8]) * 2.0;
            w = (m[7] - m[5]) / s;
            x = 0.25 * s;
            y = (m[1] + m[3]) / s;
            z = (m[2] + m[6]) / s;
        } else if (m[4] > m[8]) {
            double s = Math.sqrt(1.0 + m[4] - m[0] - m[8]) * 2.0;
            w = (m[2] - m[6]) / s;
            x = (m[1] + m[3]) / s;
            y = 0.25 * s;
            z = (m[5] + m[7]) / s;
        } else {
            double s = Math.sqrt(1.0 + m[8] - m[0] - m[4]) * 2.0;
            w = (m[3] - m[1]) / s;
            x = (m[2] + m[6]) / s;
            y = (m[5] + m[7]) / s;
            z = 0.25 * s;
        }
        double n = Math.sqrt(x * x + y * y + z * z + w * w);
        out[offset] = (float) (x / n);
        out[offset + 1] = (float) (y / n);
        out[offset + 2] = (float) (z / n);
        out[offset + 3] = (float) (w / n);
    }
}
