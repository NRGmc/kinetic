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
        var gunId = gun.getGunId(stack);
        if (gunId == null) {
            return null;
        }
        var index = TimelessAPI.getCommonGunIndex(gunId).orElse(null);
        if (index == null) {
            return null;
        }
        String type = animationType(index.getType());
        String prefix;
        if (pose == ProjectilePlayerHitQuery.SupportedPose.PRONE) {
            prefix = moving ? "tac:climb:" : "tac:climbing:";
        } else if (IGunOperator.fromLivingEntity(player).getSynAimingProgress() > 0.0f) {
            prefix = "tac:aim:";
        } else if (sprinting && player.onGround()) {
            prefix = "tac:run:";
        } else {
            prefix = "tac:hold:";
        }
        // 与客户端 ConditionTAC 对齐：先看具体枪 id 的覆盖动画（如 minigun），
        // 只有当前内置动画确实存在才采用，否则走枪型分类。
        String custom = prefix.substring(0, prefix.length() - 1) + "$" + gunId;
        if (HitPoseFactory.hasGunAnimation(player, custom)) {
            return custom;
        }
        return prefix + type;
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
