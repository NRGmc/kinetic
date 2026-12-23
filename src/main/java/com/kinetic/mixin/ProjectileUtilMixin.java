package com.kinetic.mixin;

import com.kinetic.hitbox.Gd656PeekCompat;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeProbe;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import com.kinetic.hitbox.ProjectileQueryState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/** Replaces only the player clip in Minecraft's shared projectile narrow phase. */
@Mixin(net.minecraft.world.entity.projectile.ProjectileUtil.class)
public class ProjectileUtilMixin {

    @Unique
    private static final ThreadLocal<ProjectileQueryState> kinetic$queryState =
            ThreadLocal.withInitial(ProjectileQueryState::new);

    private static final String TARGET_METHOD =
            "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;"
                    + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;"
                    + "Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)"
                    + "Lnet/minecraft/world/phys/EntityHitResult;";

    /**
     * GD656Peek 侧倾与内置模型（鞘翅/爬梯等）会越出原版 AABB。候选查询用有界扩大盒，
     * 再把不支持的候选收回到原搜索盒；只有正在探头或有受支持模型形状的玩家获得额外
     * 候选机会，原版候选顺序和非玩家范围不变。
     */
    @WrapOperation(method = TARGET_METHOD,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getEntities("
                            + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;"
                            + "Ljava/util/function/Predicate;)Ljava/util/List;"))
    private static List<Entity> kinetic$peekCandidateSearch(
            Level level, Entity shooter, AABB searchBox, Predicate<Entity> filter,
            Operation<List<Entity>> original) {
        if (HitShapeToggle.disabled) {
            return original.call(level, shooter, searchBox, filter);
        }
        AABB expanded = ProjectilePlayerHitQuery.expandSearchForModel(
                Gd656PeekCompat.expandSearch(searchBox));
        List<Entity> found = original.call(level, shooter, expanded, filter);
        int firstDropped = -1;
        for (int i = 0; i < found.size(); i++) {
            if (!ProjectilePlayerHitQuery.preserveSearchCandidate(found.get(i), searchBox)) {
                firstDropped = i;
                break;
            }
        }
        if (firstDropped < 0) {
            return found;
        }
        List<Entity> kept = new ArrayList<>(found.size());
        kept.addAll(found.subList(0, firstDropped));
        for (int i = firstDropped; i < found.size(); i++) {
            Entity candidate = found.get(i);
            if (ProjectilePlayerHitQuery.preserveSearchCandidate(candidate, searchBox)) {
                kept.add(candidate);
            }
        }
        return kept;
    }

    @Inject(method = TARGET_METHOD, at = @At("HEAD"))
    private static void kinetic$resetQueryState(Level level, Entity shooter, Vec3 start, Vec3 end,
                                                AABB box, Predicate<Entity> filter, float inflate,
                                                CallbackInfoReturnable<EntityHitResult> cir) {
        kinetic$queryState.get().reset();
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastCandidateCount = 0;
            HitShapeProbe.lastPart = null;
            HitShapeProbe.lastProne = false;
            HitShapeProbe.lastHit = false;
        }
    }

    @WrapOperation(method = TARGET_METHOD,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/AABB;clip(Lnet/minecraft/world/phys/Vec3;"
                            + "Lnet/minecraft/world/phys/Vec3;)Ljava/util/Optional;"))
    private static Optional<Vec3> kinetic$clipPlayerShape(AABB inflatedBounds, Vec3 start, Vec3 end,
                                                          Operation<Optional<Vec3>> original,
                                                          @Local(ordinal = 2) Entity candidate,
                                                          @Local(argsOnly = true, ordinal = 0) float inflate) {
        boolean probe = HitShapeProbe.enabled;
        if (probe) {
            HitShapeProbe.lastCandidateCount++;
        }
        if (HitShapeToggle.disabled || !(candidate instanceof Player player)) {
            return original.call(inflatedBounds, start, end);
        }

        ProjectilePlayerHitQuery.SupportedPose pose = ProjectilePlayerHitQuery.supportedPose(player);
        if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            return ProjectilePlayerHitQuery.clipVanilla(player, inflatedBounds, start, end);
        }
        try {
            HitRig rig = ProjectilePlayerHitQuery.raycastPlayer(
                    player, pose, start, end, inflate, probe, inflatedBounds);
            if (rig == null) {
                return Optional.empty();
            }
            Vec3 hit = ProjectilePlayerHitQuery.worldHit(start, end, rig.hitFraction());
            double distance = start.distanceToSqr(hit);
            ProjectileQueryState state = kinetic$queryState.get();
            if (distance < state.bestDistance) {
                state.bestEntity = player;
                state.bestHit = hit;
                state.bestDistance = distance;
            }
            return Optional.of(hit);
        } catch (Throwable ignored) {
            // An unavailable shape leaves the caller's AABB narrow phase in control.
            return original.call(inflatedBounds, start, end);
        }
    }

    @WrapOperation(method = TARGET_METHOD,
            at = @At(value = "NEW", target = "net/minecraft/world/phys/EntityHitResult"))
    private static EntityHitResult kinetic$preserveShapeHitPosition(
            Entity entity, Operation<EntityHitResult> original) {
        ProjectileQueryState state = kinetic$queryState.get();
        EntityHitResult result = entity == state.bestEntity && state.bestHit != null
                ? new EntityHitResult(entity, state.bestHit)
                : original.call(entity);
        state.reset();
        return result;
    }
}
