package com.kinetic.hitbox;

import com.kinetic.Kinetic;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.TickEvent;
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
    private record Entry(String key, int startTick) {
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

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || event.player.level().isClientSide) {
            return;
        }
        Player player = event.player;
        PlayerElytraPoseTracker.tick(player);
        if (player.isRemoved() || player.isDeadOrDying()) {
            CLOCKS.remove(player);
            RECENT_FAST_SWIM.remove(player);
            return;
        }
        if (player.getPose() == net.minecraft.world.entity.Pose.SWIMMING && !player.isSwimming()
                && player.getDeltaMovement().horizontalDistanceSqr() > 0.04D) {
            RECENT_FAST_SWIM.put(player, player.tickCount);
        } else if (player.getPose() != net.minecraft.world.entity.Pose.SWIMMING
                || player.isSwimming()) {
            RECENT_FAST_SWIM.remove(player);
        }
        observe(player);
    }

    private static void observe(Player player) {
        ProjectilePlayerHitQuery.SupportedPose pose = ProjectilePlayerHitQuery.classifyPose(player);
        boolean moving = Math.abs(player.walkAnimation.speed()) > 0.05F;
        boolean sprinting = player.isSprinting();
        String key = key(pose, moving, sprinting,
                pose == ProjectilePlayerHitQuery.SupportedPose.LADDER ? ladderDirection(player) : 0);
        Entry previous = CLOCKS.get(player);
        if (previous == null || !previous.key().equals(key)) {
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
        String key = key(pose, moving, sprinting, ladderDirection);
        Entry current = CLOCKS.get(player);
        if (current == null || !current.key().equals(key)) {
            CLOCKS.put(player, new Entry(key, player.tickCount));
            return 0.0;
        }
        int ticks = player.tickCount - current.startTick();
        return ticks > 0 ? ticks / 20.0 : 0.0;
    }

    private static String key(ProjectilePlayerHitQuery.SupportedPose pose,
                              boolean moving, boolean sprinting, int ladderDirection) {
        String base = switch (pose) {
            case PRONE -> moving ? "climb" : "climbing";
            case CROUCHING -> moving ? "sneak" : "sneaking";
            case STANDING -> moving ? (sprinting ? "run" : "walk") : "idle";
            case ELYTRA -> "elytra_fly";
            case LADDER -> ladderBase(ladderDirection);
            case PLAY_DEAD -> "play_dead";
            case UNSUPPORTED -> "unsupported";
        };
        return pose.ordinal() + ":" + base;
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

    private static String ladderBase(int direction) {
        return direction > 0 ? "ladder_up" : direction < 0 ? "ladder_down" : "ladder_stillness";
    }
}
