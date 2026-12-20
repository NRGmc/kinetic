package com.kinetic.hitbox;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 服务端某个 tick 的命中姿态样本。只含 Minecraft/服务端可确定的事实，不含客户端上传的骨骼。
 *
 * @param velocity TaCZ 同构的相邻位置差（不是 entity.deltaMovement）
 * @param headYaw  渲染语法的 netHeadYaw（-85..85，符号与 KINETIC 一致）
 * @param pitch    渲染语法的 headPitch（-XRot）
 */
public record HitPoseSample(
        long tick,
        Vec3 position,
        Vec3 velocity,
        float bodyYaw,
        float headYaw,
        float pitch,
        ProjectilePlayerHitQuery.SupportedPose pose,
        String modelId,
        @Nullable String gunAnimation,
        double walkPhase,
        boolean moving,
        boolean sprinting,
        boolean sneaking) {
}
