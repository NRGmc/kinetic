package com.kinetic.mixin;

import com.kinetic.hitbox.PlayerPoseHistory;
import com.kinetic.hitbox.TaczGunPoseProvider;
import com.tacz.guns.config.common.OtherConfig;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * TaCZ 可选适配的静态入口：注册枪械动画提供者，并在 TaCZ 清理登出玩家历史时同步
 * 清理 KINETIC 的姿态历史。KINETIC 的姿态采样、延迟下标和命中帧不再使用 TaCZ 的
 * 私有历史，因此这里不再注入 TaCZ 的 {@code onPlayerTick}。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.HitboxHelper", remap = false)
public class TaczHitboxHistoryMixin {
    static {
        TaczGunPoseProvider.register();
        PlayerPoseHistory.capacity(net.minecraft.util.Mth.floor(
                (Double) OtherConfig.SERVER_HITBOX_LATENCY_MAX_SAVE_MS.get()
                        / 1000.0 * 20.0 + 0.5));
    }

    @Inject(method = "onPlayerLoggedOut", at = @At("TAIL"), require = 0)
    private static void kinetic$clearPose(Player player, CallbackInfo ci) {
        PlayerPoseHistory.clear(player);
    }
}
