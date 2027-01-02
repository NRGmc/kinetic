package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.core.util.MathUtil;
import com.kinetic.geckolib3.geo.animated.GeoModelState;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.kinetic.proto.network.PlayDeadFrame;
import net.minecraft.client.Camera;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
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
    private static final int HEADS_BODY = 2;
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
    private final Quaternionf scratchA = new Quaternionf();
    private final Quaternionf scratchB = new Quaternionf();
    private final Quaternionf scratchC = new Quaternionf();
    private final Vector3f euler = new Vector3f();
    private final Quaternionf cameraRotation = new Quaternionf();
    private final Matrix4f matrixScratch = new Matrix4f();
    private final Vector3f centerScratch = new Vector3f();
    private float cameraYaw;
    private float cameraPitch;
    private float cameraRoll;
    private Vec3 cameraPosition = Vec3.ZERO;
    private final float[] previousPositions = new float[PlayerRagdollRig.BODY_COUNT * 3];
    private final float[] previousRotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
    private boolean hasPrevious;
    private CameraPose settledCameraPose;
    private long frameReceivedNanos;
    private final Quaternionf previousRotation = new Quaternionf();
    private final Quaternionf currentRotation = new Quaternionf();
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

    /**
     * 把真实相机绑定到这具装死布娃娃的头部刚体。
     *
     * <p>位置：头部刚体中心沿「模型空间眼睛位置（相对头部中心，向前上方）」旋转；角度：
     * 直接取头部刚体的世界朝向（服务端帧已含 baseRotation），因此脖子点头、头部随刚体翻倒时
     * 相机一起翻，而不会受玩家鼠标影响。返回 false 表示当前帧还没有可用姿态，调用方保持原相机。
     */
    boolean applyCamera(Camera camera, float partialTick) {
        if (!captured) {
            return false;
        }
        // 头部刚体中心：在上一 authoritative 帧与当前帧之间按真实时间插值（最高 50 ms）。
        float alpha = hasPrevious
                ? Math.min(1f, Math.max(0f, (System.nanoTime() - frameReceivedNanos) / 50_000_000f))
                : 1f;
        CameraPose pose;
        if (alpha == 1f) {
            if (settledCameraPose == null) {
                settledCameraPose = cameraPose(1f, widthScale, heightScale);
            }
            pose = settledCameraPose;
        } else {
            pose = cameraPose(alpha, widthScale, heightScale);
        }
        var accessor = (com.kinetic.mixin.client.CameraAccessor) camera;
        accessor.kinetic$setPosition(pose.position());
        accessor.kinetic$setRotation(pose.yaw(), pose.pitch());
        cameraRotation.set(pose.rotation());
        cameraYaw = pose.yaw();
        cameraPitch = pose.pitch();
        cameraRoll = pose.roll();
        cameraPosition = pose.position();
        return true;
    }

    /** 用当前/上一帧的头部刚体求相机位置与角度；alpha=1 表示取最新帧。 */
    CameraPose cameraPose(float alpha, float width, float height) {
        int hp = HEADS_BODY * 3;
        int hr = HEADS_BODY * 4;
        float hx = hasPrevious ? Mth.lerp(alpha, previousPositions[hp], bodyPosition[hp])
                : bodyPosition[hp];
        float hy = hasPrevious ? Mth.lerp(alpha, previousPositions[hp + 1], bodyPosition[hp + 1])
                : bodyPosition[hp + 1];
        float hz = hasPrevious ? Mth.lerp(alpha, previousPositions[hp + 2], bodyPosition[hp + 2])
                : bodyPosition[hp + 2];
        currentRotation.set(bodyRotation[hr], bodyRotation[hr + 1],
                bodyRotation[hr + 2], bodyRotation[hr + 3]).normalize();
        if (hasPrevious && alpha < 1f) {
            previousRotation.set(previousRotations[hr], previousRotations[hr + 1],
                    previousRotations[hr + 2], previousRotations[hr + 3]).normalize();
            cameraRotation.set(previousRotation).slerp(currentRotation, alpha).normalize();
        } else {
            cameraRotation.set(currentRotation);
        }
        var pose = PlayDeadCameraPose.compute(hx, hy, hz, cameraRotation, width, height);
        return new CameraPose(pose.position(), pose.yaw(), pose.pitch(), pose.roll(), pose.rotation());
    }

    /** 相机绑定所需的头部刚体姿态（测试与渲染共用同一实现）。 */
    record CameraPose(Vec3 position, float yaw, float pitch, float roll, Quaternionf rotation) {
    }

    float cameraYaw() {
        return cameraYaw;
    }

    float cameraPitch() {
        return cameraPitch;
    }

    float cameraRoll() {
        return cameraRoll;
    }

    Vec3 cameraPosition() {
        return cameraPosition;
    }

    boolean apply(PlayDeadFrame frame) {
        if (frame.positions().size() != PlayerRagdollRig.BODY_COUNT * 3
                || frame.rotations().size() != PlayerRagdollRig.BODY_COUNT * 4) {
            return false;
        }
        boolean hadPose = captured;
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
            // 新的捕获帧没有动画前驱，不能从全零的“上一帧”插值。
            hadPose = false;
        }
        if (!captured) {
            return false;
        }
        // 渲染只按帧率发生，而权威帧是 20 Hz：保留上一帧，相机在两者之间按时间插值，
        // 不会把 20 Hz 的台阶直接暴露成镜头抖动。模型仍使用最新权威帧重建。
        if (hadPose) {
            System.arraycopy(bodyPosition, 0, previousPositions, 0, bodyPosition.length);
            System.arraycopy(bodyRotation, 0, previousRotations, 0, bodyRotation.length);
        }
        hasPrevious = hadPose;
        settledCameraPose = null;
        frameReceivedNanos = System.nanoTime();
        for (int i = 0; i < bodyPosition.length; i++) {
            bodyPosition[i] = frame.positions().getFloat(i);
        }
        for (int i = 0; i < bodyRotation.length; i++) {
            bodyRotation[i] = frame.rotations().getFloat(i);
        }
        rebuildPose();
        return true;
    }

    private void rebuildPose() {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            // 服务端帧里的刚体朝向已经是世界朝向（含 baseRotation）；模型要画进同一个世界，
            // 就应用完整世界增量，而不能像死亡布娃娃那样先剥掉 baseRotation。
            scratchA.set(bodyRotation[i * 4], bodyRotation[i * 4 + 1],
                    bodyRotation[i * 4 + 2], bodyRotation[i * 4 + 3]).normalize();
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
