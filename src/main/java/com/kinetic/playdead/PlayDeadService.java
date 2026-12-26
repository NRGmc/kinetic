package com.kinetic.playdead;

import com.kinetic.Kinetic;
import com.kinetic.capability.PlayDeadCapability;
import com.kinetic.capability.PlayDeadCapabilityProvider;
import com.kinetic.hitbox.HitBonePose;
import com.kinetic.hitbox.HitPoseFactory;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.PlayDeadHitRigProvider;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import com.kinetic.hitbox.RagdollHitRig;
import com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose;
import com.kinetic.model.catalog.builtin.BuiltinModelIndex;
import com.kinetic.network.NetworkHandler;
import com.kinetic.proto.network.EntityRef;
import com.kinetic.proto.network.PlayDeadFrame;
import com.kinetic.proto.network.PlayDeadPhase;
import com.kinetic.proto.network.PlayDeadState;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 服务端权威的装死状态机、物理会话与同步。
 *
 * <p>权限只保存在 {@link PlayDeadCapability} 的可序列化字段；当前阶段与冷却不持久化。
 * 所有切换入口（热键、命令撤销、死亡、登出、维度切换）都收敛到这里。
 */
@Mod.EventBusSubscriber
public final class PlayDeadService {
    public static final int ENTER_COOLDOWN_TICKS = 20;
    public static final int EXIT_COOLDOWN_TICKS = 10;
    public static final int RECOVERY_TICKS = 12;
    private static final int HISTORY_TICKS = 60;
    private static final int MAX_HISTORY = 96;
    private static final float SETTLE_LINEAR = 0.15f;
    private static final float SETTLE_ANGULAR = 0.7f;
    private static final int SETTLE_QUIET_TICKS = 15;
    private static final float PHYSICS_STEP = 1f / 20f;
    /** 同时活跃的装死会话上限；每个会话都需要一个服务端 Jolt 世界。 */
    public static final int MAX_SESSIONS = 8;
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final Map<UUID, ArrayDeque<Snapshot>> HISTORY = new HashMap<>();

    private PlayDeadService() {
    }

    public static void install() {
        PlayDeadHitRigProvider.install(PlayDeadService::rigAt);
    }

    private static final class Snapshot {
        final long tick;
        final RagdollHitRig rig;

        private Snapshot(long tick, RagdollHitRig rig) {
            this.tick = tick;
            this.rig = rig;
        }
    }

    private static final class Session {
        final UUID playerId;
        final PlayDeadSimulation simulation;
        final float[] capturedGlobal;
        final float[] capturedLocal;
        final float[] restPositions;
        final float[] localPositions;
        final float[] localRotations;
        final float yaw;
        final float pitch;
        int quietTicks;
        boolean settled;
        boolean frameDirty;
        double sentX;
        double sentY;
        double sentZ;
        int recoveryElapsed;
        float[] recoveryStartPositions;
        float[] recoveryStartRotations;
        private Snapshot lastSnapshot;

        private Session(UUID playerId, PlayDeadSimulation simulation,
                        float[] capturedGlobal, float[] capturedLocal,
                        float[] restPositions, float yaw, float pitch) {
            this.playerId = playerId;
            this.simulation = simulation;
            this.capturedGlobal = capturedGlobal;
            this.capturedLocal = capturedLocal;
            this.restPositions = restPositions;
            this.localPositions = simulation.positions();
            this.localRotations = simulation.rotations();
            this.yaw = yaw;
            this.pitch = pitch;
            this.sentX = Double.NaN;
        }
    }

    // ------------------------------------------------------------ public queries

    public static boolean isAllowed(Player player) {
        return player.getCapability(PlayDeadCapabilityProvider.PLAY_DEAD_CAP).resolve()
                .map(PlayDeadCapability::isAllowed).orElse(false);
    }

    public static PlayDeadCapability.Phase phase(Player player) {
        return player.getCapability(PlayDeadCapabilityProvider.PLAY_DEAD_CAP).resolve()
                .map(PlayDeadCapability::phase).orElse(PlayDeadCapability.Phase.ALIVE);
    }

    public static boolean isLocked(Player player) {
        return phase(player) != PlayDeadCapability.Phase.ALIVE;
    }

    public static boolean isRagdoll(Player player) {
        return phase(player) == PlayDeadCapability.Phase.RAGDOLL;
    }

