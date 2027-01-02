package com.kinetic.hitbox;

import com.kinetic.client.playerragdoll.PlayerRagdollRig;

import java.util.ArrayList;
import java.util.List;

/**
 * 由服务端 Jolt 布娃娃的 15 个刚体直接写出的命中形状。
 *
 * <p>与布娃娃渲染使用同一组刚体中心/朝向/半尺寸，因此不再经过动画采样或客户端骨骼上传：
 * 命中盒就是刚体盒。只共享不变的模板，每份不同的历史姿态仍拥有独立的几何数组。
 */
public final class RagdollHitRig {
    private static final RigTemplate TEMPLATE = template();
    private final HitRig rig = new HitRig(TEMPLATE);

    public HitRig rig() {
        return rig;
    }

    private static RigTemplate template() {
        List<RigBone> bones = new ArrayList<>(PlayerRagdollRig.BODY_COUNT);
        List<RigBox> boxes = new ArrayList<>(PlayerRagdollRig.BODY_COUNT);
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            var body = PlayerRagdollRig.BODIES[i];
            bones.add(new RigBone(body.boneName(), RigBone.ROOT, 0, 0, 0, 0, 0, 0));
            boxes.add(new RigBox(i, 0, 0, 0,
                    PlayerRagdollRig.BODIES[i].hx() * PlayerRagdollRig.MODEL_UNIT,
                    PlayerRagdollRig.BODIES[i].hy() * PlayerRagdollRig.MODEL_UNIT,
                    PlayerRagdollRig.BODIES[i].hz() * PlayerRagdollRig.MODEL_UNIT,
                    i == 2 ? HitPart.HEAD : HitPart.BODY));
        }
        return new RigTemplate("ragdoll-play-dead", bones, boxes, 1, 1, 1);
    }

    /**
     * @param positions 15×3 刚体局部位置（格）
     * @param rotations 15×4 刚体局部姿态四元数（x,y,z,w）
     */
    public void write(float[] positions, float[] rotations) {
        if (positions.length != PlayerRagdollRig.BODY_COUNT * 3
                || rotations.length != PlayerRagdollRig.BODY_COUNT * 4) {
            throw new IllegalArgumentException("unexpected ragdoll pose length");
        }
        rig.invalidate();
        double[] data = rig.data();
        byte[] parts = rig.parts();
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            float x = rotations[i * 4];
            float y = rotations[i * 4 + 1];
            float z = rotations[i * 4 + 2];
            float w = rotations[i * 4 + 3];
            double norm = Math.sqrt(x * x + y * y + z * z + w * w);
            if (!(norm > 1e-9) || !Double.isFinite(norm)) {
                norm = 1.0;
                x = 0;
                y = 0;
                z = 0;
                w = 1;
            }
            x /= (float) norm;
            y /= (float) norm;
            z /= (float) norm;
            w /= (float) norm;

            double r00 = 1.0 - 2.0 * (y * y + z * z);
            double r01 = 2.0 * (x * y - w * z);
            double r02 = 2.0 * (x * z + w * y);
            double r10 = 2.0 * (x * y + w * z);
            double r11 = 1.0 - 2.0 * (x * x + z * z);
            double r12 = 2.0 * (y * z - w * x);
            double r20 = 2.0 * (x * z - w * y);
            double r21 = 2.0 * (y * z + w * x);
            double r22 = 1.0 - 2.0 * (x * x + y * y);

            double cx = positions[i * 3];
            double cy = positions[i * 3 + 1];
            double cz = positions[i * 3 + 2];
            double hx = PlayerRagdollRig.BODIES[i].hx() * PlayerRagdollRig.MODEL_UNIT;
            double hy = PlayerRagdollRig.BODIES[i].hy() * PlayerRagdollRig.MODEL_UNIT;
            double hz = PlayerRagdollRig.BODIES[i].hz() * PlayerRagdollRig.MODEL_UNIT;
            int b = i * HitRig.STRIDE;
            data[b] = cx;
            data[b + 1] = cy;
            data[b + 2] = cz;
            data[b + 3] = r00;
            data[b + 4] = r01;
            data[b + 5] = r02;
            data[b + 6] = r10;
            data[b + 7] = r11;
            data[b + 8] = r12;
            data[b + 9] = r20;
            data[b + 10] = r21;
            data[b + 11] = r22;
            data[b + 12] = hx;
            data[b + 13] = hy;
            data[b + 14] = hz;
            parts[i] = (byte) (i == 2 ? HitPart.HEAD.ordinal() : HitPart.BODY.ordinal());

            double ex = Math.abs(r00) * hx + Math.abs(r01) * hy + Math.abs(r02) * hz;
            double ey = Math.abs(r10) * hx + Math.abs(r11) * hy + Math.abs(r12) * hz;
            double ez = Math.abs(r20) * hx + Math.abs(r21) * hy + Math.abs(r22) * hz;
            rig.setBoxBounds(i, cx - ex, cy - ey, cz - ez, cx + ex, cy + ey, cz + ez);
            minX = Math.min(minX, cx - ex);
            minY = Math.min(minY, cy - ey);
            minZ = Math.min(minZ, cz - ez);
            maxX = Math.max(maxX, cx + ex);
            maxY = Math.max(maxY, cy + ey);
            maxZ = Math.max(maxZ, cz + ez);
        }
        rig.setBounds(minX, minY, minZ, maxX, maxY, maxZ);
        rig.markBuilt();
    }
}
