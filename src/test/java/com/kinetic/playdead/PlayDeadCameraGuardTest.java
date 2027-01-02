package com.kinetic.playdead;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 装死相机、控制锁的接线护栏：相机必须绑定服务端头部帧，锁必须持续到起身结束。 */
class PlayDeadCameraGuardTest {
    private static final Path CLIENT = Path.of(
            "src/main/java/com/kinetic/client/playerragdoll/ClientPlayDeadRagdolls.java");
    private static final Path REMOTE = Path.of(
            "src/main/java/com/kinetic/client/playerragdoll/PlayDeadRemoteRagdoll.java");
    private static final Path SERVICE = Path.of(
            "src/main/java/com/kinetic/playdead/PlayDeadService.java");
    private static final Path MOUSE = Path.of(
            "src/main/java/com/kinetic/mixin/client/MouseHandlerMixin.java");
    private static final Path INPUT = Path.of(
            "src/main/java/com/kinetic/mixin/client/MinecraftInputMixin.java");
    private static final Path SCREEN = Path.of(
            "src/main/java/com/kinetic/mixin/client/MinecraftScreenMixin.java");

    @Test
    void cameraIsBoundToAuthoritativeHeadBodyNotPlayerRotation() throws Exception {
        String client = Files.readString(CLIENT, StandardCharsets.UTF_8);
        assertTrue(client.contains("ViewportEvent.ComputeCameraAngles"),
                "装死相机必须走高优先级的相机角度事件");
        int method = client.indexOf("onCameraSetup");
        String body = client.substring(method, Math.min(client.length(), method + 3000));
        assertTrue(body.contains("ragdoll.applyCamera(event.getCamera()"),
                "相机必须应用服务端刚体帧的头部姿态");
        assertTrue(body.contains("event.setYaw(yaw)")
                        && body.contains("event.setPitch(pitch)")
                        && body.contains("event.setRoll(roll)"),
                "yaw/pitch/roll 都必须写回事件，否则会被 GameRenderer 的 setAnglesInternal 覆盖");
        assertTrue(body.contains("ragdoll.cameraYaw()") && body.contains("ragdoll.cameraRoll()"),
                "相机角度必须来自服务端头部刚体；起身末尾再平滑交还玩家视角");

        String remote = Files.readString(REMOTE, StandardCharsets.UTF_8);
        assertTrue(remote.contains("HEADS_BODY * 3") && remote.contains("HEADS_BODY * 4"),
                "相机必须绑定头部刚体 index 2 的权威帧");
        assertTrue(remote.contains("previousPositions") && remote.contains("slerp"),
                "相机必须在 20 Hz 权威帧之间插值，避免镜头台阶");
        assertFalse(remote.contains("baseRotation).conjugate().mul(scratchA)"),
                "装死帧刚体朝向已是世界朝向，渲染不能再剥掉 baseRotation，否则与命中盒镜像");
    }

    @Test
    void controlsStayLockedThroughRecoveryAndUnlockOnlyAtAlive() throws Exception {
        String client = Files.readString(CLIENT, StandardCharsets.UTF_8);
        assertTrue(client.contains("isLocalLocked()"), "控制锁必须以本地装死状态为准");
        String mouse = Files.readString(MOUSE, StandardCharsets.UTF_8);
        assertTrue(mouse.contains("turnPlayer") && mouse.contains("isLocalLocked()"),
                "鼠标转向必须在装死去/起身期间被拦截");
        String input = Files.readString(INPUT, StandardCharsets.UTF_8);
        assertTrue(input.contains("handleKeybinds") && input.contains("isLocalLocked()"),
                "使用/攻击/背包/丢弃等原版按键必须在装死去/起身期间被拦截");
        String screen = Files.readString(SCREEN, StandardCharsets.UTF_8);
        assertTrue(screen.contains("setScreen") && screen.contains("isLocalLocked()"),
                "装死期间容器/背包界面不能被打开");
        assertTrue(screen.contains("PauseScreen"), "Esc 暂停菜单必须仍然可用");
        String service = Files.readString(SERVICE, StandardCharsets.UTF_8);
        assertTrue(service.contains("cap.phase() != PlayDeadCapability.Phase.ALIVE"),
                "服务端必须在整个装死与起身阶段保持锁定");
        int finish = service.indexOf("private static void finishRecovery");
        assertTrue(finish > 0);
        String body = service.substring(finish, Math.min(service.length(), finish + 700));
        assertTrue(body.indexOf("broadcastState(player, PlayDeadCapability.Phase.ALIVE)")
                        < body.indexOf("RECOVERY_TICKS") || body.contains("teleport("),
                "控制权只能在起身动画结束并广播 ALIVE 后恢复");
    }

