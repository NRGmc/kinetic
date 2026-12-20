package com.kinetic.hitbox;

import com.kinetic.model.catalog.builtin.BuiltinModelIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.function.Predicate;

/** Shared player narrow phase for projectile adapters with a vanilla AABB query contract. */
public final class ProjectilePlayerHitQuery {

    public enum SupportedPose {
        UNSUPPORTED,
        STANDING,
        PRONE
    }

    private static RigTemplate template;
    private static HitRig rig;
    private static boolean rigLayerKnown;
    private static boolean rigOuterLayer;
    private static double[] localStart;
    private static double[] localEnd;

    private ProjectilePlayerHitQuery() {
    }

    /**
     * Replaces the entity narrow phase while retaining the caller's candidate query and filter.
     * Unsupported player poses and non-player entities keep the vanilla AABB narrow phase.
     */
    public static EntityHitResult findEntityHitResult(Level level, Entity shooter,
                                                       Vec3 start, Vec3 end, AABB box,
                                                       Predicate<Entity> filter, float inflate) {
        boolean probe = HitShapeProbe.enabled;
        if (probe) {
            resetProbe();
        }

        Entity bestEntity = null;
        Vec3 bestHit = null;
        double bestDistance = Double.MAX_VALUE;
        // GD656Peek 的整体侧倾会把上半身移出原版 AABB；只扩大候选粗筛，
        // 命中位置仍由模型形状或原版膨胀 AABB 的窄相决定。扩大后必须把非探头候选过滤回
        // 原搜索盒，避免顺带改变调用方原本会考虑的其他实体。
        AABB originalSearchBox = box;
        AABB candidateSearchBox = Gd656PeekCompat.expandSearch(box);
        boolean expanded = candidateSearchBox != originalSearchBox;

        for (Entity candidate : level.getEntities(shooter, candidateSearchBox, filter)) {
            if (expanded && !Gd656PeekCompat.preserveCandidate(candidate, originalSearchBox)) {
                continue;
            }
            if (probe) {
                HitShapeProbe.lastCandidateCount++;
            }
            if (!(candidate instanceof Player player)) {
                Optional<Vec3> vanilla = candidate.getBoundingBox().inflate(inflate).clip(start, end);
                if (vanilla.isPresent()) {
                    double distance = start.distanceToSqr(vanilla.get());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestEntity = candidate;
                        bestHit = vanilla.get();
                    }
                }
                continue;
            }

            SupportedPose pose = supportedPose(player);
            if (pose == SupportedPose.UNSUPPORTED) {
                Optional<Vec3> vanilla = clipVanilla(player, player.getBoundingBox().inflate(inflate), start, end);
                if (vanilla.isPresent()) {
                    double distance = start.distanceToSqr(vanilla.get());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestEntity = player;
                        bestHit = vanilla.get();
                    }
                }
                continue;
            }

