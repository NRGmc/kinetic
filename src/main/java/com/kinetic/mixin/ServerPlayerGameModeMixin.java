package com.kinetic.mixin;

import com.kinetic.playdead.PlayDeadService;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 装死时暂停已经有进度的挖掘，退出来后不会继续把方块挖掉。 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeMixin {
    @Shadow
    @Final
    protected ServerPlayer player;

    @Shadow
    private boolean isDestroyingBlock;

    @Shadow
    private boolean hasDelayedDestroy;

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void kinetic$pauseBreaking(CallbackInfo ci) {
        if (player != null && PlayDeadService.isLocked(player)) {
            isDestroyingBlock = false;
            hasDelayedDestroy = false;
            ci.cancel();
        }
    }
}
