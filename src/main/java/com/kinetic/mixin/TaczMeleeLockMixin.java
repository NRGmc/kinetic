package com.kinetic.mixin;

import com.kinetic.playdead.PlayDeadService;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TaCZ 已预约的近战在装死期间也不得结算（服务器权威）。 */
@org.spongepowered.asm.mixin.Pseudo
@Mixin(targets = "com.tacz.guns.entity.shooter.LivingEntityMelee", remap = false)
public abstract class TaczMeleeLockMixin {
    @Shadow
    @Final
    private LivingEntity shooter;

    @Inject(method = "scheduleTickMelee", at = @At("HEAD"), cancellable = true, require = 0)
    private void kinetic$lockMelee(CallbackInfo ci) {
        if (shooter instanceof Player player && PlayDeadService.isLocked(player)) {
            ci.cancel();
        }
    }
}
