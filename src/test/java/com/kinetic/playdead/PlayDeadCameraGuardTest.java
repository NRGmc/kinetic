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
}
