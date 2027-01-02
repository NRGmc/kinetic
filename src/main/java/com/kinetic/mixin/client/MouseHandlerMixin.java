package com.kinetic.mixin.client;

import com.mojang.blaze3d.Blaze3D;
import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import net.minecraft.client.MouseHandler;
import net.minecraft.util.SmoothDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 装死与起身动画期间禁止鼠标转动视角（相机绑定在布娃娃头部）。 */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;
    @Shadow private double lastMouseEventTime;
    @Shadow @Final private SmoothDouble smoothTurnX;
    @Shadow @Final private SmoothDouble smoothTurnY;

    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockPlayDeadView(CallbackInfo ci) {
        if (ClientPlayDeadRagdolls.isLocalLocked()) {
            // Vanilla normally consumes these in turnPlayer. Never replay locked input on release.
            accumulatedDX = accumulatedDY = 0.0;
            lastMouseEventTime = Blaze3D.getTime();
            smoothTurnX.reset();
            smoothTurnY.reset();
            ci.cancel();
        }
    }
}
