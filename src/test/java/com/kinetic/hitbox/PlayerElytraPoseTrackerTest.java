package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.Vec3;

/** 服务端鞘翅变量的时间步进回归，不启动 Minecraft。 */
class PlayerElytraPoseTrackerTest {
    @Test
    void firstOrderFilterUsesThreeRenderFramesPerTickAndConverges() {
        double one = PlayerElytraPoseTracker.firstOrderStep(1);
        assertTrue(one > 0.25 && one < 0.30, "60 FPS 每 tick 约三帧，单 tick 保留率应约 0.729");
        assertTrue(PlayerElytraPoseTracker.firstOrderStep(10) > 0.95,
                "十 tick 后翼角应基本追到目标，不能像旧版一样永远不动");
    }

    @Test
    void wingTargetMirrorsVanillaElytraModelBranches() {
        assertEquals(-90.0, PlayerElytraPoseTracker.rotZTargetDegrees(
                true, false, new Vec3(1.0, 0.0, 0.0)), 1e-9,
                "平飞/上升时 f4=1，翅膀目标为 -90°");
        assertEquals(-15.0, PlayerElytraPoseTracker.rotZTargetDegrees(
                true, false, new Vec3(0.0, -0.2, 0.0)), 1e-9,
                "垂直下落时 -vy 归一化到 1，f4=0，目标为 -15°");
        double dive = PlayerElytraPoseTracker.rotZTargetDegrees(
                true, false, new Vec3(1.0, -1.0, 0.0));
        assertTrue(dive > -90.0 && dive < -15.0,
                "斜向下俯冲应在 -90° 与 -15° 之间: " + dive);
        assertEquals(-45.0, PlayerElytraPoseTracker.rotZTargetDegrees(
                false, true, Vec3.ZERO), 1e-9);
        assertEquals(-15.0, PlayerElytraPoseTracker.rotZTargetDegrees(
                false, false, Vec3.ZERO), 1e-9);
    }

    @Test
    void secondOrderSpringAcceleratesThenConverges() {
        var filter = new PlayerElytraPoseTracker.SecondOrderFilter();
        filter.reset(0.0F);
        filter.step(60.0F, 0.05F);
        float first = filter.value();
        assertTrue(first >= 0.0F && first < 60.0F,
                "输入阶跃后不能瞬间等于目标: " + first);
        for (int i = 0; i < 6; i++) {
            filter.step(60.0F, 0.05F);
        }
        float later = filter.value();
        assertTrue(later > 0.0F && later < 60.0F,
                "二阶弹簧先加速但不应一步到目标: " + later);
        for (int i = 0; i < 200; i++) {
            filter.step(60.0F, 0.05F);
        }
        assertEquals(60.0F, filter.value(), 0.5F,
                "持续输入后第二阶弹簧最终应接近目标");
        assertTrue(first <= later, "弹簧应向输入方向推进");
    }
}
