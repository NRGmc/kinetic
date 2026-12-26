package com.kinetic.playdead;

import com.kinetic.client.playerragdoll.PlayerRagdollRig;

/**
 * 装死起身的错峰插值：每段旋转向单位四元数 slerp，位置由错峰后的旋转沿物理关节链推出。
 *
 * <p>起身边不能用「各刚体位置各自线性插值」：各段 delay 不同，独立平移会在中途拉开关节，
 * 而且客户端只用旋转 + 骨盆锚点重建模型，造成模型与命中盒在起身阶段错位。这里保留原有的
 * 分肢 delay 和 smoothstep，但子刚体中心由父刚体位置/旋转与固定关节锚点求出，保证整条
 * 链始终连接，并在 t=1 回到静止站姿。
 */
public final class PlayDeadRecovery {
    private PlayDeadRecovery() {
    }

    /** 分肢延迟（占起身总 tick 的比例），与既有表现一致。 */
    private static float delay(int body) {
        return switch (body) {
            case 1 -> 0.08f;
            case 2 -> 0.22f;
            case 3, 6 -> 0.16f;
            case 4, 7 -> 0.25f;
            case 5, 8 -> 0.32f;
            default -> 0f;
        };
    }

    /**
     * 计算一步起身姿态。
     *
     * @param startPositions 起身开始时的刚体中心（格）
     * @param startRotations 起身开始时的刚体旋转（x,y,z,w）
     * @param restPositions  静止站姿的刚体中心（格）
     * @param outPositions   输出中心（格），不能与 startPositions 相同
     * @param outRotations   输出旋转（x,y,z,w），不能与 startRotations 相同
     * @param anchorsX/Y/Z   关节锚点（模型单位，命中空间）；根刚体不使用
     * @param progress       0..1 的起身进度
     */
    public static void step(float[] startPositions, float[] startRotations,
                            float[] restPositions, float[] outPositions, float[] outRotations,
                            float[] anchorsX, float[] anchorsY, float[] anchorsZ,
                            float progress) {
        int count = PlayerRagdollRig.BODY_COUNT;
        if (startPositions.length != count * 3 || restPositions.length != count * 3
                || outPositions.length != count * 3 || startRotations.length != count * 4
                || outRotations.length != count * 4 || anchorsX.length != count
                || anchorsY.length != count || anchorsZ.length != count) {
            throw new IllegalArgumentException("unexpected recovery pose length");
        }
        float t = Math.max(0f, Math.min(1f, progress));
        for (int i = 0; i < count; i++) {
            float local = delay(i);
            local = local >= 1f ? 1f : Math.max(0f, (t - local) / (1f - local));
            local = local * local * (3f - 2f * local);
            int q = i * 4;
            slerpIdentity(startRotations, q, local, outRotations, q);
            if (i == 0) {
                outPositions[0] = lerp(startPositions[0], restPositions[0], local);
                outPositions[1] = lerp(startPositions[1], restPositions[1], local);
                outPositions[2] = lerp(startPositions[2], restPositions[2], local);
            }
        }
        derivePositions(outPositions, outRotations, anchorsX, anchorsY, anchorsZ);
    }

    /** 从父到子沿物理关节链求各刚体中心（格）。 */
    private static void derivePositions(float[] positions, float[] rotations,
                                        float[] anchorsX, float[] anchorsY, float[] anchorsZ) {
        float[] parentPoint = new float[3];
        float[] childPoint = new float[3];
        for (int i = 1; i < PlayerRagdollRig.BODY_COUNT; i++) {
            int parent = PlayerRagdollRig.BODIES[i].parent();
            if (parent < 0) {
                continue;
            }
            float ax = anchorsX[i] * PlayerRagdollRig.MODEL_UNIT;
            float ay = anchorsY[i] * PlayerRagdollRig.MODEL_UNIT;
            float az = anchorsZ[i] * PlayerRagdollRig.MODEL_UNIT;
            rotate(rotations, parent, ax - PlayerRagdollRig.centerX(parent),
                    ay - PlayerRagdollRig.centerY(parent), az - PlayerRagdollRig.centerZ(parent),
                    parentPoint);
            rotate(rotations, i, ax - PlayerRagdollRig.centerX(i),
                    ay - PlayerRagdollRig.centerY(i), az - PlayerRagdollRig.centerZ(i),
                    childPoint);
            int o = i * 3;
            int po = parent * 3;
            positions[o] = positions[po] + parentPoint[0] - childPoint[0];
            positions[o + 1] = positions[po + 1] + parentPoint[1] - childPoint[1];
            positions[o + 2] = positions[po + 2] + parentPoint[2] - childPoint[2];
        }
    }

    private static void rotate(float[] rotations, int body, float x, float y, float z,
                               float[] out) {
        int o = body * 4;
        float qx = rotations[o];
        float qy = rotations[o + 1];
        float qz = rotations[o + 2];
        float qw = rotations[o + 3];
        float tx = 2f * (qy * z - qz * y);
        float ty = 2f * (qz * x - qx * z);
        float tz = 2f * (qx * y - qy * x);
        out[0] = x + qw * tx + (qy * tz - qz * ty);
        out[1] = y + qw * ty + (qz * tx - qx * tz);
        out[2] = z + qw * tz + (qx * ty - qy * tx);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** 与单位四元数 slerp；起始四元数按 q0 归一化。 */
    private static void slerpIdentity(float[] from, int offset, float t,
                                      float[] out, int outOffset) {
        float x = from[offset];
        float y = from[offset + 1];
        float z = from[offset + 2];
        float w = from[offset + 3];
        float norm = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (norm > 1.0e-9f) {
            x /= norm;
            y /= norm;
            z /= norm;
            w /= norm;
        } else {
            x = 0f;
            y = 0f;
            z = 0f;
            w = 1f;
        }
        if (w < 0.0f) {
            x = -x;
            y = -y;
            z = -z;
            w = -w;
        }
        if (w > 0.9995f) {
            x *= (1f - t);
            y *= (1f - t);
            z *= (1f - t);
            w = w * (1f - t) + t;
        } else {
            float angle = (float) Math.acos(Math.max(-1f, Math.min(1f, w)));
            float sin = (float) Math.sin(angle);
            float a = (float) Math.sin((1f - t) * angle) / sin;
            float b = (float) Math.sin(t * angle) / sin;
            x *= a;
            y *= a;
            z *= a;
            w = w * a + b;
        }
        norm = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (norm > 1.0e-9f) {
            x /= norm;
            y /= norm;
            z /= norm;
            w /= norm;
        } else {
            x = 0f;
            y = 0f;
            z = 0f;
            w = 1f;
        }
        out[outOffset] = x;
        out[outOffset + 1] = y;
        out[outOffset + 2] = z;
        out[outOffset + 3] = w;
    }
}
