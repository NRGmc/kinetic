package com.kinetic.mixin.client;

import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 装死去/起身期间阻塞本地 UI 打开（容器、背包、配方书、创造物品栏、聊天等），
 * 保留 Esc 暂停菜单和原版自己的断开连接/死亡/维度切换加载界面。
 */
@Mixin(Minecraft.class)
public class MinecraftScreenMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void kinetic$blockPlayDeadScreens(@Nullable Screen screen, CallbackInfo ci) {
        if (screen == null || !ClientPlayDeadRagdolls.isLocalLocked()) {
            return;
        }
        Minecraft minecraft = (Minecraft) (Object) this;
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        if (screen instanceof PauseScreen
                || screen instanceof net.minecraft.client.gui.screens.DeathScreen
                || screen instanceof net.minecraft.client.gui.screens.DisconnectedScreen
                || screen instanceof net.minecraft.client.gui.screens.OutOfMemoryScreen
                || screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen) {
            return;
        }
        // 装死中被容器/按钮拉起的任何游戏内界面都不允许打开（包括其它模组的容器）。
        ci.cancel();
    }
}
