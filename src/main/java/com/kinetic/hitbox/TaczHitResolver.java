package com.kinetic.hitbox;

import com.tacz.guns.config.common.AmmoConfig;
import com.tacz.guns.config.common.OtherConfig;
import com.tacz.guns.config.util.HeadShotAABBConfigRead;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.EntityUtil;
import com.tacz.guns.util.HitboxHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** TaCZ 专用：把同一历史样本的位置、姿态、命中点和分区绑定在一次求交里。 */
public final class TaczHitResolver {
    private static final int MAX_CANDIDATES_PER_SHOT = 96;
    private static final double MAX_HISTORY_MARGIN = 16.0;

    private enum QueryMode {
        SINGLE,
        MULTI
    }

    private record SampleFrame(HitPoseSample sample, Vec3 origin, AABB guard) {
    }

    private record Evaluation(boolean available, Hit hit) {
        private static final Evaluation UNAVAILABLE = new Evaluation(false, null);
    }

    private record Hit(Entity target, EntityKineticBullet.EntityResult result, double distanceSq) {
    }

    private TaczHitResolver() {
    }

    public static Object single(Projectile projectile, Vec3 start, Vec3 end, Object originalObject) {
        EntityKineticBullet.EntityResult original = (EntityKineticBullet.EntityResult) originalObject;
        Entity owner = projectile.getOwner();
        Entity originalEntity = original == null ? null : original.getEntity();
        // GD656Peek 0.1.1 在 TaCZ 的 getHitResult HEAD 直接返回玩家命中，绕过了 TaCZ 的
        // 伤害忽略/队伍过滤；进入 KINETIC 复核前按单目标谓词丢掉这类原结果。
        boolean originalPlayerFiltered = false;
        if (originalEntity instanceof Player originalPlayer
                && !canHit(owner, originalPlayer, QueryMode.SINGLE)) {
            original = null;
            originalEntity = null;
            originalPlayerFiltered = true;
        }
        double originalDistance = original == null ? Double.POSITIVE_INFINITY
                : start.distanceToSqr(original.getHitPos());
        Map<Player, Evaluation> evaluations = new HashMap<>();
        Evaluation originalEvaluation = originalEntity instanceof Player player
                ? evaluate(player, owner, start, end, evaluations) : null;
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastBranch = original == null ? "orig-null" : "orig-hit";
        }

