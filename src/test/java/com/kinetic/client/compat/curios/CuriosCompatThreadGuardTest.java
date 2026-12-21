package com.kinetic.client.compat.curios;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Curios 查询的线程护栏。
 *
 * <p>{@code CuriosApi} 返回的 {@code ItemStackHandler} 不是线程安全的。动画 worker 必须读取
 * 提交前在渲染线程捕获的不可变快照，而不是直接访问 Curios；渲染线程本身仍可实时查询。
 */
class CuriosCompatThreadGuardTest {
    private static final Path SOURCE =
            Path.of("src/main/java/com/kinetic/client/compat/curios/CuriosCompat.java");
    private static final Path ENTITY_SOURCE =
            Path.of("src/main/java/com/kinetic/client/entity/CustomEntity.java");

    @Test
    void everyQueryUsesLiveAccessOnRenderThreadAndSnapshotOffThread() throws Exception {
        String text = Files.readString(SOURCE, StandardCharsets.UTF_8);
        for (String signature : new String[]{
                "hasAnyItemEquipped(LivingEntity entity, String slotType, ReferenceOpenHashSet<Item> items)",
                "hasAnyItemEquippedWithAnyTag(LivingEntity entity, String slotType, List<TagKey<Item>> tags)",
                "hasAnyItemEquippedWithAllTag(LivingEntity entity, String slotType, List<TagKey<Item>> tags)"}) {
            int start = text.indexOf(signature);
            assertTrue(start > 0, "找不到 " + signature);
            String body = text.substring(start, Math.min(text.length(), start + 900));
            assertTrue(body.contains("onRenderThread()"),
                    signature + " 必须区分渲染线程与 worker");
            assertTrue(body.contains("snapshotFor(entity)"),
                    signature + " 在非渲染线程必须读取快照，不能直接访问 Curios");
            assertTrue(body.contains("snapshot.hasAny") || body.contains("snapshot.hasAnyTag")
                            || body.contains("snapshot.hasAllTags"),
                    signature + " 必须用快照匹配并返回结果");
        }
    }

    @Test
    void snapshotCaptureRequiresRenderThreadAndIsHookedBeforeWorkerSubmit() throws Exception {
        String text = Files.readString(SOURCE, StandardCharsets.UTF_8);
        int capture = text.indexOf("public static void captureSnapshot(LivingEntity entity)");
        assertTrue(capture > 0, "必须保留 captureSnapshot");
        String captureBody = text.substring(capture, Math.min(text.length(), capture + 240));
        assertTrue(captureBody.contains("onRenderThread()"),
                "captureSnapshot 只能在渲染线程访问 Curios");

        String entityText = Files.readString(ENTITY_SOURCE, StandardCharsets.UTF_8);
        int begin = entityText.indexOf("public void beginAsyncUpdate");
        assertTrue(begin > 0, "找不到 beginAsyncUpdate");
        String asyncBody = entityText.substring(begin, Math.min(entityText.length(), begin + 700));
        int captureCall = asyncBody.indexOf("CuriosCompat.captureSnapshot");
        int submit = asyncBody.indexOf("ThreadTools.submit");
        assertTrue(captureCall > 0, "beginAsyncUpdate 必须在提交 worker 前捕获 Curios 快照");
        assertTrue(submit > captureCall, "快照捕获必须发生在 ThreadTools.submit 之前");
    }

    @Test
    void threadProbeFailsOpenSoOfflineTestsKeepTheOldBehaviour() throws Exception {
        String text = Files.readString(SOURCE, StandardCharsets.UTF_8);
        int probe = text.indexOf("private static boolean onRenderThread()");
        assertTrue(probe > 0, "必须保留 onRenderThread()");
        String body = text.substring(probe, Math.min(text.length(), probe + 400));
        assertTrue(body.contains("catch (Throwable"),
                "无 GL 上下文（离线单测）时 RenderSystem 不可用，必须兜住");
        assertTrue(body.contains("return true;"),
                "探测失败时必须放行（保持原有行为），不能把 curios 条件静默关掉");
    }
}