            HitRig hitRig = raycastPlayer(player, pose, start, end, inflate, probe);
            if (hitRig == null) {
                continue;
            }
            double hitDistance = hitRig.hitT();
            double distance = hitDistance * hitDistance;
            if (distance < bestDistance) {
                bestDistance = distance;
                bestEntity = player;
                bestHit = worldHit(start, end, hitRig.hitFraction());
            }
        }

        return bestEntity == null ? null : new EntityHitResult(bestEntity, bestHit);
    }

    /** Classifies the player's server-visible pose against the baked hit shapes. */
    public static SupportedPose supportedPose(Player player) {
        if (!BuiltinModelIndex.isBuiltinPlayerModel(HitPoseFactory.modelFor(player))) {
            return SupportedPose.UNSUPPORTED;
        }
        if (player.getPose() == Pose.SWIMMING
                && !player.isSwimming()
                && !player.isFallFlying()) {
            return SupportedPose.PRONE;
        }
        if (matchesStanding(player)) {
            return SupportedPose.STANDING;
        }
        return SupportedPose.UNSUPPORTED;
    }

    /**
     * Tests a supported player against the shared cached shape.
     *
     * @return the hit rig for a hit, or {@code null} for a shape miss
     */
    public static HitRig raycastPlayer(Player player, SupportedPose pose,
                                      Vec3 start, Vec3 end, double inflate, boolean recordProbe) {
        if (pose == SupportedPose.UNSUPPORTED) {
            throw new IllegalArgumentException("Player pose has no matching hit shape");
        }
        if (!Double.isFinite(inflate)) {
            throw new IllegalArgumentException("Projectile inflate must be finite");
        }
        boolean prone = pose == SupportedPose.PRONE;

        HitPoseSample sample = PlayerPoseHistory.live(player);
        HitRig animated = HitPoseFactory.rigFor(player, sample);
        Gd656PeekCompat.Lean lean = Gd656PeekCompat.activeLean(player);
        if (animated != null) {
            return raycastWithRig(animated, pose, sample.bodyYaw(), sample.position(),
                    start, end, inflate, recordProbe, false, lean);
        }

        // 旧静态形状只作资源求值失败时的回退；未知模型在 supportedPose 已被排除，不会套用 Steve。
        HitRig hitRig = cachedRig();
        if (hitRig == null || !hitRig.isBuilt()) {
            throw new IllegalStateException("Built-in projectile hit shape is unavailable");
        }

        return raycastWithRig(hitRig, pose, player.yBodyRot, player.position(), start, end,
                inflate, recordProbe, prone, lean);
    }

    /**
     * 对 TaCZ 选中的历史样本求交。origin 包含与该样本对应的 TaCZ 位移补偿；
     * 动画中的 prone Root 已经包含趴姿变换，不能再套一次 ProneTransform。
     */
    public static HitRig raycastSample(Player player, HitPoseSample sample, Vec3 origin,
                                       Vec3 start, Vec3 end, double inflate, boolean recordProbe) {
        if (sample.pose() == SupportedPose.UNSUPPORTED || !Double.isFinite(inflate)) {
            return null;
        }
        HitRig animated = HitPoseFactory.rigFor(player, sample);
        if (animated == null) {
            return null;
        }
        return raycastWithRig(animated, sample.pose(), sample.bodyYaw(), origin,
                start, end, inflate, recordProbe, false, Gd656PeekCompat.activeLean(player));
    }

    static HitRig raycastWithRig(HitRig hitRig, SupportedPose pose, float bodyYaw,
                                         Vec3 origin, Vec3 start, Vec3 end, double inflate,
                                         boolean recordProbe, boolean legacyProneTransform) {
        return raycastWithRig(hitRig, pose, bodyYaw, origin, start, end, inflate, recordProbe,
                legacyProneTransform, null);
    }

    static HitRig raycastWithRig(HitRig hitRig, SupportedPose pose, float bodyYaw,
                                         Vec3 origin, Vec3 start, Vec3 end, double inflate,
                                         boolean recordProbe, boolean legacyProneTransform,
                                         @Nullable Gd656PeekCompat.Lean lean) {
        double yaw = Math.toRadians(180.0 - bodyYaw);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double[] startLocal = scratchStart();
        double[] endLocal = scratchEnd();
        toLocalWithPeek(start.x - origin.x, start.y - origin.y, start.z - origin.z,
                legacyProneTransform, cos, sin, bodyYaw, lean, startLocal);
        toLocalWithPeek(end.x - origin.x, end.y - origin.y, end.z - origin.z,
                legacyProneTransform, cos, sin, bodyYaw, lean, endLocal);

        boolean hit = hitRig.raycastSegment(startLocal[0], startLocal[1], startLocal[2],
                endLocal[0], endLocal[1], endLocal[2], inflate);
        if (recordProbe) {
            HitShapeProbe.lastProne = pose == SupportedPose.PRONE;
            double[] lastLocal = HitShapeProbe.lastLocal;
            lastLocal[0] = startLocal[0];
            lastLocal[1] = startLocal[1];
            lastLocal[2] = startLocal[2];
            lastLocal[3] = endLocal[0];
            lastLocal[4] = endLocal[1];
            lastLocal[5] = endLocal[2];
            HitShapeProbe.lastHit = hit;
            HitShapeProbe.lastPart = hit ? hitRig.hitPart() : null;
        }
        return hit ? hitRig : null;
    }

    /**
     * 近战判定：攻击者视线射线是否覆盖目标的逐骨骼形状。
     *
     * <p>原版近战没有射线——客户端用 AABB 选中目标，服务端只校验距离。所以玩家会看到
     * "对着空气挥也掉血"（AABB 比模型大）。这里在服务端补一道形状校验：视线射线打不到
     * 目标的模型就不让这次攻击生效。
     *
     * <p>保守策略：姿态不支持、形状不可用、任何异常 → 返回 {@code true}（放行，保持原版行为）。
     * 只有明确测出"没打中模型"时才否决。
     */
    public static boolean meleeCovers(Player attacker, Player target) {
        SupportedPose pose = supportedPose(target);
        if (pose == SupportedPose.UNSUPPORTED) {
            return true;
        }
        HitRig hitRig = cachedRig();
        if (hitRig == null || !hitRig.isBuilt()) {
            return true;
        }
        Vec3 eye = attacker.getEyePosition();
        double reach = 3.0 + target.getBbWidth() * 0.5;
        Vec3 end = eye.add(attacker.getViewVector(1.0f).scale(reach));

        double[] startLocal = scratchStart();
        double[] endLocal = scratchEnd();
        double yaw = Math.toRadians(180.0 - target.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        boolean prone = pose == SupportedPose.PRONE;
        Gd656PeekCompat.Lean lean = Gd656PeekCompat.activeLean(target);
        toLocalWithPeek(eye.x - target.getX(), eye.y - target.getY(), eye.z - target.getZ(),
                prone, cos, sin, target.yBodyRot, lean, startLocal);
        toLocalWithPeek(end.x - target.getX(), end.y - target.getY(), end.z - target.getZ(),
                prone, cos, sin, target.yBodyRot, lean, endLocal);

        // 贴脸时眼睛可能已经在形状内部：原版 AABB.clip 对起点在内返回空，
        // 但近战不该因为"站得太近"判空——先看起点是否在形状内。
        if (hitRig.contains(startLocal[0], startLocal[1], startLocal[2])) {
            return true;
        }
        return hitRig.raycastSegment(startLocal[0], startLocal[1], startLocal[2],
                endLocal[0], endLocal[1], endLocal[2], 0.0);
    }

    /** Maps a hit fraction on the original world-space segment to its world hit position. */
    public static Vec3 worldHit(Vec3 start, Vec3 end, double fraction) {
        return new Vec3(
                start.x + (end.x - start.x) * fraction,
                start.y + (end.y - start.y) * fraction,
                start.z + (end.z - start.z) * fraction);
    }

    /** Cached immutable-pose shape shared by the supported projectile adapters. */
    public static HitRig cachedRig() {
        boolean outerLayer = PlayerHitboxLayer.outerSkin();
        if (rigLayerKnown && rigOuterLayer == outerLayer) {
            return rig;
        }
        rigLayerKnown = true;
        rigOuterLayer = outerLayer;
        template = BuiltinRig.baked(outerLayer);
        if (template == null) {
            rig = null;
            return null;
        }
        HitRigBuilder builder = new HitRigBuilder(template);
        builder.reset();
        rig = builder.rebuild();
        if (!rig.isBuilt()) {
            rig = null;
        }
        return rig;
    }

    private static boolean matchesStanding(Player player) {
        return Math.abs(player.getBbHeight() - 1.8D) < 0.01D
                && !player.isPassenger()
                && !player.isSwimming()
                && !player.isFallFlying()
                && player.getPose() == Pose.STANDING;
    }

    private static void resetProbe() {
        HitShapeProbe.lastCandidateCount = 0;
        HitShapeProbe.lastPart = null;
        HitShapeProbe.lastProne = false;
        HitShapeProbe.lastHit = false;
    }

    private static double[] scratchStart() {
        if (localStart == null) {
            localStart = new double[3];
            localEnd = new double[3];
        }
        return localStart;
    }

    private static double[] scratchEnd() {
        scratchStart();
        return localEnd;
    }

    /**
     * 姿态不受支持（蹲伏、骑乘、未知模型等）时仍沿用原版膨胀 AABB；若 GD656Peek
     * 正在探头，则把射线先逆变换到未侧倾的局部空间再裁剪同一个 AABB。返回的命中点
     * 仍投影回原始世界线段，候选距离与调用方逻辑不因旋转而改变。
     */
    public static Optional<Vec3> clipVanilla(Player player, AABB inflatedBox, Vec3 start, Vec3 end) {
        Gd656PeekCompat.Lean lean = Gd656PeekCompat.activeLean(player);
        if (lean == null) {
            return inflatedBox.clip(start, end);
        }
        double ox = player.getX();
        double oy = player.getY();
        double oz = player.getZ();
        double[] s = new double[3];
        double[] e = new double[3];
        Gd656PeekCompat.inverseLean(start.x - ox, start.y - oy, start.z - oz,
                player.yBodyRot, lean.angleDegrees(), s);
        Gd656PeekCompat.inverseLean(end.x - ox, end.y - oy, end.z - oz,
                player.yBodyRot, lean.angleDegrees(), e);
        Vec3 unrotatedStart = new Vec3(ox + s[0], oy + s[1], oz + s[2]);
        Vec3 unrotatedEnd = new Vec3(ox + e[0], oy + e[1], oz + e[2]);
        Optional<Vec3> hit = inflatedBox.clip(unrotatedStart, unrotatedEnd);
        if (hit.isEmpty()) {
            return hit;
        }
        double length = unrotatedStart.distanceTo(unrotatedEnd);
        if (!(length > 1.0e-9D)) {
            return Optional.empty();
        }
        double fraction = unrotatedStart.distanceTo(hit.get()) / length;
        return Optional.of(worldHit(start, end, fraction));
    }

    private static void toLocalWithPeek(double x, double y, double z, boolean prone,
                                        double cos, double sin, float bodyYaw,
                                        @Nullable Gd656PeekCompat.Lean lean, double[] out) {
        if (lean != null) {
            Gd656PeekCompat.inverseLean(x, y, z, bodyYaw, lean.angleDegrees(), out);
            x = out[0];
            y = out[1];
            z = out[2];
        }
        toLocal(x, y, z, prone, cos, sin, out);
    }

    private static void toLocal(double x, double y, double z, boolean prone,
                                double cos, double sin, double[] out) {
        double localX = x * cos - z * sin;
        double localZ = x * sin + z * cos;
        if (!prone) {
            out[0] = localX;
            out[1] = y;
            out[2] = localZ;
            return;
        }
        ProneTransform.proneToStanding(localX, y, localZ, out);
    }
}
