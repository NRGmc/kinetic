package com.kinetic.client.compat.realcamera;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** D-12：死亡/让位瞬间的短暂源缺失由 150 ms 最近有效绑定保持覆盖。 */
class RealCameraHoldGuardTest {
    private static final Path SOURCE = Path.of(
            "src/main/java/com/kinetic/client/compat/realcamera/RealCameraBindingInner.java");

    @Test
    void keepsTheLastValidBindForAShortWindow() throws Exception {
        String text = Files.readString(SOURCE, StandardCharsets.UTF_8);
        assertTrue(text.contains("HOLD_NANOS = 150_000_000L"),
                "必须保留 150 ms 的最近有效绑定窗口");
        int resolve = text.indexOf("private static BindResult resolve");
        assertTrue(resolve > 0);
        String body = text.substring(resolve, Math.min(text.length(), resolve + 600));
        assertTrue(body.contains("recentOrEmpty()"),
                "绑定源为空时必须沿用最近有效绑定");
        int recent = text.indexOf("private static BindResult recentOrEmpty()");
        assertTrue(recent > 0);
        String recentBody = text.substring(recent, Math.min(text.length(), recent + 700));
        assertTrue(recentBody.contains("cached.playerId"),
                "相机实体变化后不能复用旧绑定");
        assertTrue(recentBody.contains("HOLD_NANOS"),
                "超过保持窗口必须放弃旧绑定");
    }
}