    @Test
    void initialFrameIsAppliedOnceAndLateFramesCannotRelockTheClient() throws Exception {
        String client = Files.readString(CLIENT, StandardCharsets.UTF_8);
        int handleFrame = client.indexOf("public static void handleFrame");
        String handle = client.substring(handleFrame, Math.min(client.length(), handleFrame + 1600));
        assertTrue(handle.contains("ENTRIES.get(entityId)"),
                "帧必须先查已有状态，不能为未知实体创建锁定项");
        assertFalse(handle.contains("ENTRIES.computeIfAbsent"),
                "ALIVE 之后迟到的帧不能重新创建装死状态");
        assertTrue(handle.contains("entry.phase == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE"),
                "ALIVE 状态必须无视旧帧");

        int tryApply = client.indexOf("private static void tryApply");
        String apply = client.substring(tryApply, Math.min(client.length(), tryApply + 2200));
        assertTrue(apply.contains("entry.ragdoll.apply(initial)"),
                "初始帧必须用于建立捕获基准");
        assertTrue(apply.contains("entry.initialFrame = null"),
                "初始帧应用后必须丢弃，不能每帧重放");
        assertFalse(apply.contains("entry.initialFrame != entry.lastFrame"),
                "旧实现每帧同时应用初始帧和最新帧，会让相机在两种姿态间反复插值");
    }

    @Test
    void controlAndRecoveryDoNotDependOnModelSessionOrLostAlive() throws Exception {
        String clientHandler = Files.readString(
                Path.of("src/main/java/com/kinetic/network/forge/ClientPlayDeadHandler.java"),
                StandardCharsets.UTF_8);
        assertFalse(clientHandler.contains("runIfCurrent"),
                "客户端装死状态/帧不能因模型同步会话失效而被丢弃");
        String serverHandler = Files.readString(
                Path.of("src/main/java/com/kinetic/network/forge/PlayDeadHandler.java"),
                StandardCharsets.UTF_8);
        assertFalse(serverHandler.contains("ServerModelService")
                        || serverHandler.contains("runIfCurrent"),
                "玩家起身请求不属于模型同步会话，会话异常不能阻止解除控制锁");

        String service = Files.readString(SERVICE, StandardCharsets.UTF_8);
        assertTrue(service.contains("abortSession("),
                "物理/恢复异常必须有解除会话并广播 ALIVE 的兜底");
        int setAllowed = service.indexOf("public static boolean setAllowed");
        String allowed = service.substring(setAllowed, Math.min(service.length(), setAllowed + 900));
        assertTrue(allowed.contains("syncTo(serverPlayer, serverPlayer)"),
                "撤销权限时必须完整同步当前阶段，覆盖客户端残留的装死锁定");
        int finish = service.indexOf("private static void finishRecovery");
        String finishBody = service.substring(finish, Math.min(service.length(), finish + 900));
        assertTrue(finishBody.contains("catch (RuntimeException failure)"),
                "恢复收尾的传送失败不能阻止 ALIVE 广播");
    }

    @Test
    void exitingPlayDeadClearsAccumulatedMouseDeltaBeforeUnlock() throws Exception {
        String mouse = Files.readString(MOUSE, StandardCharsets.UTF_8);
        int lock = mouse.indexOf("kinetic$lockPlayDeadView");
        String body = mouse.substring(lock, Math.min(mouse.length(), lock + 1000));
        assertTrue(body.contains("accumulatedDX = accumulatedDY = 0.0"),
                "装死期间攒下的 mouse delta 不能在恢复后推动玩家视角");
        assertTrue(body.contains("lastMouseEventTime = Blaze3D.getTime()"),
                "恢复后首个鼠标 delta 不得和装死期间的累计跨度叠加");
    }
}
