package com.kinetic.hitbox;

import com.tacz.guns.config.common.AmmoConfig;
import com.tacz.guns.config.common.OtherConfig;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.EntityUtil;
import com.tacz.guns.util.HitboxHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;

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

    private record SampleFrame(HitPoseSample sample, Vec3 origin) {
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
        boolean originalWasPlayer = originalEntity instanceof Player;
        // GD656Peek 0.1.1 在 TaCZ 的 getHitResult HEAD 直接返回玩家命中，绕过了 TaCZ 的
        // 伤害忽略/队伍过滤；进入 KINETIC 复核前按同一谓词丢掉这类原结果。
        if (originalEntity instanceof Player originalPlayer && !canHit(owner, originalPlayer)) {
            original = null;
            originalEntity = null;
        }
        double originalDistance = original == null ? Double.POSITIVE_INFINITY
                : start.distanceToSqr(original.getHitPos());
        Map<Player, Evaluation> evaluations = new HashMap<>();
        Evaluation originalEvaluation = originalEntity instanceof Player player
                ? evaluate(player, owner, start, end, evaluations) : null;
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastBranch = original == null ? "orig-null" : "orig-hit";
        }

        List<Player> candidates = candidates(projectile, owner);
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

        // 原玩家目标被模型否决（或被过滤掉）后，同一线段后方的非玩家目标不能一起丢失：
        // TaCZ 的 single 只返回最近的一个结果，这里按它同样的候选盒/过滤/AABB 窄相补查。
        boolean originalPlayerInvalidated = false;

        // 原目标可能因历史位置而不在当前候选粗盒里；它也必须参与同一套样本判定。
        if (originalEvaluation != null) {
            if (!originalEvaluation.available()) {
                if (HitShapeProbe.enabled) {
                    HitShapeProbe.lastBranch += "/fallback";
                }
                // 样本缺失时该玩家保持原结果，不得被中性形状否决，也不能挡住更近的有效目标。
                if (best == null || originalDistance <= best.distanceSq()) {
                    return original;
                }
                return best.result();
            }
            if (originalEvaluation.hit() == null) {
                originalPlayerInvalidated = true;
                if (HitShapeProbe.enabled) {
                    HitShapeProbe.lastBranch += "/veto";
                }
                // 模型明确未命中：不是直接丢掉整发，而是允许下一个真实目标。
            } else {
                if (HitShapeProbe.enabled) {
                    HitShapeProbe.lastBranch += "/keep";
                }
                if (best == null || originalEvaluation.hit().distanceSq() < best.distanceSq()) {
                    best = originalEvaluation.hit();
                }
            }
        } else if (originalWasPlayer && original == null) {
            originalPlayerInvalidated = true;
        }

        if (originalPlayerInvalidated) {
            Hit nonPlayer = nearestNonPlayer(projectile, owner, start, end);
            if (nonPlayer != null && (best == null || nonPlayer.distanceSq() < best.distanceSq())) {
                best = nonPlayer;
            }
        }

        if (best == null) {
            if (originalPlayerInvalidated) {
                return null;
            }
            if (HitShapeProbe.enabled && original == null) {
                HitShapeProbe.lastBranch += "/add-none";
            }
            return original;
        }
        if (HitShapeProbe.enabled && original == null) {
            HitShapeProbe.lastBranch += "/add-hit";
        }
        if (originalPlayerInvalidated || originalEntity instanceof Player
                || best.distanceSq() < originalDistance) {
            return best.result();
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
            if (candidate instanceof Player || !canHit(owner, candidate)) {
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
                float eyeHeight = candidate.getEyeHeight();
                boolean headshot = relative.y > eyeHeight - 0.25 && relative.y < eyeHeight + 0.25;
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
        List<EntityKineticBullet.EntityResult> allowed = dropDisallowedPlayers(owner, original);
        List<Player> candidates = candidates(projectile, owner);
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
            if (hit != null) {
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
            Entity owner, List<EntityKineticBullet.EntityResult> original) {
        int first = -1;
        for (int i = 0; i < original.size(); i++) {
            Entity entity = original.get(i).getEntity();
            if (entity instanceof Player player && !canHit(owner, player)) {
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
            if (entity instanceof Player player && !canHit(owner, player)) {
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
                start, end, 0.0, false);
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

    /** 选择 TaCZ 同一 ping 样本，并施加同样的 ServerHitboxOffset 位移。 */
    private static SampleFrame frame(Player player, Entity owner) {
        if (player.isPassenger()) {
            return null;
        }
        boolean latency = OtherConfig.SERVER_HITBOX_LATENCY_FIX.get();
        HitPoseSample sample;
        if (latency && player instanceof ServerPlayer serverTarget && owner instanceof ServerPlayer serverOwner) {
            int ping = Mth.floor(serverOwner.latency / 1000.0 * 20.0 + 0.5);
            sample = PlayerPoseHistory.at(serverTarget, ping);
            if (sample == null) {
                return null;
            }
            Vec3 expectedVelocity = HitboxHelper.getVelocity(serverTarget, ping);
            AABB expectedBox = HitboxHelper.getBoundingBox(serverTarget, ping);
            if (!same(sample.velocity(), expectedVelocity)
                    || Math.abs(expectedBox.minY - sample.position().y) > 1.0e-6
                    || Math.abs((expectedBox.minX + expectedBox.maxX) * 0.5 - sample.position().x) > 1.0e-6
                    || Math.abs((expectedBox.minZ + expectedBox.maxZ) * 0.5 - sample.position().z) > 1.0e-6) {
                return null;
            }
        } else {
            sample = PlayerPoseHistory.live(player);
            if (sample == null) {
                return null;
            }
        }
        if (sample.pose() == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            return null;
        }
        Vec3 origin = sample.position();
        if (player instanceof ServerPlayer) {
            double offset = OtherConfig.SERVER_HITBOX_OFFSET.get() - 5.0;
            origin = origin.add(sample.velocity().scale(offset));
        }
        return new SampleFrame(sample, origin);
    }

    private static boolean same(Vec3 a, Vec3 b) {
        return Math.abs(a.x - b.x) <= 1.0e-6 && Math.abs(a.y - b.y) <= 1.0e-6
                && Math.abs(a.z - b.z) <= 1.0e-6;
    }

    /** 当前扫掠 + 模型外伸 + 有界历史位移；收集不全时整发回退。 */
    private static List<Player> candidates(Projectile projectile, Entity owner) {
        int ping = owner instanceof ServerPlayer serverOwner && OtherConfig.SERVER_HITBOX_LATENCY_FIX.get()
                ? Math.max(0, Mth.floor(serverOwner.latency / 1000.0 * 20.0 + 0.5)) : 0;
        double margin = 2.0 + Math.min(MAX_HISTORY_MARGIN, ping * 0.8);
        AABB box = projectile.getBoundingBox().expandTowards(projectile.getDeltaMovement()).inflate(margin);
        List<Player> players = projectile.level().getEntitiesOfClass(Player.class, box,
                entity -> canHit(owner, entity));
        return players.size() > MAX_CANDIDATES_PER_SHOT ? null : players;
    }

    /** 与 TaCZ EntityUtil 的 PROJECTILE_TARGETS / getHitResult 过滤保持一致。 */
    private static boolean canHit(Entity owner, Entity candidate) {
        if (!candidate.isPickable() || candidate.isSpectator() || !candidate.isAlive()) {
            return false;
        }
        if (owner == candidate || (owner != null && candidate.isPassengerOfSameVehicle(owner))) {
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
