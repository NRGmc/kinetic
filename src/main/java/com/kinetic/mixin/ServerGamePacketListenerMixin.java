package com.kinetic.mixin;

import com.kinetic.playdead.PlayDeadService;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 服务端动作锁。
 *
 * <p>装死时客户端的位置/跳跃包被替换为“原地、锁定朝向”的等价包，保留原版传送握手、落地
 * 判定与摔落伤害而不是把整个 {@code handleMovePlayer} 取消。攻击、使用、交互、丢物、换手、
 * 破坏方块和容器操作等动作包在入口直接取消；TaCZ 等模组的 C2S 自定义负载也被挡住。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {
    @Shadow
    public ServerPlayer player;

    @ModifyVariable(method = "handleMovePlayer", at = @At("HEAD"), argsOnly = true)
    private ServerboundMovePlayerPacket kinetic$lockMovement(ServerboundMovePlayerPacket packet) {
        if (player == null || !PlayDeadService.isLocked(player)) {
            return packet;
        }
        // 保留传送确认等状态机语义：用一个服务器当前位置的合成包继续走原方法。
        return new ServerboundMovePlayerPacket.PosRot(
                player.getX(), player.getY(), player.getZ(),
                PlayDeadService.lockedYaw(player), PlayDeadService.lockedPitch(player),
                player.onGround());
    }

    @Inject(method = "handlePlayerInput", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockInput(ServerboundPlayerInputPacket packet, CallbackInfo ci) {
        if (player != null && PlayDeadService.isLocked(player)) {
            player.setPlayerInput(0f, 0f, false, false);
            ci.cancel();
        }
    }

    private void kinetic$cancelIfLocked(CallbackInfo ci) {
        if (player != null && PlayDeadService.isLocked(player)) {
            ci.cancel();
        }
    }

    @Inject(method = "handlePlayerAction", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockAction(ServerboundPlayerActionPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handlePlayerCommand", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockCommand(ServerboundPlayerCommandPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleInteract", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockInteract(ServerboundInteractPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleUseItem", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockUseItem(ServerboundUseItemPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleUseItemOn", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockUseItemOn(ServerboundUseItemOnPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleAnimate", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockAnimate(ServerboundSwingPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleContainerClick", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockContainerClick(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleContainerButtonClick", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockContainerButton(ServerboundContainerButtonClickPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handlePlaceRecipe", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockPlaceRecipe(ServerboundPlaceRecipePacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleSetCreativeModeSlot", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockCreativeSlot(ServerboundSetCreativeModeSlotPacket packet, CallbackInfo ci) {
        kinetic$cancelIfLocked(ci);
    }

    @Inject(method = "handleCustomPayload", at = @At("HEAD"), cancellable = true)
    private void kinetic$lockModPayload(ServerboundCustomPayloadPacket packet, CallbackInfo ci) {
        if (player != null && PlayDeadService.isLocked(player)
                && !"kinetic".equals(packet.getIdentifier().getNamespace())) {
            ci.cancel();
        }
    }
}
