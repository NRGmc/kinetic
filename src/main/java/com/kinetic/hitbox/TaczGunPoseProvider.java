package com.kinetic.hitbox;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IGun;
import net.minecraft.world.entity.player.Player;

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

    private static String resolve(Player player, ProjectilePlayerHitQuery.SupportedPose pose,
                                  boolean moving, boolean sprinting) {
        var stack = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) {
            return null;
        }
        var index = TimelessAPI.getCommonGunIndex(gun.getGunId(stack)).orElse(null);
        if (index == null) {
            return null;
        }
        String type = index.getType();
        if (pose == ProjectilePlayerHitQuery.SupportedPose.PRONE) {
            return (moving ? "tac:climb:" : "tac:climbing:") + type;
        }
        if (IGunOperator.fromLivingEntity(player).getSynAimingProgress() > 0.0f) {
            return "tac:aim:" + type;
        }
        if (sprinting && player.onGround()) {
            return "tac:run:" + type;
        }
        return "tac:hold:" + type;
    }
}