    public static float lockedYaw(Player player) {
        if (player instanceof ServerPlayer serverPlayer) {
            var session = SESSIONS.get(serverPlayer.getUUID());
            if (session != null) {
                return session.yaw;
            }
        }
        return player.getYRot();
    }

    public static float lockedPitch(Player player) {
        if (player instanceof ServerPlayer serverPlayer) {
            var session = SESSIONS.get(serverPlayer.getUUID());
            if (session != null) {
                return session.pitch;
            }
        }
        return player.getXRot();
    }

    /** 由命中层调用：按采样 tick 返回服务端刚体直接写出的命中形状。 */
    @Nullable
    public static HitRig rigAt(Player player, long tick) {
        ArrayDeque<Snapshot> deque = HISTORY.get(player.getUUID());
        if (deque == null) {
            return null;
        }
        for (Snapshot snapshot : deque) {
            if (snapshot.tick == tick) {
                return snapshot.rig.rig();
            }
        }
        // 布娃娃睡着后不再生成新帧，但玩家仍是 PLAY_DEAD。实时查询与之后的延迟样本
        // 必须继续使用最后一个权威姿态，不能因为“本 tick 没物理变化”回退站立 AABB。
        Session session = SESSIONS.get(player.getUUID());
        if (session != null && session.lastSnapshot != null
                && tick >= session.lastSnapshot.tick) {
            return session.lastSnapshot.rig.rig();
        }
        return null;
    }

    // ------------------------------------------------------------ permission/command

    /** @return capability 存在且已处理（即使值未变化） */
    public static boolean setAllowed(Player player, boolean allowed) {
        var cap = player.getCapability(PlayDeadCapabilityProvider.PLAY_DEAD_CAP).resolve().orElse(null);
        if (cap == null) {
            return false;
        }
        cap.setAllowed(allowed);
        if (!allowed && player instanceof ServerPlayer serverPlayer) {
            forceRecovery(serverPlayer, true);
        }
        return true;
    }

    private static void notifyPlayer(ServerPlayer player, String translationKey) {
        if (player.connection != null) {
            player.sendSystemMessage(Component.translatable(translationKey));
        }
    }

    private static PlayDeadCapability capability(Player player) {
        return player.getCapability(PlayDeadCapabilityProvider.PLAY_DEAD_CAP).resolve().orElse(null);
    }

    // ------------------------------------------------------------ request entry

    /** 客户端返回的是绝对意图：进入或退出，而不是盲目的 toggle。 */
    public static void request(ServerPlayer player, boolean enter) {
        requestAt(player, enter, player.level().getGameTime());
    }

    /** 确定性自检/离线驱动入口；网络请求仍统一走 {@link #request(ServerPlayer, boolean)}。 */
    public static void requestAt(ServerPlayer player, boolean enter, long now) {
        var cap = capability(player);
        if (cap == null) {
            return;
        }
        if (enter) {
            requestEnter(player, cap, now);
        } else {
            requestExit(player, cap, now);
        }
    }

