package com.kinetic.hitbox;

import com.kinetic.Kinetic;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 服务端镜像主频道“当前动画从哪一 tick 开始”。
 *
 * <p>客户端 GeckoLib 的动画时间轴由 {@code entity.tickCount + partialTick} 驱动，并在主频道
 * 换动画时从 0 重新开始；早先服务端拿 {@code walkAnimation.position()}（累计步幅）当时间，
 * 跑/走/爬的固定时长动画与实际画面会逐步错相。这里在各服务端玩家 tick 的末尾记录当前
 * 主频道状态键，换键时重置起始 tick，查询时按 {@code (tickCount - start) / 20} 取秒数。
 *
 * <p>状态键包含姿态、移动/疾跑以及爬梯上下/静止；鞘翅固定使用循环键。只读服务端可验证的
 * 玩家状态，不读取客户端骨骼/动画时间。它不复制 2 tick 的过渡混合；状态切换瞬间仍是近似，
 * 但不再使用与动画时长无关的步幅相位。
 */
@Mod.EventBusSubscriber(modid = Kinetic.MOD_ID)
public final class PlayerHitPoseClock {
    private record Entry(int key, int startTick) {
    }

    private static final Map<Player, Entry> CLOCKS =
            Collections.synchronizedMap(new WeakHashMap<>());
    /**
     * 最近一次在 SWIMMING（非冲刺游泳）姿态下高速水平移动的 tickCount。
     * 客户端 SlideLock 在 ParCool 滑铲停下后仍保持最多 40 tick；服务端无法读该客户端锁，
     * 用“最近高速”的同一时间段做保守门控，避免把滑铲尾部当成匍匐形状。
     */
    private static final Map<Player, Integer> RECENT_FAST_SWIM =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final int FAST_SWIM_HOLD_TICKS = 40;

    private PlayerHitPoseClock() {
    }

    /**
     * 重生/换维度会创建新的 Player 对象；服务端可能复用同一个实体 id。历史与动画时钟
     * 都属于单个实体生命周期，不能随 id 传给新对象，否则重生后第一发会读到死亡样本。
     */
    @SubscribeEvent
    public static void onPlayerClone(PlayerEvent.Clone event) {
        if (event.getEntity().level().isClientSide) {
            return;
        }
        CLOCKS.remove(event.getEntity());
        CLOCKS.remove(event.getOriginal());
        RECENT_FAST_SWIM.remove(event.getEntity());
        RECENT_FAST_SWIM.remove(event.getOriginal());
        PlayerElytraPoseTracker.clear(event.getEntity());
        PlayerElytraPoseTracker.clear(event.getOriginal());
        PlayerPoseHistory.clear(event.getEntity());
        PlayerPoseHistory.clear(event.getOriginal());
    }

