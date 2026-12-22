package com.kinetic.mixin;

import com.kinetic.hitbox.PlayerPoseHistory;
import com.kinetic.hitbox.TaczGunPoseProvider;
import com.tacz.guns.config.common.OtherConfig;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在 TaCZ 自己更新历史 AABB 的同一调用点记录姿态，保证 ping 下标完全一致。 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.HitboxHelper", remap = false)
public class TaczHitboxHistoryMixin {
    private static boolean kinetic$capacityInitialised;

    static {
        TaczGunPoseProvider.register();
    }

    @Inject(method = "onPlayerTick", at = @At("TAIL"), require = 0)
    private static void kinetic$capturePose(Player player, CallbackInfo ci) {
        if (!kinetic$capacityInitialised) {
            // TaCZ 的 SAVE_TICK 是 static final，只在 HitboxHelper 类初始化时读取一次配置。
            // 每次采集重新读配置会让运行期改配置后的队列长度与 TaCZ 错位；这里同样冻结。
            PlayerPoseHistory.capacity(Mth.floor(
                    (Double) OtherConfig.SERVER_HITBOX_LATENCY_MAX_SAVE_MS.get()
                            / 1000.0 * 20.0 + 0.5));
            kinetic$capacityInitialised = true;
        }
        PlayerPoseHistory.capture(player);
    }

    @Inject(method = "onPlayerLoggedOut", at = @At("TAIL"), require = 0)
    private static void kinetic$clearPose(Player player, CallbackInfo ci) {
        PlayerPoseHistory.clear(player);
    }
}
