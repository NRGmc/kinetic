package com.kinetic.client.input;

import com.kinetic.Kinetic;
import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import com.kinetic.util.InputCheckUtil;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(value = Dist.CLIENT)
public final class PlayDeadKey {
    public static final KeyMapping PLAY_DEAD_KEY = new KeyMapping(
            "key.kinetic.play_dead.desc", KeyConflictContext.IN_GAME, KeyModifier.ALT,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "key.category.kinetic");

    private PlayDeadKey() {
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onKey(InputEvent.Key event) {
        if (!Kinetic.isAvailable() || !InputCheckUtil.isInGame()) {
            return;
        }
        if (event.getAction() == GLFW.GLFW_PRESS
                && InputCheckUtil.keyIsMatch(event, PLAY_DEAD_KEY)) {
            ClientPlayDeadRagdolls.requestFromHotkey();
        }
    }
}
