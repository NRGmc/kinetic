package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.core.util.MathUtil;
import com.kinetic.geckolib3.geo.animated.GeoModelState;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.kinetic.proto.network.PlayDeadFrame;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 客户端对服务端装死布娃娃的只读渲染实例。
 *
 * <p>没有 Jolt、没有本地物理：刚体位姿完全来自服务端帧，客户端只把同一组刚体映射回 KINETIC
 * 骨骼属性求蒙皮。这样所有观察者看到的身体与服务器命中盒使用同一份权威姿态。
 */
final class PlayDeadRemoteRagdoll implements AutoCloseable {
    private static final int ATTR = AnimatedGeoModel.BONE_ATTRIBUTE_COUNT;
    private final AnimatedGeoModel model;
    private final GeoModelState renderState = new GeoModelState();
    private final PlayerRagdollRig.Resolved rig;
    /** 模型层级里最近的被驱动祖先（不一定是物理关节父级，腿是典型）。 */
    private final int[] visualParent;
    private final float[] base;
    private final float[] attributes;
    private final float widthScale;
    private final float heightScale;
    private final float[] capturedGlobal = new float[PlayerRagdollRig.BODY_COUNT * 4];
    private final float[] capturedLocal = new float[PlayerRagdollRig.BODY_COUNT * 4];
    private final Quaternionf[] chainFrame = new Quaternionf[PlayerRagdollRig.BODY_COUNT];
    private final Quaternionf[] delta = new Quaternionf[PlayerRagdollRig.BODY_COUNT];
    private final float[] bodyPosition = new float[PlayerRagdollRig.BODY_COUNT * 3];
    private final float[] bodyRotation = new float[PlayerRagdollRig.BODY_COUNT * 4];
    private final Quaternionf baseRotation = new Quaternionf();
    private final Quaternionf scratchA = new Quaternionf();
    private final Quaternionf scratchB = new Quaternionf();
    private final Quaternionf scratchC = new Quaternionf();
    private final Vector3f euler = new Vector3f();
    private final Matrix4f matrixScratch = new Matrix4f();
    private final Vector3f centerScratch = new Vector3f();
    private final String modelId;
    private final ResourceLocation texture;
    private float anchorX;
    private float anchorY;
    private float anchorZ;
    private boolean captured;

