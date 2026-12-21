package com.kinetic.client.playerragdoll;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 自研布娃娃服务的接线护栏：预算、贴图门禁、相机开关与头内裁剪。 */
class PlayerRagdollServiceGuardTest {
    private static final Path SERVICE =
            Path.of("src/main/java/com/kinetic/client/playerragdoll/PlayerRagdollService.java");
    private static final Path CAPTURE =
            Path.of("src/main/java/com/kinetic/client/playerragdoll/PlayerRagdollCapture.java");

    @Test
    void spawnBudgetCountsActiveAndPendingTogether() throws Exception {
        String text = Files.readString(SERVICE, StandardCharsets.UTF_8);
        int start = text.indexOf("private static PendingSpawn prepareSpawn");
        assertTrue(start > 0);
        String body = text.substring(start, Math.min(text.length(), start + 1200));
        assertTrue(body.contains("hasSpawnBudget(INSTANCES.size(), PENDING.size()"),
                "接纳必须把已建世界与排队死亡合计计入上限");
        assertFalse(body.contains("hasSpawnBudget(PENDING.size(), maxRagdolls()"),
                "不能只限制队列而让 active 另行接近上限");
        assertTrue(body.contains("findEvictionCandidate") || body.contains("hasEvictionCandidate"),
                "满员时必须通过淘汰最远尸体腾出空间");
    }

    @Test
    void deathCameraBindingIsDisabledByConfigBeforeResolvingAnInstance() throws Exception {
        String text = Files.readString(SERVICE, StandardCharsets.UTF_8);
        int start = text.indexOf("public static RealCameraBindSource.Source bindSource");
        assertTrue(start > 0);
        String body = text.substring(start, Math.min(text.length(), start + 260));
        assertTrue(body.contains("deathCameraBindingEnabled()"),
                "RealCamera.DeathRagdollBinding=false 必须关闭自研布娃娃绑定");
    }

    @Test
    void captureRejectsMissingTextureAndMaterializeGuardsIt() throws Exception {
        String captureText = Files.readString(CAPTURE, StandardCharsets.UTF_8);
        int capture = captureText.indexOf("static Captured capture");
        assertTrue(capture > 0);
        String captureBody = captureText.substring(capture, Math.min(captureText.length(), capture + 1800));
        assertTrue(captureBody.contains("texture == null"),
                "没有可绘制贴图时不能创建已接管尸体");
        assertTrue(captureBody.contains("return null;"));

        String serviceText = Files.readString(SERVICE, StandardCharsets.UTF_8);
        int materialize = serviceText.indexOf("private static void materialize");
        assertTrue(materialize > 0);
        String materializeBody = serviceText.substring(materialize,
                Math.min(serviceText.length(), materialize + 500));
        assertTrue(materializeBody.contains("captured.texture() == null"),
                "materialize 也必须对空贴图失败关闭");
    }

    @Test
    void selfRagdollForcesCullInsideHead() throws Exception {
        String text = Files.readString(SERVICE, StandardCharsets.UTF_8);
        int draw = text.indexOf("private static void draw(PlayerRagdollInstance");
        assertTrue(draw > 0);
        String body = text.substring(draw, Math.min(text.length(), draw + 1400));
        assertTrue(body.contains("cameraInsideHead("), "draw 必须检查相机是否在头内");
        assertTrue(body.contains("insideHead ||"), "头内强制裁剪必须并入背面裁剪开关");
    }
}
