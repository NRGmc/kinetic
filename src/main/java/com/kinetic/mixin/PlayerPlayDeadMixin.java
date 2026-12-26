package com.kinetic.mixin;

import com.kinetic.playdead.PlayDeadService;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 装死时只去掉玩家的自驱移动输入，保留 {@code travel} 内的重力、流体、击退积分、
 * 碰撞和落地/摔落结算。不能取消整个 tick/travel，也不能每 tick 清空外部速度。
 */
@Mixin(Player.class)
public abstract class PlayerPlayDeadMixin {
    @ModifyVariable(method = "travel", at = @At("HEAD"), argsOnly = true)
    private Vec3 kinetic$lockSelfDrivenTravel(Vec3 input) {
        Player player = (Player) (Object) this;
        return PlayDeadService.isLocked(player) ? Vec3.ZERO : input;
    }
}
