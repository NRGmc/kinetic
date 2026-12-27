package com.kinetic.mixin.client;

import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 装死与起身期间玩家失去控制权：在原版快捷键处理入口统一拦下，
 * 包括使用/攻击/丢弃/换手/背包/聊天/视角切换等；KINETIC 的装死热键走
 * Forge InputEvent，不经过这里，仍可触发起身。
 */
@Mixin(Minecraft.class)
public class MinecraftInputMixin {
    @Inject(method = "handleKeybinds", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockPlayDeadControls(CallbackInfo ci) {
        if (ClientPlayDeadRagdolls.isLocalLocked()) {
            ci.cancel();
        }
    }
}
