package com.kinetic.hitbox;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.util.time.GunTime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/** TaCZ 专用动画选择；只在 TaCZ 存在时由兼容 mixin 注册，公共命中层不依赖这些类型。 */
public final class TaczGunPoseProvider {
    private TaczGunPoseProvider() {
    }

    public static void register() {
        HitPoseFactory.registerGunAnimationProvider(TaczGunPoseProvider::resolve);
    }

    /** 诊断入口：确认 TaCZ 注入体静态入口确实完成了枪械动画提供者注册。 */
    public static boolean registered() {
        return HitPoseFactory.gunAnimationProviderPresent();
    }

    private static HitPoseFactory.GunPose resolve(Player player,
                                                   ProjectilePlayerHitQuery.SupportedPose pose,
                                                   boolean moving, boolean sprinting) {
        if (pose == ProjectilePlayerHitQuery.SupportedPose.PLAY_DEAD) {
            return null;
        }
        var stack = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) {
            return null;
        }
        var gunId = gun.getGunId(stack);
        if (gunId == null) {
            return null;
        }
        var index = TimelessAPI.getCommonGunIndex(gunId).orElse(null);
        if (index == null) {
            return null;
        }
        String type = animationType(index.getType());
        IGunOperator operator = IGunOperator.fromLivingEntity(player);
        float aiming = operator.getSynAimingProgress();
        String prefix = primaryPrefix(pose, moving, sprinting, player.onGround(), aiming);
        String primary = animationName(player, gunId, prefix, type);

        // 一次性频道（客户端 GunFirePredicate / playGunOnceAnimation）叠在主频道之上。
        // 顺序：换弹 > 近战 > 开火。服务端用 TaCZ 的射击/换弹/近战时间戳取同一帧。
        ReloadState reload = operator.getSynReloadState();
        boolean reloading = reload != null
                && (reload.getStateType().isReloading() || reload.getCountDown() > 0);
        boolean melee = operator.getSynMeleeCoolDown() > 0;
        boolean firing = operator.getSynShootCoolDown() > 0;
        String overlayPrefix = overlayPrefix(pose, aiming, reloading, melee, firing);
        String overlay = null;
        double overlayTime = 0.0;
        if (overlayPrefix != null) {
            var data = operator.getDataHolder();
            overlay = animationName(player, gunId, overlayPrefix, type);
            if (reloading) {
                overlayTime = elapsedSeconds(data.reloadTimestamp);
            } else if (melee) {
                overlayTime = elapsedSeconds(data.meleeTimestamp);
            } else {
                // shootTimestamp 是相对 baseTimestamp 的偏移（TaCZ 的 getShootCoolDown
                // 也是 now-base-shootTimestamp）；换弹/近战时间戳则是绝对毫秒。
                overlayTime = elapsedShotSeconds(GunTime.nowMillis(), data.baseTimestamp,
                        data.shootTimestamp);
            }
        }
        return new HitPoseFactory.GunPose(primary, overlay, overlayTime);
    }

    /** 主枪械频道（客户端 TacCompatInner.playGunMainAnimation）：爬行 > 瞄准 > 跑动 > 静止。 */
    static String primaryPrefix(ProjectilePlayerHitQuery.SupportedPose pose, boolean moving,
                                boolean sprinting, boolean onGround, float aiming) {
        if (pose == ProjectilePlayerHitQuery.SupportedPose.PRONE) {
            return moving ? "tac:climb:" : "tac:climbing:";
        }
        if (aiming > 0.0f) {
            return "tac:aim:";
        }
        if (sprinting && onGround) {
            return "tac:run:";
        }
        return "tac:hold:";
    }

    /** 一次性频道（客户端 GunFirePredicate / playGunOnceAnimation）：换弹 > 近战 > 开火。 */
    @Nullable
    static String overlayPrefix(ProjectilePlayerHitQuery.SupportedPose pose, float aiming,
                                boolean reloading, boolean melee, boolean firing) {
        if (reloading) {
            return "tac:reload:";
        }
        if (melee) {
            return "tac:melee:";
        }
        if (!firing) {
            return null;
        }
        if (pose == ProjectilePlayerHitQuery.SupportedPose.PRONE) {
            return "tac:climbing:fire:";
        }
        if (aiming > 0.0f) {
            return "tac:aim:fire:";
        }
        return "tac:hold:fire:";
    }

    private static String animationName(Player player, ResourceLocation gunId,
                                        String prefix, String type) {
        // 与客户端 ConditionTAC 对齐：先看具体枪 id 的覆盖动画（如 minigun），
        // 只有当前内置动画确实存在才采用，否则走枪型分类。
        String custom = prefix.substring(0, prefix.length() - 1) + "$" + gunId;
        if (HitPoseFactory.hasGunAnimation(player, custom)) {
            return custom;
        }
        return prefix + type;
    }

    private static double elapsedSeconds(long timestamp) {
        if (timestamp < 0L) {
            return 0.0;
        }
        long elapsed = GunTime.nowMillis() - timestamp;
        return elapsed > 0L ? elapsed / 1000.0 : 0.0;
    }

    /** 开火的 {@code shootTimestamp} 相对 {@code baseTimestamp}；返回已播放的秒数。 */
    static double elapsedShotSeconds(long nowMillis, long baseTimestamp, long shootTimestamp) {
        if (baseTimestamp < 0L || shootTimestamp < 0L) {
            return 0.0;
        }
        long elapsed = nowMillis - (baseTimestamp + shootTimestamp);
        return elapsed > 0L ? elapsed / 1000.0 : 0.0;
    }

    /**
     * 与客户端 {@code TacCompatInner.getGunTypeAnimation} 保持同一分类：TaCZ 除了
     * rifle/pistol/rpg，还会返回 smg/shotgun/sniper/dmr/mg；客户端把这些都画成 rifle，
     * 服务端若直接拼接原始 type 就会找不到动画并把精确形状判为不可用，最终退回 TaCZ AABB。
     */
    static String animationType(String taczType) {
        if ("pistol".equalsIgnoreCase(taczType)) {
            return "pistol";
        }
        if ("rpg".equalsIgnoreCase(taczType)) {
            return "rpg";
        }
        return "rifle";
    }
}