        List<Player> candidates = candidates(projectile, owner, QueryMode.SINGLE);
        if (candidates == null) {
            return original;
        }
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastCandidateCount += candidates.size();
        }
        Hit best = null;
        for (Player candidate : candidates) {
            Hit hit = evaluate(candidate, owner, start, end, evaluations).hit();
            if (hit != null && (best == null || hit.distanceSq() < best.distanceSq())) {
                best = hit;
            }
        }

        if (originalEvaluation != null) {
            if (!originalEvaluation.available()) {
                if (HitShapeProbe.enabled) {
                    HitShapeProbe.lastBranch += "/fallback";
                }
                // 样本缺失时原结果保留；只有另一名玩家有可用且更近的模型命中才替换。
                if (best == null || originalDistance <= best.distanceSq()) {
                    return original;
                }
                return best.result();
            }
            if (originalEvaluation.hit() == null) {
                if (HitShapeProbe.enabled) {
                    HitShapeProbe.lastBranch += "/veto";
                }
                // 原玩家被模型明确否决：删除它，但同一线段后方最近的真实目标仍须保留。
                Hit nonPlayer = nearestNonPlayer(projectile, owner, start, end);
                if (nonPlayer != null && (best == null || nonPlayer.distanceSq() < best.distanceSq())) {
                    best = nonPlayer;
                }
                return best == null ? null : best.result();
            }
            if (HitShapeProbe.enabled) {
                HitShapeProbe.lastBranch += "/keep";
            }
            if (best == null || originalEvaluation.hit().distanceSq() < best.distanceSq()) {
                best = originalEvaluation.hit();
            }
            // 原玩家是 TaCZ 的最近 AABB 命中，所以非玩家不可能比 originalDistance 更近。
            // 模型把玩家命中推远之后，必须补查原 AABB 之外的最近非玩家，否则会跨过它继续命中玩家。
            if (best.distanceSq() > originalDistance) {
                Hit nonPlayer = nearestNonPlayer(projectile, owner, start, end);
                if (nonPlayer != null && nonPlayer.distanceSq() < best.distanceSq()) {
                    best = nonPlayer;
                }
            }
            return best.result();
        }

        if (originalPlayerFiltered) {
            // 原结果是绕过过滤的玩家命中。丢掉它之后，按 TaCZ 会看到的单目标候选重新选最近：
            // 其余玩家用模型形状，非玩家用同一固定 AABB。
            Hit nonPlayer = nearestNonPlayer(projectile, owner, start, end);
            if (nonPlayer != null && (best == null || nonPlayer.distanceSq() < best.distanceSq())) {
                best = nonPlayer;
            }
            return best == null ? null : best.result();
        }

        if (best != null && (original == null || best.distanceSq() < originalDistance)) {
            return best.result();
        }
        if (HitShapeProbe.enabled && original == null) {
            HitShapeProbe.lastBranch += "/add-none";
        }
        return original;
    }

    /**
     * 复刻 TaCZ 单目标路径对非玩家的候选盒、过滤和固定 AABB 窄相，用于原玩家目标被
     * 形状否决后继续寻找同一线段后方的目标。
     */
    private static Hit nearestNonPlayer(Projectile projectile, Entity owner, Vec3 start, Vec3 end) {
        AABB box = projectile.getBoundingBox()
                .expandTowards(projectile.getDeltaMovement()).inflate(1.0);
        Hit best = null;
        for (Entity candidate : projectile.level().getEntities(projectile, box,
                entity -> entity != null && entity.isPickable() && !entity.isSpectator())) {
            if (candidate instanceof Player || !canHit(owner, candidate, QueryMode.SINGLE)) {
                continue;
            }
            var hitPos = HitboxHelper.getFixedBoundingBox(candidate, owner).clip(start, end);
            if (hitPos.isEmpty()) {
                continue;
            }
            Vec3 point = hitPos.get();
            double distanceSq = start.distanceToSqr(point);
            if (best == null || distanceSq < best.distanceSq()) {
                Vec3 relative = point.subtract(candidate.position());
                boolean headshot = isHeadshot(candidate, relative);
                best = new Hit(candidate, new EntityKineticBullet.EntityResult(candidate, point, headshot),
                        distanceSq);
            }
        }
        return best;
    }

    public static List<EntityKineticBullet.EntityResult> multi(
            Projectile projectile, Vec3 start, Vec3 end,
            List<EntityKineticBullet.EntityResult> original) {
        Entity owner = projectile.getOwner();
        // 先清掉 GD656Peek 在 TaCZ 过滤前塞入的非法玩家结果；无论候选预算是否超限，
        // 都不能让这些结果在“整发回退原结果”时重新漏回调用方。
        List<EntityKineticBullet.EntityResult> allowed = dropDisallowedPlayers(owner, original,
                QueryMode.MULTI);
        List<Player> candidates = candidates(projectile, owner, QueryMode.MULTI);
        if (candidates == null) {
            return allowed;
        }
        Map<Player, Evaluation> evaluations = new HashMap<>();
        Set<Entity> present = new HashSet<>();
        List<EntityKineticBullet.EntityResult> work = new ArrayList<>(allowed.size() + 4);
        boolean changed = allowed != original;

        for (var result : allowed) {
            Entity entity = result.getEntity();
            present.add(entity);
            if (!(entity instanceof Player player)) {
                work.add(result);
                continue;
            }
            Evaluation evaluation = evaluate(player, owner, start, end, evaluations);
            if (!evaluation.available()) {
                work.add(result);
                continue;
            }
            if (evaluation.hit() == null) {
                changed = true;
                continue;
            }
            work.add(evaluation.hit().result());
            changed = true;
        }

        for (Player candidate : candidates) {
            if (present.contains(candidate)) {
                continue;
            }
            Hit hit = evaluate(candidate, owner, start, end, evaluations).hit();
            // TaCZ 的 findEntitiesOnPath 只在 getHitResult 成功后再检查 isAlive()。
            if (hit != null && candidate.isAlive()) {
                work.add(hit.result());
                changed = true;
            }
        }
        if (!changed) {
            return original;
        }
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastBranch = "multi/kept=" + work.size() + "/total=" + work.size();
        }
        if (work.size() > 1) {
            Map<EntityKineticBullet.EntityResult, Double> distances = new IdentityHashMap<>();
            for (var result : work) {
                distances.put(result, start.distanceToSqr(result.getHitPos()));
            }
            work.sort((a, b) -> Double.compare(distances.get(a), distances.get(b)));
        }
        return work;
    }

    /**
     * 移除 GD656Peek 提前返回、绕过 TaCZ 过滤的玩家结果。没有这类结果时直接返回原表，
     * 保持正常 TaCZ 路径的零分配与原有列表身份。
     */
    private static List<EntityKineticBullet.EntityResult> dropDisallowedPlayers(
            Entity owner, List<EntityKineticBullet.EntityResult> original, QueryMode mode) {
        int first = -1;
        for (int i = 0; i < original.size(); i++) {
            Entity entity = original.get(i).getEntity();
            if (entity instanceof Player player && !canHit(owner, player, mode)) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return original;
        }
        List<EntityKineticBullet.EntityResult> kept = new ArrayList<>(original.size());
        kept.addAll(original.subList(0, first));
        for (int i = first; i < original.size(); i++) {
            EntityKineticBullet.EntityResult result = original.get(i);
            Entity entity = result.getEntity();
            if (entity instanceof Player player && !canHit(owner, player, mode)) {
                continue;
            }
            kept.add(result);
        }
        return kept;
    }

    private static Evaluation evaluate(Player player, Entity owner, Vec3 start, Vec3 end,
                                       Map<Player, Evaluation> cache) {
        Evaluation cached = cache.get(player);
        if (cached != null) {
            return cached;
        }
        SampleFrame frame = frame(player, owner);
        if (frame == null) {
            cache.put(player, Evaluation.UNAVAILABLE);
            return Evaluation.UNAVAILABLE;
        }
        // 动画/资源求值失败与“模型确实没被射线打中”必须分开：前者整发回退原 AABB，
        // 后者才允许否决 TaCZ 原命中。否则缺少某种枪械动画会把合法命中删掉。
        if (HitPoseFactory.rigFor(player, frame.sample()) == null) {
            cache.put(player, Evaluation.UNAVAILABLE);
            return Evaluation.UNAVAILABLE;
        }
        HitRig rig = ProjectilePlayerHitQuery.raycastSample(player, frame.sample(), frame.origin(),
                start, end, 0.0, false, frame.guard());
        Hit hit = null;
        if (rig != null) {
            Vec3 point = ProjectilePlayerHitQuery.worldHit(start, end, rig.hitFraction());
            hit = new Hit(player, new EntityKineticBullet.EntityResult(player, point,
                    rig.hitPart() == HitPart.HEAD), start.distanceToSqr(point));
        }
        Evaluation result = new Evaluation(true, hit);
        cache.put(player, result);
        return result;
    }

    /**
     * 选择姿态样本。延迟修正开启且双方都是 ServerPlayer 时优先用同一 ping 的 KINETIC
     * 自己的历史样本，并施加 TaCZ 同样的 ServerHitboxOffset 位移。这里不读取 TaCZ 的
     * 私有 AABB/速度历史，也不做任何一致性对账；历史不存在或样本姿态不受支持但当前
     * 玩家姿态受支持时，直接使用当前样本。动作分类和动画形状优先，不能因历史细节把
     * 整发子弹退回原版 AABB。
     */
    private static SampleFrame frame(Player player, Entity owner) {
        if (player.isPassenger()) {
            return null;
        }
        boolean latency = OtherConfig.SERVER_HITBOX_LATENCY_FIX.get();
        if (latency && player instanceof ServerPlayer serverTarget
                && owner instanceof ServerPlayer serverOwner) {
            int ping = Mth.floor(serverOwner.latency / 1000.0 * 20.0 + 0.5);
            HitPoseSample historical = PlayerPoseHistory.at(serverTarget, ping);
            if (historical != null
                    && historical.pose() != ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                return withOffsetAndGuard(player, historical);
            }
            // 历史样本缺失或对应的是死亡/游泳等不支持时刻：重生后的当前玩家可能已经
            // 活着且正在趴下，优先用当前姿态，而不是退化为原版方块。
            return liveFallback(player);
        }
        return liveFrame(player);
    }

    /** 延迟修正关闭或非双 ServerPlayer：用当前姿态，沿用 ServerHitboxOffset 位移和样本自身 AABB 守卫。 */
    private static SampleFrame liveFrame(Player player) {
        HitPoseSample sample = PlayerPoseHistory.live(player);
        if (sample == null
                || sample.pose() == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            return null;
        }
        return withOffsetAndGuard(player, sample);
    }

    /**
     * 延迟修正开启，但历史样本缺失或已是死亡/不支持姿态：用当前姿态，不叠加历史速度
     * 位移，并用当前 AABB 做守卫。重生传送后的第一帧速度差没有意义。
     */
    private static SampleFrame liveFallback(Player player) {
        HitPoseSample sample = PlayerPoseHistory.live(player);
        if (sample == null
                || sample.pose() == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            return null;
        }
        return new SampleFrame(sample, sample.position(), sample.boundingBox());
    }

    /**
     * 历史样本或实时样本：施加 TaCZ 的 ServerHitboxOffset 位移，并用该样本自己的
     * AABB 做起点守卫。守卫不再读取 TaCZ 的私有历史，因此重生/换维度后不会拿到
     * 上一个实体生命周期的固定盒。
     */
    private static SampleFrame withOffsetAndGuard(Player player, HitPoseSample sample) {
        Vec3 origin = sample.position();
        if (player instanceof ServerPlayer) {
            double offset = OtherConfig.SERVER_HITBOX_OFFSET.get() - 5.0;
            origin = origin.add(sample.velocity().scale(offset));
        }
        AABB guard = sample.boundingBox() != null
                ? sample.boundingBox() : player.getBoundingBox();
        return new SampleFrame(sample, origin, guard);
    }

    private static boolean isHeadshot(Entity candidate, Vec3 relative) {
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(candidate.getType());
        AABB configured = id == null ? null : HeadShotAABBConfigRead.getAABB(id);
        if (configured != null) {
            return configured.contains(relative);
        }
        float eyeHeight = candidate.getEyeHeight();
        return relative.y > eyeHeight - 0.25 && relative.y < eyeHeight + 0.25;
    }

    /** 当前扫掠 + 模型外伸 + 有界历史位移；收集不全时整发回退。 */
    private static List<Player> candidates(Projectile projectile, Entity owner, QueryMode mode) {
        int ping = owner instanceof ServerPlayer serverOwner && OtherConfig.SERVER_HITBOX_LATENCY_FIX.get()
                ? Math.max(0, Mth.floor(serverOwner.latency / 1000.0 * 20.0 + 0.5)) : 0;
        double margin = 2.0 + Math.min(MAX_HISTORY_MARGIN, ping * 0.8);
        AABB box = projectile.getBoundingBox().expandTowards(projectile.getDeltaMovement()).inflate(margin);
        List<Player> players = projectile.level().getEntitiesOfClass(Player.class, box,
                entity -> canHit(owner, entity, mode));
        return players.size() > MAX_CANDIDATES_PER_SHOT ? null : players;
    }

    /**
     * 与 TaCZ EntityUtil 的 PROJECTILE_TARGETS / getHitResult 过滤保持一致。
     * 单目标 findEntityOnPath 跳过同载具乘客；多目标 findEntitiesOnPath 只跳过
     * {@code owner.getVehicle()} 本身，其他乘客仍可命中（TaCZ 1.2.0-hotfix 字节码）。
     */
    private static boolean canHit(Entity owner, Entity candidate, QueryMode mode) {
        if (!candidate.isPickable() || candidate.isSpectator()) {
            return false;
        }
        // 多目标的 findEntitiesOnPath 只在 getHitResult 之后检查 isAlive；把它并入
        // 候选过滤不改变正常结果，同时挡住 GD656Peek 注入的死亡玩家结果。
        if (mode == QueryMode.MULTI && !candidate.isAlive()) {
            return false;
        }
        if (owner == candidate) {
            return false;
        }
        if (mode == QueryMode.SINGLE) {
            if (owner != null && candidate.isPassengerOfSameVehicle(owner)) {
                return false;
            }
        } else if (owner != null && candidate.equals(owner.getVehicle())) {
            return false;
        }
        if (EntityUtil.isBulletDamageIgnored(candidate)) {
            return false;
        }
        if (AmmoConfig.IGNORE_TEAM_FRIENDLY_FIRE.get() && owner != null) {
            Team team = owner.getTeam();
            if (team != null && team.isAlliedTo(candidate.getTeam()) && !team.isAllowFriendlyFire()) {
                return false;
            }
        }
        return true;
    }
}