    private PlayDeadRemoteRagdoll(PlayerRagdollCapture.Captured capturedPose,
                                  PlayerRagdollRig.Resolved rig) {
        this.model = new AnimatedGeoModel(capturedPose.source());
        this.base = capturedPose.attributes().clone();
        this.attributes = model.getBoneAttributes();
        this.rig = rig;
        this.visualParent = PlayerRagdollRig.visualParents(model);
        this.widthScale = capturedPose.widthScale();
        this.heightScale = capturedPose.heightScale();
        this.modelId = capturedPose.modelId();
        this.texture = capturedPose.texture();
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            chainFrame[i] = new Quaternionf();
            delta[i] = new Quaternionf();
        }
    }

    @Nullable
    static PlayDeadRemoteRagdoll create(AbstractClientPlayer player) {
        var captured = PlayerRagdollCapture.capture(player);
        if (captured == null) {
            return null;
        }
        try {
            var model = new AnimatedGeoModel(captured.source());
            var rig = PlayerRagdollRig.resolve(model);
            if (rig == null) {
                return null;
            }
            return new PlayDeadRemoteRagdoll(captured, rig);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    boolean apply(PlayDeadFrame frame) {
        if (frame.positions().size() != PlayerRagdollRig.BODY_COUNT * 3
                || frame.rotations().size() != PlayerRagdollRig.BODY_COUNT * 4) {
            return false;
        }
        if (frame.initial()) {
            if (frame.capturedGlobal().size() != PlayerRagdollRig.BODY_COUNT * 4
                    || frame.capturedLocal().size() != PlayerRagdollRig.BODY_COUNT * 4) {
                return false;
            }
            for (int i = 0; i < capturedGlobal.length; i++) {
                capturedGlobal[i] = frame.capturedGlobal().getFloat(i);
                capturedLocal[i] = frame.capturedLocal().getFloat(i);
            }
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                var g = new Quaternionf(capturedGlobal[i * 4], capturedGlobal[i * 4 + 1],
                        capturedGlobal[i * 4 + 2], capturedGlobal[i * 4 + 3]).normalize();
                var l = new Quaternionf(capturedLocal[i * 4], capturedLocal[i * 4 + 1],
                        capturedLocal[i * 4 + 2], capturedLocal[i * 4 + 3]).normalize();
                chainFrame[i].set(g).mul(l.conjugate());
            }
            captured = true;
        }
        if (!captured) {
            return false;
        }
        for (int i = 0; i < bodyPosition.length; i++) {
            bodyPosition[i] = frame.positions().getFloat(i);
        }
        for (int i = 0; i < bodyRotation.length; i++) {
            bodyRotation[i] = frame.rotations().getFloat(i);
        }
        baseRotation.rotationY((180f - frame.bodyYaw()) * Mth.DEG_TO_RAD);
        rebuildPose();
        return true;
    }

    private void rebuildPose() {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            scratchA.set(bodyRotation[i * 4], bodyRotation[i * 4 + 1],
                    bodyRotation[i * 4 + 2], bodyRotation[i * 4 + 3]);
            scratchA.set(scratchB.set(baseRotation).conjugate().mul(scratchA));
            delta[i].set(scratchA).mul(scratchC.set(capturedGlobal[i * 4], capturedGlobal[i * 4 + 1],
                    capturedGlobal[i * 4 + 2], capturedGlobal[i * 4 + 3]).normalize().invert());
        }
        System.arraycopy(base, 0, attributes, 0, Math.min(base.length, attributes.length));
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            // 回写骨骼属性要看模型真实层级：物理关节把腿挂在骨盆，但模型腿在
            // DownBody 下，与骨盆平级；用物理父级会让腿不跟着躯干倒。
            int parent = visualParent[i];
            scratchA.set(chainFrame[i]).conjugate();
            if (parent >= 0) {
                scratchA.mul(scratchB.set(delta[parent]).conjugate());
            }
            scratchA.mul(delta[i]).mul(chainFrame[i]);
            var local = new Quaternionf(capturedLocal[i * 4], capturedLocal[i * 4 + 1],
                    capturedLocal[i * 4 + 2], capturedLocal[i * 4 + 3]).normalize();
            scratchA.mul(local);
            MathUtil.getEulerAnglesZYX(scratchA, euler);
            int offset = rig.bone[i] * ATTR;
            attributes[offset] = euler.x;
            attributes[offset + 1] = euler.y;
            attributes[offset + 2] = euler.z;
        }
        if (!renderState.extract(model)) {
            throw new IllegalStateException("native pose extraction failed for remote play-dead ragdoll");
        }
        measureAnchor();
    }

    private void measureAnchor() {
        var pose = renderState.getNativeState().getBonePoses().getPose(rig.bone[0], matrixScratch);
        centerScratch.set(PlayerRagdollRig.centerX(0), PlayerRagdollRig.centerY(0),
                PlayerRagdollRig.centerZ(0));
        pose.transformPosition(centerScratch);
        anchorX = bodyPosition[0] - widthScale * centerScratch.x;
        anchorY = bodyPosition[1] - heightScale * centerScratch.y;
        anchorZ = bodyPosition[2] - widthScale * centerScratch.z;
    }

    GeoModelState renderState() {
        return renderState;
    }

    float anchorX() {
        return anchorX;
    }

    float anchorY() {
        return anchorY;
    }

    float anchorZ() {
        return anchorZ;
    }

    float widthScale() {
        return widthScale;
    }

    float heightScale() {
        return heightScale;
    }

    float[] bodyPositions() {
        return bodyPosition;
    }

    ResourceLocation texture() {
        return texture;
    }

    String modelId() {
        return modelId;
    }

    @Override
    public void close() {
        renderState.close();
    }
}
