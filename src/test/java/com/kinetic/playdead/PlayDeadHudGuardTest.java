package com.kinetic.playdead;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 装死 HUD 字幕必须显示当前热键绑定，并随玩家在“按键配置”中改键更新。 */
class PlayDeadHudGuardTest {
    private static final Path HUD = Path.of(
            "src/main/java/com/kinetic/client/gui/overlay/PlayDeadHudOverlay.java");
    private static final Path SETUP = Path.of(
            "src/main/java/com/kinetic/client/event/ClientSetupEvent.java");

    @Test
    void hudShowsLiveKeyBindingAndIsRegistered() throws Exception {
        String hud = Files.readString(HUD, StandardCharsets.UTF_8);
        assertTrue(hud.contains("PLAY_DEAD_KEY.getTranslatedKeyMessage()"),
                "HUD 必须读取热键的当前绑定，改键后提示跟着更新");
        assertTrue(hud.contains("kinetic.playdead.hud.prompt"),
                "HUD 使用可翻译的“按 <热键> 站起”提示");
        assertTrue(hud.contains("localPhase()"), "只有本地玩家装死/起身期间才显示 HUD");
        String setup = Files.readString(SETUP, StandardCharsets.UTF_8);
        assertTrue(setup.contains("kinetic_play_dead_hud") && setup.contains("PlayDeadHudOverlay"),
                "HUD overlay 必须注册到 Forge GUI overlay 事件");
    }
}
