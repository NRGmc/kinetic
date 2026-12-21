package com.kinetic.client.renderer.layer;

import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomPlayerItemInHandLayerTest {
    private static final Path SOURCE = Path.of(
            "src/main/java/com/kinetic/client/renderer/layer/CustomPlayerItemInHandLayer.java");

    @Test
    void thirdPersonDisplayContextFollowsTheArm() {
        assertEquals(ItemDisplayContext.THIRD_PERSON_LEFT_HAND,
                CustomPlayerItemInHandLayer.thirdPersonDisplayContext(HumanoidArm.LEFT));
        assertEquals(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                CustomPlayerItemInHandLayer.thirdPersonDisplayContext(HumanoidArm.RIGHT));
    }

    @Test
    void offhandBranchUsesTheOffhandItemAndLeftArm() throws Exception {
        String text = Files.readString(SOURCE, StandardCharsets.UTF_8);
        assertTrue(text.contains("renderArmWithItem(entityLivingBaseIn, offhandItem,"),
                "普通副手必须传入副手物品");
        assertTrue(text.contains("HumanoidArm.LEFT, renderData"),
                "普通副手必须使用左臂/左手 locator");
        assertFalse(text.contains("renderArmWithItem(entityLivingBaseIn, mainHandItem,\n                                           ItemDisplayContext.THIRD_PERSON_RIGHT_HAND"),
                "不要再把主手参数传给副手分支");
    }
}
