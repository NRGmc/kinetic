package com.kinetic.client.compat;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;

/**
 * 在 KINETIC 替换玩家渲染时补齐 GD656Peek 的可见侧倾。
 *
 * <p>GD656Peek 0.1.1 在检测到 PlayerAnimator 时会放弃自己在 {@code RenderPlayerEvent.Pre}
 * 里的整体侧倾，转而注册一条 PlayerAnimator 动画。KINETIC 用 GeckoLib 风格的自定义模型
 * 渲染玩家，不消费这条原版人形模型动画，所以会出现"命中箱倾斜但画面里人物不倾斜"。
 * 这里在 KINETIC 真正接管渲染时补上 GD656Peek 原来的同一条 PoseStack 变换；若 GD656Peek
 * 已经施加 legacy 变换（没有 PlayerAnimator 或关闭 betterPeekModel），则不重复施加。
 *
 * <p>只在渲染线程读取 GD656Peek 的客户端公开静态 getter，不写其状态，也不硬依赖其类。
 */
public final class Gd656PeekRenderCompat {
    private static final String HANDLER_CLASS = "org.mods.gd656peek.client.PeekHandler";
    private static final String ANIMATOR_BRIDGE_CLASS = "org.mods.gd656peek.client.PlayerAnimatorBridge";

    private static volatile boolean initialised;
    private static volatile boolean available;
    private static Method renderAngle;
    private static Method suppressLegacy;

    private Gd656PeekRenderCompat() {
    }

    private static boolean initialise() {
        if (!initialised) {
            synchronized (Gd656PeekRenderCompat.class) {
                if (!initialised) {
                    try {
                        ClassLoader loader = Gd656PeekRenderCompat.class.getClassLoader();
                        Class<?> handler = Class.forName(HANDLER_CLASS, false, loader);
                        Class<?> bridge = Class.forName(ANIMATOR_BRIDGE_CLASS, false, loader);
                        renderAngle = handler.getMethod("getRenderAngleForPlayer", Player.class, float.class);
                        suppressLegacy = bridge.getMethod("shouldSuppressLegacyTransform", Player.class);
                        available = true;
                    } catch (Throwable ignored) {
                        renderAngle = null;
                        suppressLegacy = null;
                        available = false;
                    }
                    initialised = true;
                }
            }
        }
        return available;
    }

    /**
     * GD656Peek 若已经自己施加了整体侧倾，则什么都不做；只有它因 PlayerAnimator 路径
     * 主动跳过 legacy 变换时，才由 KINETIC 的自定义玩家渲染补上同一变换。
     */
    public static void applyMissingLegacyTilt(PoseStack poseStack, Player player, float partialTick) {
        if (!initialise() || poseStack == null || player == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        // 与 GD656Peek 自己的 onRenderPlayerPre 一样：本地第一人称不施加身体侧倾。
        if (minecraft.options.getCameraType().isFirstPerson() && player == minecraft.player) {
            return;
        }
        try {
            boolean suppressed = (Boolean) suppressLegacy.invoke(null, player);
            if (!suppressed) {
                // GD656Peek 的 legacy 变换已在更早的默认优先级监听器中施加。
                return;
            }
            float angle = ((Number) renderAngle.invoke(null, player, partialTick)).floatValue();
            if (!Float.isFinite(angle) || Math.abs(angle) <= 1.0e-4F) {
                return;
            }
            float bodyYaw = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
            poseStack.mulPose(Axis.YP.rotationDegrees(-bodyYaw));
            poseStack.mulPose(Axis.ZP.rotationDegrees(angle));
            poseStack.translate((float) (0.01D * angle), 0.0F, 0.0F);
            poseStack.mulPose(Axis.YP.rotationDegrees(bodyYaw));
        } catch (Throwable ignored) {
            // GD656Peek 版本或配置不匹配时保持 KINETIC 自己已有的渲染结果。
        }
    }
}
