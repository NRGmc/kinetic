package com.kinetic.client.animation.molang;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CtrlBinding's run slot must use the shared movement fact source for remote players. */
class CtrlBindingSprintFactTest {
    @Test
    void runUsesMovementFactsInsteadOfRawClientEntityState() throws Exception {
        String text = Files.readString(
                Path.of("src/main/java/com/kinetic/client/animation/molang/CtrlBinding.java"),
                StandardCharsets.UTF_8);
        assertTrue(text.contains("MovementFacts.isSprinting(entity, ctx.animationEvent())"),
                "run 必须使用 MovementFacts：远端玩家按逐 tick 位移测量，本地玩家仍读实体状态");
        assertFalse(text.contains("entity.onGround() && entity.isSprinting()"),
                "不能继续直接读远端实体的 isSprinting()");
    }
}
