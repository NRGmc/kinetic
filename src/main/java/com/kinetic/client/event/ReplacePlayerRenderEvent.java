package com.kinetic.client.event;

import com.kinetic.Kinetic;
import com.kinetic.capability.PlayerAnimatableCapability;
import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.client.compat.FirstPersonCompat;
import com.kinetic.client.compat.Gd656PeekRenderCompat;
import com.kinetic.client.compat.PlayerAnimatorCompat;
import com.kinetic.client.compat.realcamera.RealCameraCompat;
import com.kinetic.config.ClientConfig;
import com.kinetic.util.PersonView;
import com.kinetic.util.RenderUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(value = Dist.CLIENT)
public class ReplacePlayerRenderEvent {
    /**
     * LOWEST：让 GD656Peek 先在默认优先级决定并施加它自己的 legacy 侧倾；KINETIC 只在
     * 它因 PlayerAnimator 分支跳过侧倾时补上同一变换，随后接管自定义模型渲染。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRender(RenderPlayerEvent.Pre event) {
        if (!Kinetic.isAvailable()) {
            return;
        }
        Player playerRender = event.getEntity();
        LocalPlayer playerSelf = Minecraft.getInstance().player;
        if (playerRender.equals(playerSelf) && ClientConfig.DISABLE_SELF_MODEL.get()) {
            return;
        }
        if (!playerRender.equals(playerSelf) && ClientConfig.DISABLE_OTHER_MODEL.get()) {
            return;
        }
        if (event.getEntity().isSpectator()) {
            return;
        }
        playerRender.getCapability(PlayerAnimatableCapabilityProvider.CAP).ifPresent(cap -> {
            var ctx = RenderUtil.extractRenderContext();
            if (cap.isInitializedAndEnabled()) {
                if (shouldDrawSelfModel(cap, playerSelf)) {
                    var stack = event.getPoseStack();
                    var motion = cap.remoteMotion();
                    float partial = event.getPartialTick();
                    boolean world = ctx.level() && !ctx.inventory() && !ctx.paperDoll() && !ctx.offScreen();
                    boolean adjust = false;
                    if (world && playerRender instanceof RemotePlayer remote) {
                        if (!remote.onGround() || remote.isPassenger() || remote.isSleeping()
                                || remote.isDeadOrDying() || remote.isFallFlying()
                                || Math.abs(remote.getY() - remote.yOld) > 0.5) {
                            motion.reset();
                        } else {
                            motion.sample(remote.tickCount, remote.getX() - remote.xOld,
                                    remote.getZ() - remote.zOld);
                            adjust = motion.x(partial) != 0 || motion.z(partial) != 0;
                        }
                    }
                    if (adjust) {
                        stack.pushPose();
                        stack.translate(motion.x(partial), 0, motion.z(partial));
                    }
                    try {
                        Gd656PeekRenderCompat.applyMissingLegacyTilt(event.getPoseStack(),
                                event.getEntity(), event.getPartialTick());
                        event.setCanceled(true);
                        RegisterEntityRenderersEvent.getPlayerRenderer().render(
                                event.getEntity(), event.getEntity().getYRot(), event.getPartialTick(),
                                event.getPoseStack(), event.getMultiBufferSource(), event.getPackedLight());
                    } finally {
                        if (adjust) stack.popPose();
                    }
                }
            }
        });
    }

    /**
     * 第一人称下是否仍然要画自己的身体。
     *
     * <p>四种情况需要：不是第一人称（本来就该画）；外部第一人称模组正在画玩家；真实相机在接管相机
     * （它需要看得见身体）；外部第一人称动画模组没有可用动作、或用户强制关闭了那个外部动画路径。
     *
     * <p>注意 {@link PersonView#isFirstPersonView} 依赖 {@code RenderUtil.isRenderingLevel()}，而在
     * 关卡渲染之外调用本事件时该标记为 {@code false}。真实相机的相机绑定不再走「重画一遍模型」这条
     * 路径（见 {@code RealCameraBindSource}），所以这里不需要再为它额外放宽判定。
     */
    private static boolean shouldDrawSelfModel(PlayerAnimatableCapability cap, LocalPlayer playerSelf) {
        if (!PersonView.isFirstPersonView(cap)) {
            return true;
        }
        if (FirstPersonCompat.isRenderingPlayer()) {
            return true;
        }
        if (RealCameraCompat.isActive()) {
            return true;
        }
        return ClientConfig.DISABLE_EXTERNAL_FIRST_PERSON_ANIM.get()
                || !PlayerAnimatorCompat.hasThirdPersonModelAnim(playerSelf);
    }
}
