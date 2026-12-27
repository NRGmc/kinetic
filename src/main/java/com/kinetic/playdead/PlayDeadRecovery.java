package com.kinetic.playdead;

import com.kinetic.client.playerragdoll.PlayerRagdollRig;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 装死起身动画：躺姿 → 坐起 → 蹲起 → 站起的分段姿态路径。
 *
 * <p>起身不能用「所有刚体各自线性插值到站姿」：不同肢体同时回正既不像人起身，又会让关节
 * 在中途脱节。这里为每一段设计目标姿态（世界朝向，模型空间）：先让躯干转正坐起、腿向前
 * 伸出；再收腿前倾成蹲姿；最后回到静止站姿。各刚体沿分段 waypoint 做 slerp，骨盆位置按
 * 各段高度（坐地、蹲起、站姿）插值，其余刚体中心始终由父刚体的位置/旋转与固定关节锚点
 * 沿物理关节链 FK 推出，保证整条链在每一帧都连接，且 t=1 精确回到静止站姿。
 *
 * <p>躺倒方向不固定：躯干先按「当前躯干朝上方向 → 世界 +Y」的最短旋转整体转正，所以仰躺、
 * 俯卧、侧躺都会以各自自然的方向坐起来（仰躺向后坐起、俯卧撑起、侧躺侧撑起），而不是统一
 * 套一个旋转。已经基本直立（例如刚跌倒时靠在墙上）的起点跳过坐起段。
 */
public final class PlayDeadRecovery {
    /** 起身总时长（tick）：30 tick = 1.5 s；服务端、客户端交接与离线夹具共用。 */
    public static final int TICKS = 30;
    /** 分段进度：躺→坐、坐→蹲、蹲→站。 */
    private static final float SIT_END = 14f / 30f;
    private static final float CROUCH_END = 20f / 30f;
    /** 站起起点若是直立姿态，跳过坐起段，蹲起段到 0.42。 */
    private static final float UPRIGHT_CROUCH_END = 0.42f;

    private PlayDeadRecovery() {
    }