    private static void requestEnter(ServerPlayer player, PlayDeadCapability cap, long now) {
        if (cap.phase() != PlayDeadCapability.Phase.ALIVE) {
            syncTo(player, player);
            return;
        }
        if (!cap.isAllowed()) {
            notifyPlayer(player, "kinetic.playdead.not_allowed");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        if (now < cap.nextToggleTick()) {
            notifyPlayer(player, "kinetic.playdead.cooldown");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        if (!eligible(player)) {
            notifyPlayer(player, "kinetic.playdead.cannot_here");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        if (!PlayDeadEngine.available()) {
            notifyPlayer(player, "kinetic.playdead.unavailable");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        if (SESSIONS.size() >= MAX_SESSIONS) {
            notifyPlayer(player, "kinetic.playdead.too_many");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }

        var sample = HitPoseFactory.live(player);
        if (sample.pose() == SupportedPose.UNSUPPORTED || sample.pose() == SupportedPose.PLAY_DEAD) {
            notifyPlayer(player, "kinetic.playdead.cannot_here");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        HitBonePose bonePose = HitPoseFactory.captureBonePose(sample);
        PlayDeadBodyPose body = PlayDeadBodyPose.capture(bonePose);
        if (body == null) {
            notifyPlayer(player, "kinetic.playdead.cannot_here");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        PlayDeadSimulation simulation = PlayDeadEngine.create(
                body.anchorsX, body.anchorsY, body.anchorsZ,
                body.positions, body.rotations);
        if (simulation == null) {
            notifyPlayer(player, "kinetic.playdead.unavailable");
            sendState(player, player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        var session = new Session(player.getUUID(), simulation,
                body.rotations.clone(), body.localRotations.clone(),
                body.restPositions.clone(), player.getYRot(), player.getXRot());
        SESSIONS.put(player.getUUID(), session);
        cap.setPhase(PlayDeadCapability.Phase.RAGDOLL);
        cap.setNextToggleTick(now + ENTER_COOLDOWN_TICKS);
        player.stopUsingItem();
        player.setSprinting(false);
        player.setShiftKeyDown(false);
        player.setJumping(false);
        player.setDeltaMovement(Vec3.ZERO);
        snapshot(player, session, now);
        broadcastState(player, PlayDeadCapability.Phase.RAGDOLL);
        broadcastFrame(player, session, true);
    }

    private static void requestExit(ServerPlayer player, PlayDeadCapability cap, long now) {
        if (cap.phase() != PlayDeadCapability.Phase.RAGDOLL) {
            syncTo(player, player);
            return;
        }
        if (now < cap.nextToggleTick()) {
            notifyPlayer(player, "kinetic.playdead.cooldown");
            syncTo(player, player);
            return;
        }
        beginRecovery(player, cap, now);
    }

    private static void beginRecovery(ServerPlayer player, PlayDeadCapability cap, long now) {
        Session session = SESSIONS.get(player.getUUID());
        if (session == null) {
            cap.setPhase(PlayDeadCapability.Phase.ALIVE);
            return;
        }
        if (cap.phase() == PlayDeadCapability.Phase.RECOVERING) {
            return;
        }
        session.recoveryElapsed = 0;
        session.recoveryStartPositions = session.localPositions.clone();
        session.recoveryStartRotations = session.localRotations.clone();
        cap.setPhase(PlayDeadCapability.Phase.RECOVERING);
        // 冷却由服务端统一处理；撤销权限时强制起身也会走到这里。
        cap.setNextToggleTick(now + EXIT_COOLDOWN_TICKS);
        broadcastState(player, PlayDeadCapability.Phase.RECOVERING);
    }

    private static void forceRecovery(ServerPlayer player, boolean auto) {
        var cap = capability(player);
        if (cap == null) {
            return;
        }
        if (cap.phase() == PlayDeadCapability.Phase.RAGDOLL) {
            beginRecovery(player, cap, player.level().getGameTime());
        }
    }

    // ------------------------------------------------------------ server tick

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.START || event.player.level().isClientSide) {
            return;
        }
        if (!(event.player instanceof ServerPlayer player)) {
            return;
        }
        var cap = capability(player);
        if (cap == null || !cap.isActive()) {
            return;
        }
        Session session = SESSIONS.get(player.getUUID());
        if (session == null) {
            // 状态残留（异常日志/旧版本）不能卡住玩家或客户端输入。
            cap.setPhase(PlayDeadCapability.Phase.ALIVE);
            cap.setNextToggleTick(0L);
            broadcastState(player, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        long now = player.level().getGameTime();
        lockPlayer(player, session);
        if (cap.phase() == PlayDeadCapability.Phase.RAGDOLL) {
            tickRagdoll(player, session, now);
        } else if (cap.phase() == PlayDeadCapability.Phase.RECOVERING) {
            tickRecovery(player, cap, session, now);
        }
    }

    private static void tickRagdoll(ServerPlayer player, Session session, long now) {
        if (!session.settled) {
            // 服务端只需低频权威姿态；单步 20 Hz 相比 3×1/60 显著降低每 tick MSPT，
            // 装死是静态姿态，客户端按收到的帧渲染，不要求 60 Hz 物理。
            session.simulation.step(PHYSICS_STEP);
            session.simulation.read();
            if (session.simulation.allAsleep()
                    || (session.simulation.maxLinearSpeed() < SETTLE_LINEAR
                    && session.simulation.maxAngularSpeed() < SETTLE_ANGULAR)) {
                session.quietTicks++;
            } else {
                session.quietTicks = 0;
            }
            if (session.quietTicks >= SETTLE_QUIET_TICKS) {
                session.settled = true;
            }
            session.frameDirty = true;
        }
        boolean moved = !roughly(session.sentX, player.getX())
                || !roughly(session.sentY, player.getY())
                || !roughly(session.sentZ, player.getZ());
        if (moved) {
            session.frameDirty = true;
        }
        if (session.frameDirty) {
            snapshot(player, session, now);
            broadcastFrame(player, session, false);
            session.frameDirty = false;
        }
    }

    private static void tickRecovery(ServerPlayer player, PlayDeadCapability cap,
                                     Session session, long now) {
        session.recoveryElapsed++;
        float t = Math.min(1f, session.recoveryElapsed / (float) RECOVERY_TICKS);
        for (int i = 0; i < session.localPositions.length / 3; i++) {
            float delay = switch (i) {
                case 1 -> 0.08f;
                case 2 -> 0.22f;
                case 3, 6 -> 0.16f;
                case 4, 7 -> 0.25f;
                case 5, 8 -> 0.32f;
                default -> 0f;
            };
            float local = delay >= 1f ? 1f : Math.max(0f, (t - delay) / (1f - delay));
            local = local * local * (3f - 2f * local);
            int p = i * 3;
            session.localPositions[p] = lerp(session.recoveryStartPositions[p],
                    session.restPositions[p], local);
            session.localPositions[p + 1] = lerp(session.recoveryStartPositions[p + 1],
                    session.restPositions[p + 1], local);
            session.localPositions[p + 2] = lerp(session.recoveryStartPositions[p + 2],
                    session.restPositions[p + 2], local);
            int q = i * 4;
            slerpIdentity(session.recoveryStartRotations, q, local, session.localRotations, q);
        }
        snapshot(player, session, now);
        broadcastFrame(player, session, false);
        if (session.recoveryElapsed >= RECOVERY_TICKS) {
            finishRecovery(player, cap, session, now);
        }
    }

    private static void finishRecovery(ServerPlayer player, PlayDeadCapability cap,
                                       Session session, long now) {
        if (player.connection != null) {
            player.connection.teleport(player.getX(), player.getY(), player.getZ(),
                    session.yaw, session.pitch);
        }
        cap.setPhase(PlayDeadCapability.Phase.ALIVE);
        cap.setNextToggleTick(now + EXIT_COOLDOWN_TICKS);
        broadcastState(player, PlayDeadCapability.Phase.ALIVE);
        SESSIONS.remove(player.getUUID());
        try {
            session.simulation.close();
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.warn("[play dead] closing ragdoll simulation failed", failure);
        }
    }

    private static void lockPlayer(ServerPlayer player, Session session) {
        player.setYRot(session.yaw);
        player.setYHeadRot(session.yaw);
        player.yBodyRot = session.yaw;
        player.setXRot(session.pitch);
        player.setSprinting(false);
        player.setShiftKeyDown(false);
        player.setJumping(false);
    }

    // ------------------------------------------------------------ lifecycle

    @SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        var cap = capability(player);
        if (cap == null || !cap.isActive()) {
            return;
        }
        closeSession(player.getUUID());
        cap.setPhase(PlayDeadCapability.Phase.ALIVE);
        cap.setNextToggleTick(0L);
        HISTORY.remove(player.getUUID());
        broadcastState(player, PlayDeadCapability.Phase.ALIVE);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            var cap = capability(player);
            if (cap != null) {
                cap.setPhase(PlayDeadCapability.Phase.ALIVE);
                cap.setNextToggleTick(0L);
            }
            closeSession(player.getUUID());
            HISTORY.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            var cap = capability(player);
            if (cap != null) {
                cap.setPhase(PlayDeadCapability.Phase.ALIVE);
                cap.setNextToggleTick(0L);
            }
            closeSession(player.getUUID());
            HISTORY.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getTarget() instanceof ServerPlayer target
                && event.getEntity() instanceof ServerPlayer observer) {
            syncTo(observer, target);
        }
    }

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof ServerPlayer player) {
            syncTo(player, player);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        for (Session session : new ArrayList<>(SESSIONS.values())) {
            try {
                session.simulation.close();
            } catch (RuntimeException ignored) {
            }
        }
        SESSIONS.clear();
        HISTORY.clear();
    }

    @SubscribeEvent
    public static void onAttack(AttackEntityEvent event) {
        if (!event.getEntity().level().isClientSide && isLocked(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onInteract(PlayerInteractEvent event) {
        if (!event.getEntity().level().isClientSide && isLocked(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onUseItem(LivingEntityUseItemEvent.Start event) {
        if (event.getEntity() instanceof Player player
                && !player.level().isClientSide && isLocked(player)) {
            event.setCanceled(true);
        }
    }

    private static void closeSession(UUID playerId) {
        Session session = SESSIONS.remove(playerId);
        if (session != null) {
            try {
                session.simulation.close();
            } catch (RuntimeException failure) {
                Kinetic.LOGGER.warn("[play dead] closing ragdoll simulation failed", failure);
            }
        }
    }

    public static boolean eligible(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return false;
        }
        if (!serverPlayer.isAlive() || serverPlayer.isSpectator() || serverPlayer.isPassenger()
                || serverPlayer.isSleeping() || serverPlayer.isAutoSpinAttack()
                || serverPlayer.isFallFlying() || serverPlayer.isSwimming()
                || serverPlayer.onClimbable() || serverPlayer.getAbilities().flying
                || serverPlayer.gameMode.getGameModeForPlayer() == GameType.SPECTATOR
                || !serverPlayer.onGround()
                || !BuiltinModelIndex.isBuiltinPlayerModel(
                com.kinetic.hitbox.HitPoseFactory.modelFor(serverPlayer))) {
            return false;
        }
        var pose = ProjectilePlayerHitQuery.supportedPose(serverPlayer);
        return pose == SupportedPose.STANDING || pose == SupportedPose.CROUCHING
                || pose == SupportedPose.PRONE;
    }

    // ------------------------------------------------------------ snapshots/network

    private static void snapshot(ServerPlayer player, Session session, long tick) {
        RagdollHitRig rig = new RagdollHitRig();
        rig.write(session.localPositions, session.localRotations);
        var snapshot = new Snapshot(tick, rig);
        session.lastSnapshot = snapshot;
        var deque = HISTORY.computeIfAbsent(player.getUUID(), id -> new ArrayDeque<>());
        // 同一 tick 重复写（进入请求 + 玩家 tick）只保留最新一份。
        if (!deque.isEmpty() && deque.peekLast().tick == tick) {
            deque.pollLast();
        }
        deque.addLast(snapshot);
        while (deque.size() > MAX_HISTORY || (!deque.isEmpty() && deque.peekFirst().tick < tick - HISTORY_TICKS)) {
            deque.pollFirst();
        }
    }

    private static void syncTo(ServerPlayer observer, ServerPlayer target) {
        var phase = phase(target);
        if (phase == PlayDeadCapability.Phase.ALIVE) {
            sendState(observer, target, phase);
            return;
        }
        Session session = SESSIONS.get(target.getUUID());
        if (session == null) {
            // 没有物理会话就不能向观察者宣告装死，否则客户端会一直锁输入。
            sendState(observer, target, PlayDeadCapability.Phase.ALIVE);
            return;
        }
        sendState(observer, target, phase);
        sendFrame(observer, target, session, true);
    }

    private static void sendState(ServerPlayer observer, ServerPlayer target,
                                  PlayDeadCapability.Phase phase) {
        if (observer.connection == null) {
            return;
        }
        var message = PlayDeadState.newBuilder()
                .setSubject(EntityRef.newBuilder().setEntityId(target.getId()).build())
                .setPhase(protoPhase(phase))
                .build();
        try {
            NetworkHandler.sendToClientPlayer(message, observer);
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[play dead] could not send state to {}", observer.getName().getString(), failure);
        }
    }

    private static void broadcastState(ServerPlayer target, PlayDeadCapability.Phase phase) {
        var message = PlayDeadState.newBuilder()
                .setSubject(EntityRef.newBuilder().setEntityId(target.getId()).build())
                .setPhase(protoPhase(phase))
                .build();
        try {
            NetworkHandler.broadcastToVisiblePlayersAndSelf(message, target);
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[play dead] could not broadcast state for {}",
                    target.getName().getString(), failure);
        }
    }

    private static void broadcastFrame(ServerPlayer target, Session session, boolean initial) {
        try {
            NetworkHandler.broadcastToVisiblePlayersAndSelf(
                    frame(target, session, initial), target);
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[play dead] could not broadcast ragdoll frame for {}",
                    target.getName().getString(), failure);
        }
    }

    private static void sendFrame(ServerPlayer observer, ServerPlayer target,
                                  Session session, boolean initial) {
        if (observer.connection == null) {
            return;
        }
        try {
            NetworkHandler.sendToClientPlayer(frame(target, session, initial), observer);
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[play dead] could not send ragdoll frame to {}",
                    observer.getName().getString(), failure);
        }
    }

    private static PlayDeadFrame frame(ServerPlayer player, Session session, boolean initial) {
        var builder = PlayDeadFrame.newBuilder()
                .setSubject(EntityRef.newBuilder().setEntityId(player.getId()).build())
                .setServerTick(player.level().getGameTime())
                .setBodyYaw(session.yaw)
                .setInitial(initial);
        double yawRad = Math.toRadians(180.0 - session.yaw);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        for (int i = 0; i < session.localPositions.length / 3; i++) {
            float x = session.localPositions[i * 3];
            float y = session.localPositions[i * 3 + 1];
            float z = session.localPositions[i * 3 + 2];
            // 与服务端 PlayerRagdollInstance 相同的 baseRotation：绕 Y 旋转 (180 - bodyYaw)。
            double wx = cos * x + sin * z;
            double wz = -sin * x + cos * z;
            builder.addPositions((float) (player.getX() + wx));
            builder.addPositions((float) (player.getY() + y));
            builder.addPositions((float) (player.getZ() + wz));
        }
        double half = yawRad * 0.5;
        double bqy = Math.sin(half);
        double bqw = Math.cos(half);
        for (int i = 0; i < session.localRotations.length / 4; i++) {
            float x = session.localRotations[i * 4];
            float y = session.localRotations[i * 4 + 1];
            float z = session.localRotations[i * 4 + 2];
            float w = session.localRotations[i * 4 + 3];
            // q = base(yaw) * local
            double qx = bqw * x + bqy * z;
            double qy = bqw * y + bqy * w;
            double qz = bqw * z - bqy * x;
            double qw = bqw * w - bqy * y;
            builder.addRotations((float) qx);
            builder.addRotations((float) qy);
            builder.addRotations((float) qz);
            builder.addRotations((float) qw);
        }
        if (initial) {
            for (float value : session.capturedGlobal) {
                builder.addCapturedGlobal(value);
            }
            for (float value : session.capturedLocal) {
                builder.addCapturedLocal(value);
            }
        }
        return builder.build();
    }

    private static PlayDeadPhase protoPhase(PlayDeadCapability.Phase phase) {
        return switch (phase) {
            case RAGDOLL -> PlayDeadPhase.PLAY_DEAD_PHASE_RAGDOLL;
            case RECOVERING -> PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING;
            case ALIVE -> PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE;
        };
    }

    // ------------------------------------------------------------ small math

    private static boolean roughly(double a, double b) {
        return Double.isFinite(a) && Math.abs(a - b) < 1.0e-4;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** 与单位四元数 slerp；起始四元数按 q0 归一化。 */
    private static void slerpIdentity(float[] from, int offset, float t,
                                      float[] out, int outOffset) {
        float x = from[offset];
        float y = from[offset + 1];
        float z = from[offset + 2];
        float w = from[offset + 3];
        float norm = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (norm < 1.0e-7f) {
            out[outOffset] = 0;
            out[outOffset + 1] = 0;
            out[outOffset + 2] = 0;
            out[outOffset + 3] = 1;
            return;
        }
        x /= norm;
        y /= norm;
        z /= norm;
        w /= norm;
        float dot = w;
        if (dot < 0) {
            x = -x;
            y = -y;
            z = -z;
            w = -w;
            dot = -dot;
        }
        if (dot > 0.9995f) {
            float sx = x * (1 - t);
            float sy = y * (1 - t);
            float sz = z * (1 - t);
            float sw = w * (1 - t) + t;
            float n = (float) Math.sqrt(sx * sx + sy * sy + sz * sz + sw * sw);
            out[outOffset] = sx / n;
            out[outOffset + 1] = sy / n;
            out[outOffset + 2] = sz / n;
            out[outOffset + 3] = sw / n;
            return;
        }
        float angle = (float) Math.acos(Math.max(-1f, Math.min(1f, dot)));
        float sin = (float) Math.sin(angle);
        float a = (float) Math.sin((1 - t) * angle) / sin;
        float b = (float) Math.sin(t * angle) / sin;
        out[outOffset] = x * a;
        out[outOffset + 1] = y * a;
        out[outOffset + 2] = z * a;
        out[outOffset + 3] = w * a + b;
    }
}
