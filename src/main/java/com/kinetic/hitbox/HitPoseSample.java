package com.kinetic.hitbox;

import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端某个 tick 的命中姿态样本。只含 Minecraft/服务端可确定的事实，不含客户端上传的骨骼。
 *
 * @param velocity KINETIC 相邻姿态样本的位置差（不是 entity.deltaMovement；首个样本为 0）
 * @param headYaw  渲染语法的 netHeadYaw（-85..85，符号与 KINETIC 一致）
 * @param pitch    渲染语法的 headPitch（-XRot）
 * @param renderYaw 渲染器最终采用的模型朝向（爬梯时由梯子 FACING 覆盖，其余等于 bodyYaw）
 * @param animationTime 主频道当前动画已播放秒数（服务端按主频道状态起点镜像，不是步幅相位）
 * @param gunOverlayAnimation 枪械一次性频道（开火/换弹/近战）的覆盖动画；null 表示没有
 * @param gunOverlayTime    覆盖动画已播放秒数（PLAY_ONCE，超过长度夹到末帧）
 * @param elytra   鞘翅主频道的服务端重建变量；仅 ELYTRA 样本非 null
 */
public record HitPoseSample(
        long tick,
        Vec3 position,
        Vec3 velocity,
        float bodyYaw,
        float renderYaw,
        float headYaw,
        float pitch,
        ProjectilePlayerHitQuery.SupportedPose pose,
        String modelId,
        @Nullable String gunAnimation,
        double animationTime,
        boolean moving,
        boolean sprinting,
        boolean sneaking,
        @Nullable String gunOverlayAnimation,
        double gunOverlayTime,
        @Nullable AABB boundingBox,
        @Nullable ElytraPose elytra) {

    /**
     * 服务端镜像的鞘翅渲染变量（角度制）。
     *
     * <p>客户端这三项都是逐渲染帧平滑/弹簧状态，服务端只能按状态起点近似重建；
     * 它们驱动 {@code elytra_fly} 中的 AllBody/MAllBody 与双臂，不能用常量代替。
     */
    public record ElytraPose(double rotZDegrees, double yawSpringDegrees, double pitchSpringDegrees) {
        public ElytraPose {
            if (!Double.isFinite(rotZDegrees) || !Double.isFinite(yawSpringDegrees)
                    || !Double.isFinite(pitchSpringDegrees)) {
                throw new IllegalArgumentException("elytra pose values must be finite");
            }
        }
    }

    /**
     * 兼容旧测试构造：不带服务端 AABB 的样本仍可用于离线几何求值；
     * 生产历史样本带当前 tick AABB，用于命中形状的起点守卫。
     */
    public HitPoseSample(long tick, Vec3 position, Vec3 velocity, float bodyYaw,
                         float headYaw, float pitch,
                         ProjectilePlayerHitQuery.SupportedPose pose, String modelId,
                         @Nullable String gunAnimation, double animationTime,
                         boolean moving, boolean sprinting, boolean sneaking) {
        this(tick, position, velocity, bodyYaw, bodyYaw, headYaw, pitch, pose, modelId,
                gunAnimation, animationTime, moving, sprinting, sneaking,
                null, 0.0, null, null);
    }
}
