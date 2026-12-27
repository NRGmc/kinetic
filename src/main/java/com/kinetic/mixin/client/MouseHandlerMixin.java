package com.kinetic.mixin.client;

import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 装死与起身动画期间禁止鼠标转动视角（相机绑定在布娃娃头部）。 */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockPlayDeadView(CallbackInfo ci) {
        if (ClientPlayDeadRagdolls.isLocalLocked()) {
            ci.cancel();
        }
    }
}
