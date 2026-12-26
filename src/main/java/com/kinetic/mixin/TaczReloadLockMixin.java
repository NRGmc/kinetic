package com.kinetic.mixin;

import com.kinetic.playdead.PlayDeadService;
import com.tacz.guns.api.entity.ReloadState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** TaCZ 装死期间暂停已开始的换弹计时，避免换弹在锁定期间完成。 */
@org.spongepowered.asm.mixin.Pseudo
@Mixin(targets = "com.tacz.guns.entity.shooter.LivingEntityReload", remap = false)
public abstract class TaczReloadLockMixin {
    @Shadow
    @Final
    private LivingEntity shooter;

    @Inject(method = "tickReloadState", at = @At("HEAD"), cancellable = true, require = 0)
    private void kinetic$lockReload(CallbackInfoReturnable<ReloadState> cir) {
        if (shooter instanceof Player player && PlayDeadService.isLocked(player)) {
            cir.setReturnValue(new ReloadState());
        }
    }
}
