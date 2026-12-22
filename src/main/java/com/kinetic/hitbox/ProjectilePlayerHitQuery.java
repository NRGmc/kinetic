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
        CROUCHING,
        PRONE
    }

    /** 可随调用直接丢弃的形状求值失败；调用方应回退到本条投射物自己的原版 AABB 路径。 */
    static final class ShapeUnavailableException extends RuntimeException {
        ShapeUnavailableException() {
            super("built-in player hit shape is unavailable");
        }
    }

    private static final class Scratch {
        private final double[] start = new double[3];
        private final double[] end = new double[3];
        private final double[] offset = new double[3];
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);
    private static RigTemplate template;
    private static HitRig rig;
    private static boolean rigLayerKnown;
    private static boolean rigOuterLayer;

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

            HitRig hitRig;
            try {
                hitRig = raycastPlayer(player, pose, start, end, inflate, probe,
                        player.getBoundingBox().inflate(inflate));
            } catch (ShapeUnavailableException unavailable) {
                // 资源和动画表达式求值失败时只对这一名候选回退它自己的原版膨胀盒，
                // 不能把 Alex/卧姿硬套成静态 Steve，也不能把候选整个删掉。
                Optional<Vec3> vanilla = clipVanilla(player,
                        player.getBoundingBox().inflate(inflate), start, end);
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
        return classifyPose(player);
    }

    /** 只按服务端状态分类姿态，不读取模型能力；供每 tick 动画时钟使用。 */
    static SupportedPose classifyPose(Player player) {
        // 这些服务端状态会在客户端抢占主频道（死亡、载具、冲刺游泳、鞘翅、激流三叉戟、
        // 爬梯、创造飞行等），当前没有对应的精确动画求值，宁可回退 AABB 也不能套错形状。
        if (player.isDeadOrDying() || player.isSpectator() || player.isPassenger()
                || player.isAutoSpinAttack() || player.isFallFlying() || player.isSwimming()
                || player.getAbilities().flying || player.onClimbable()) {
            return SupportedPose.UNSUPPORTED;
        }
        if (player.getPose() == Pose.SWIMMING) {
            // 手写/兼容姿态里没有 isSwimming 的 SWIMMING 才是匍匐；ParCool 滑铲速度远高于爬行，
            // 同一姿势却会在客户端走跑酷控制器。当前速度或最近 40 tick 曾高速都保守回退，
            // 覆盖客户端 SlideLock 在滑铲停下后的尾部。
            return isFastGroundMovement(player) || PlayerHitPoseClock.recentFastSwimming(player)
                    ? SupportedPose.UNSUPPORTED : SupportedPose.PRONE;
        }
        if (player.getPose() == Pose.CROUCHING) {
            return matchesCrouching(player) ? SupportedPose.CROUCHING : SupportedPose.UNSUPPORTED;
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
        return raycastPlayer(player, pose, start, end, inflate, recordProbe, null);
    }

    /**
     * @param guard 本条投射物原版路径会裁剪的实体 AABB（世界坐标）。起点已在其中的射线
     *              在原版 {@code AABB.clip} 里不会命中，形状路径必须先做同一守卫，否则
     *              从盒内缝隙出发的多 tick 射线会反复命中。
     */
    public static HitRig raycastPlayer(Player player, SupportedPose pose,
                                      Vec3 start, Vec3 end, double inflate, boolean recordProbe,
                                      @Nullable AABB guard) {
        if (pose == SupportedPose.UNSUPPORTED) {
            throw new IllegalArgumentException("Player pose has no matching hit shape");
        }
        if (!Double.isFinite(inflate)) {
            throw new IllegalArgumentException("Projectile inflate must be finite");
        }

        HitPoseSample sample = PlayerPoseHistory.live(player);
        if (sample == null) {
            throw new ShapeUnavailableException();
        }
        HitRig animated = HitPoseFactory.rigFor(player, sample);
        if (animated == null) {
            // 资源或表达式不可用时交给调用方回退本条候选的原版 AABB；不能用静态 Steve 顶替。
            throw new ShapeUnavailableException();
        }
        Gd656PeekCompat.Lean lean = Gd656PeekCompat.activeLean(player);
        return raycastWithRig(animated, pose, sample.bodyYaw(), sample.position(),
                start, end, inflate, recordProbe, false, lean, guard);
    }

    /**
     * 对 TaCZ 选中的历史样本求交。origin 包含与该样本对应的 TaCZ 位移补偿；
     * 动画中的 prone Root 已经包含趴姿变换，不能再套一次 ProneTransform。
     */
    public static HitRig raycastSample(Player player, HitPoseSample sample, Vec3 origin,
                                       Vec3 start, Vec3 end, double inflate, boolean recordProbe) {
        return raycastSample(player, sample, origin, start, end, inflate, recordProbe, null);
    }

    public static HitRig raycastSample(Player player, HitPoseSample sample, Vec3 origin,
                                       Vec3 start, Vec3 end, double inflate, boolean recordProbe,
                                       @Nullable AABB guard) {
        if (sample.pose() == SupportedPose.UNSUPPORTED || !Double.isFinite(inflate)) {
            return null;
        }
        HitRig animated = HitPoseFactory.rigFor(player, sample);
        if (animated == null) {
            return null;
        }
        return raycastWithRig(animated, sample.pose(), sample.bodyYaw(), origin,
                start, end, inflate, recordProbe, false, Gd656PeekCompat.activeLean(player), guard);
    }

    static HitRig raycastWithRig(HitRig hitRig, SupportedPose pose, float bodyYaw,
                                         Vec3 origin, Vec3 start, Vec3 end, double inflate,
                                         boolean recordProbe, boolean legacyProneTransform) {
        return raycastWithRig(hitRig, pose, bodyYaw, origin, start, end, inflate, recordProbe,
                legacyProneTransform, null, null);
    }

    static HitRig raycastWithRig(HitRig hitRig, SupportedPose pose, float bodyYaw,
                                         Vec3 origin, Vec3 start, Vec3 end, double inflate,
                                         boolean recordProbe, boolean legacyProneTransform,
                                         @Nullable Gd656PeekCompat.Lean lean) {
        return raycastWithRig(hitRig, pose, bodyYaw, origin, start, end, inflate, recordProbe,
                legacyProneTransform, lean, null);
    }

    static HitRig raycastWithRig(HitRig hitRig, SupportedPose pose, float bodyYaw,
                                         Vec3 origin, Vec3 start, Vec3 end, double inflate,
                                         boolean recordProbe, boolean legacyProneTransform,
                                         @Nullable Gd656PeekCompat.Lean lean,
                                         @Nullable AABB guard) {
        if (guard != null && guard.contains(start)) {
            // 原版 AABB.clip 对起点在盒内的线段返回空（只接受从外部进入的 0<t<=1）。
            // 形状求交没有这个语义，必须先在同一个世界空间订阅盒上补齐守卫。
            return null;
        }
        Scratch scratch = SCRATCH.get();
        double[] startLocal = scratch.start;
        double[] endLocal = scratch.end;
        double[] offset = scratch.offset;
        Vec3 adjustedOrigin = shapeOrigin(origin, pose, bodyYaw, lean, offset);
        double yaw = Math.toRadians(180.0 - bodyYaw);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        toLocalWithPeek(start.x - adjustedOrigin.x, start.y - adjustedOrigin.y,
                start.z - adjustedOrigin.z, legacyProneTransform, cos, sin, bodyYaw, lean, startLocal);
        toLocalWithPeek(end.x - adjustedOrigin.x, end.y - adjustedOrigin.y,
                end.z - adjustedOrigin.z, legacyProneTransform, cos, sin, bodyYaw, lean, endLocal);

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
     * 把实体原点搬到可见模型的原点：渲染链在姿态之后有一个 {@code translate(0, 0.01, 0)}，
     * 蹲伏还由原版 {@code PlayerRenderer.getRenderOffset} 在渲染前下移 0.125。
     * 后者在 GD 整体侧倾之外，前者在侧倾之内，所以只能把 {@code +0.01} 按探头矩阵旋转。
     */
    static Vec3 shapeOrigin(Vec3 origin, SupportedPose pose, float bodyYaw,
                            @Nullable Gd656PeekCompat.Lean lean, double[] offset) {
        // 原版蹲伏偏移由 EntityRenderDispatcher 在 RenderPlayerEvent 之前直接平移到世界 Y；
        // 模型的 +0.01 则在 setupRotations 之后，并位于 GD 整体侧倾矩阵之内。两者顺序不能合并。
        double worldY = pose == SupportedPose.CROUCHING ? -0.125 : 0.0;
        if (lean == null) {
            return new Vec3(origin.x, origin.y + worldY + 0.01, origin.z);
        }
        Gd656PeekCompat.forwardLeanVector(0.0, 0.01, 0.0, bodyYaw, lean.angleDegrees(), offset);
        return new Vec3(origin.x + offset[0], origin.y + worldY + offset[1],
                origin.z + offset[2]);
    }

    /** Maps a hit fraction on the original world-space segment to its world hit position. */
    public static Vec3 worldHit(Vec3 start, Vec3 end, double fraction) {
        return new Vec3(
                start.x + (end.x - start.x) * fraction,
                start.y + (end.y - start.y) * fraction,
                start.z + (end.z - start.z) * fraction);
    }

    /** Cached immutable-pose shape shared by the supported projectile adapters. */
    public static synchronized HitRig cachedRig() {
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
        return player.onGround()
                && Math.abs(player.getBbHeight() - 1.8D) < 0.01D
                && player.getPose() == Pose.STANDING;
    }

    private static boolean matchesCrouching(Player player) {
        return player.onGround()
                && Math.abs(player.getBbHeight() - 1.5D) < 0.01D
                && player.getPose() == Pose.CROUCHING;
    }

    /** 与客户端 {@code AnimationRegister.isFastGroundMovement} 同一门槛。 */
    private static boolean isFastGroundMovement(Player player) {
        return player.getDeltaMovement().horizontalDistanceSqr() > 0.04D;
    }

    private static void resetProbe() {
        HitShapeProbe.lastCandidateCount = 0;
        HitShapeProbe.lastPart = null;
        HitShapeProbe.lastProne = false;
        HitShapeProbe.lastHit = false;
    }

    /**
     * 姿态不受支持（骑乘、真实游泳、鞘翅、空中、未知模型等）时仍沿用原版膨胀 AABB；若 GD656Peek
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