    /**
     * 必须排在 END 的普通优先级之后：ParCool 在当前 tick 的 END 才把爬行/滑铲写成
     * {@code Pose.SWIMMING}，先读会得到 tick 中途被 {@code updatePlayerPose} 重置的站姿。
     * 同时也是 KINETIC 最终姿态样本的唯一采集点：让历史里的姿态与动画时间都来自
     * 所有 END 处理器完成后的服务端状态，避免先看到 tick 中途的站姿。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.player.level().isClientSide) {
            return;
        }
        Player player = event.player;
        if (player.isRemoved() || player.isDeadOrDying()) {
            CLOCKS.remove(player);
            RECENT_FAST_SWIM.remove(player);
            PlayerElytraPoseTracker.clear(player);
            // KINETIC 历史独立于 TaCZ：死亡/移除立即丢弃，服务端重生复用了实体 id
            // 也不会把死亡前的样本带给新玩家。
            PlayerPoseHistory.clear(player);
            return;
        }
        if (player.isSpectator()) {
            CLOCKS.remove(player);
            RECENT_FAST_SWIM.remove(player);
            PlayerElytraPoseTracker.clear(player);
            PlayerPoseHistory.clear(player);
            return;
        }
        PlayerElytraPoseTracker.tick(player);
        if (player.getPose() == net.minecraft.world.entity.Pose.SWIMMING && !player.isSwimming()
                && player.getDeltaMovement().horizontalDistanceSqr() > 0.04D) {
            RECENT_FAST_SWIM.put(player, player.tickCount);
        } else if (player.getPose() != net.minecraft.world.entity.Pose.SWIMMING
                || player.isSwimming()) {
            RECENT_FAST_SWIM.remove(player);
        }
        if (HitPoseFactory.gunAnimationProviderPresent()) {
            // 此时 ParCool 等 END 处理器都已完成；一个最终样本同时记录姿态、时钟和 AABB。
            PlayerPoseHistory.recordCurrent(player);
        } else {
            // 无 TaCZ 时通用命中仍需要动画时钟；不构造历史样本。
            observe(player);
        }
    }

    /** 无 TaCZ 历史消费者时只维护各姿态的动画起点；不构造命中历史样本。 */
    private static void observe(Player player) {
        ProjectilePlayerHitQuery.SupportedPose pose = ProjectilePlayerHitQuery.classifyPose(player);
        boolean moving = Math.abs(player.walkAnimation.speed()) > 0.05F;
        boolean sprinting = player.isSprinting();
        int key = key(pose, moving, sprinting,
                pose == ProjectilePlayerHitQuery.SupportedPose.LADDER ? ladderDirection(player) : 0);
        Entry previous = CLOCKS.get(player);
        if (previous == null || previous.key() != key) {
            CLOCKS.put(player, new Entry(key, player.tickCount));
        }
    }

    /** 该玩家是否仍处在“最近高速匍匐/滑铲”的保守窗口内。 */
    static boolean recentFastSwimming(Player player) {
        Integer last = RECENT_FAST_SWIM.get(player);
        if (last == null) {
            return false;
        }
        int age = player.tickCount - last;
        if (age < 0 || age > FAST_SWIM_HOLD_TICKS) {
            RECENT_FAST_SWIM.remove(player);
            return false;
        }
        return true;
    }

    /** 当前主频道动画已播放的秒数；状态键变化时返回 0，并以此 tick 为新起点。 */
    static double elapsedSeconds(Player player, ProjectilePlayerHitQuery.SupportedPose pose,
                                 boolean moving, boolean sprinting, int ladderDirection) {
        int key = key(pose, moving, sprinting, ladderDirection);
        Entry current = CLOCKS.get(player);
        if (current == null || current.key() != key) {
            CLOCKS.put(player, new Entry(key, player.tickCount));
            return 0.0;
        }
        int ticks = player.tickCount - current.startTick();
        return ticks > 0 ? ticks / 20.0 : 0.0;
    }

    private static int key(ProjectilePlayerHitQuery.SupportedPose pose,
                           boolean moving, boolean sprinting, int ladderDirection) {
        int base = switch (pose) {
            case PRONE, CROUCHING -> moving ? 1 : 0;
            case STANDING -> moving ? (sprinting ? 2 : 1) : 0;
            case ELYTRA, PLAY_DEAD, UNSUPPORTED -> 0;
            case LADDER -> ladderDirection + 1;
        };
        return pose.ordinal() * 3 + base;
    }

    /** 与客户端 {@code 20 * (position().y - yo)} 相同的判定，保留 float 截断语义。 */
    static int ladderDirection(Player player) {
        return ladderDirection(player.position().y - player.yo);
    }

    /** TaCZ 历史样本只需要方向；其 velocity 已是相邻位置的 y 差。 */
    static int ladderDirection(double verticalDelta) {
        float speed = 20.0F * (float) verticalDelta;
        return speed > 0.0F ? 1 : speed < 0.0F ? -1 : 0;
    }
}