    private static float smooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3f - 2f * t);
    }

    /** 分段进度中的局部进度（0..1）。 */
    private static float segment(float t, float from, float to) {
        if (to <= from) {
            return t >= to ? 1f : 0f;
        }
        return smooth((t - from) / (to - from));
    }

    /**
     * 计算一步起身姿态。
     *
     * @param startPositions 起身开始时的刚体中心（格）
     * @param startRotations 起身开始时的刚体旋转（x,y,z,w），仿真/模型空间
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
        float restY = restPositions[1];
        float startRootY = startPositions[1];
        // 地面高度：躺倒时骨盆中心离地约 0.13 格；站姿骨盆中心离地约 0.9375 格。
        // 取两者中更贴近地面的估计，靠墙/凹坑里身体位置异常时也不会把坐姿抬到半空。
        float groundY = Math.min(startRootY - 0.13f, restY - 0.9f);
        float sitY = groundY + 0.28f;
        float crouchY = groundY + 0.63f;

        Quaternionf startTorso = quat(startRotations, 0);
        Vector3f up = new Vector3f(0f, 1f, 0f).rotate(startTorso);
        boolean uprightStart = up.y > 0.75f && restY - startRootY < 0.35f;

        // 躯干整体转正：先把 up 轴最短转到世界 +Y，再绕 Y 修正朝向，让坐起后
        // 面朝静止站姿的 -Z 方向。侧躺/背躺时最短旋转会留下一个任意 yaw，若不修正，
        // 坐姿躯干会侧着而腿朝前，像被拧着站起来。
        Quaternionf align = new Quaternionf().rotateTo(up, new Vector3f(0f, 1f, 0f));
        if (!Float.isFinite(align.x) || up.lengthSquared() < 1.0e-6f) {
            align.identity();
        }
        Vector3f facing = new Vector3f(0f, 0f, -1f).rotate(startTorso).rotate(align);
        facing.y = 0f;
        if (facing.lengthSquared() > 1.0e-6f) {
            float facingYaw = (float) Math.atan2(-facing.x, facing.z);
            align.premul(new Quaternionf().rotationY(facingYaw - (float) Math.PI));
        }
        Quaternionf lean = new Quaternionf().rotateX((float) Math.toRadians(30f));
        float sitEnd = uprightStart ? 0f : SIT_END;
        float crouchEnd = uprightStart ? UPRIGHT_CROUCH_END : CROUCH_END;

        // 骨盆：X/Z 随整体进度平滑归位，Y 走「坐地 → 蹲起 → 站姿」的分段高度。
        float xzProgress = smooth(t);
        outPositions[0] = lerp(startPositions[0], restPositions[0], xzProgress);
        outPositions[2] = lerp(startPositions[2], restPositions[2], xzProgress);
        float y;
        if (uprightStart) {
            y = lerp(startRootY, crouchY, segment(t, 0f, crouchEnd));
            y = lerp(y, restY, segment(t, crouchEnd, 1f));
        } else {
            y = lerp(startRootY, sitY, segment(t, 0f, sitEnd));
            y = lerp(y, crouchY, segment(t, sitEnd, crouchEnd));
            y = lerp(y, restY, segment(t, crouchEnd, 1f));
        }
        outPositions[1] = y;

        for (int i = 0; i < count; i++) {
            Quaternionf start = quat(startRotations, i);
            Quaternionf sit = sitTarget(i, start, align);
            Quaternionf crouch = crouchTarget(i, start, align, lean);
            Quaternionf result;
            if (uprightStart) {
                result = new Quaternionf(start).slerp(crouch, segment(t, 0f, crouchEnd));
                result.slerp(identityQuat(), segment(t, crouchEnd, 1f));
            } else {
                result = new Quaternionf(start).slerp(sit, segment(t, 0f, sitEnd));
                result.slerp(crouch, segment(t, sitEnd, crouchEnd));
                result.slerp(identityQuat(), segment(t, crouchEnd, 1f));
            }
            result.normalize();
            outRotations[i * 4] = result.x;
            outRotations[i * 4 + 1] = result.y;
            outRotations[i * 4 + 2] = result.z;
            outRotations[i * 4 + 3] = result.w;
        }
        derivePositions(outPositions, outRotations, anchorsX, anchorsY, anchorsZ);
    }

    private static Quaternionf sitTarget(int body, Quaternionf start, Quaternionf align) {
        return switch (body) {
            // 躯干按最短旋转整体转正，保留颈部/脊柱的当前弯曲。
            case 0, 1, 2 -> new Quaternionf(align).mul(start);
            // 手臂自然下垂在身侧（模型静止朝向为下垂）。
            case 3, 4, 5, 6, 7, 8 -> new Quaternionf();
            // 坐姿双腿向前伸直（模型面朝 -Z，绕 X +90° 把腿从向下转到向前），
            // 脚也顺着腿放平（脚尖朝前），而不是保持下垂。
            case 9, 10, 11, 12, 13, 14 -> axisAngleX(90f);
            default -> new Quaternionf(start);
        };
    }

    private static Quaternionf crouchTarget(int body, Quaternionf start, Quaternionf align,
                                             Quaternionf lean) {
        return switch (body) {
            case 0, 1, 2 -> new Quaternionf(lean).mul(align).mul(start);
            // 蹲姿手臂前伸保持平衡。
            case 3, 6 -> axisAngleX(45f);
            case 4, 7, 5, 8 -> axisAngleX(20f);
            // 蹲姿大腿接近水平，小腿垂直落地。
            case 9, 12 -> axisAngleX(80f);
            case 10, 13, 11, 14 -> new Quaternionf();
            default -> new Quaternionf(start);
        };
    }

    private static Quaternionf identityQuat() {
        return new Quaternionf();
    }

    private static Quaternionf quat(float[] rotations, int body) {
        return new Quaternionf(rotations[body * 4], rotations[body * 4 + 1],
                rotations[body * 4 + 2], rotations[body * 4 + 3]).normalize();
    }

    private static Quaternionf axisAngleX(float degrees) {
        return new Quaternionf().rotateX((float) Math.toRadians(degrees));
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

}
