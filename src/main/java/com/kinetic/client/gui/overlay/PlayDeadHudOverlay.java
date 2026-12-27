package com.kinetic.client.gui.overlay;

import com.kinetic.client.input.PlayDeadKey;
import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import com.kinetic.proto.network.PlayDeadPhase;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/**
 * 装死期间的屏幕提示：显示当前绑定的起身热键，让玩家知道如何站起来。
 *
 * <p>热键名直接用 {@link PlayDeadKey#PLAY_DEAD_KEY} 的当前绑定，所以玩家在
 * Minecraft“按键配置”里改了键位，提示文字会跟着更新。
 */
public final class PlayDeadHudOverlay implements IGuiOverlay {
    @Override
    public void render(ForgeGui gui, GuiGraphics graphics, float partialTick,
                       int screenWidth, int screenHeight) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.options.hideGui) {
            return;
        }
        PlayDeadPhase phase = ClientPlayDeadRagdolls.localPhase();
        if (phase == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE) {
            return;
        }
        Component key = PlayDeadKey.PLAY_DEAD_KEY.getTranslatedKeyMessage();
        String keyName = key.getString();
        // 起身动画中热键已经不能打断，只提示正在起身。
        Component line = phase == PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING
                ? Component.translatable("kinetic.playdead.hud.getting_up")
                : Component.translatable("kinetic.playdead.hud.prompt", keyName);
        Font font = gui.getFont();
        int textWidth = font.width(line);
        int x = (screenWidth - textWidth) / 2;
        // 放在快捷栏上方、经验条/饥饿值图标再上面一点，避开准星和状态栏。
        int y = screenHeight - 78;
        graphics.fill(x - 8, y - 4, x + textWidth + 8, y + 12, 0x70101010);
        graphics.drawString(font, line, x, y, 0xFFFFFF, true);
    }
}
