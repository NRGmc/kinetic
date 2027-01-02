package com.kinetic.client.playerragdoll;

import com.kinetic.Kinetic;
import com.kinetic.geckolib3.core.util.Color;
import com.kinetic.geckolib3.geo.IGeoRenderer;
import com.kinetic.natives.render.NativeRenderer;
import com.kinetic.natives.render.RenderContextType;
import com.kinetic.network.forge.ClientProtocolGateway;
import com.kinetic.proto.network.PlayDeadFrame;
import com.kinetic.proto.network.PlayDeadPhase;
import com.kinetic.playdead.PlayDeadRecovery;
import com.kinetic.proto.network.PlayDeadState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.Input;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;

/**
 * 客户端装死表现：接收服务端装死状态与权威刚体帧，隐藏活体渲染并绘制服务端姿态。
 * 这里不依赖 Zarith/Jolt；没有 Jolt 的客户端也能看到服务端刚体，只是不能自己发起装死。
 */
@Mod.EventBusSubscriber(value = Dist.CLIENT)
public final class ClientPlayDeadRagdolls {
    private static final Map<Integer, Entry> ENTRIES = new HashMap<>();
    private static net.minecraft.client.multiplayer.ClientLevel lastLevel;

    private ClientPlayDeadRagdolls() {
    }

    private static final class Entry {
        PlayDeadPhase phase = PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE;
        int recoveryFrames;
        @Nullable PlayDeadRemoteRagdoll ragdoll;
        @Nullable PlayDeadFrame initialFrame;
        @Nullable PlayDeadFrame lastFrame;
    }

    // ------------------------------------------------------------ network entry

    public static void handleState(PlayDeadState message) {
        var player = Minecraft.getInstance().player;
        if (player == null || player.connection == null || message.subject().hasPlayerId()
                || message.phase() == PlayDeadPhase.UNRECOGNIZED) {
            return;
        }
        int entityId = message.subject().entityId();
        if (message.phase() == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE) {
            Entry removed = ENTRIES.remove(entityId);
            if (removed != null && removed.ragdoll != null) {
                removed.ragdoll.close();
            }
            return;
        }
        Entry entry = ENTRIES.computeIfAbsent(entityId, id -> new Entry());
        if (message.phase() == PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING
                && entry.phase != PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING) {
            entry.recoveryFrames = 0;
        }
        entry.phase = message.phase();
        Minecraft minecraft = Minecraft.getInstance();
        if (entry.phase != PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE && minecraft.player != null
                && entityId == minecraft.player.getId()
                && minecraft.screen != null
                && !(minecraft.screen instanceof net.minecraft.client.gui.screens.PauseScreen)) {
            // 进入/撤回装死时若开着容器或聊天，直接关掉，否则装死期间玩家仍能操作那个界面。
            minecraft.setScreen(null);
        }
    }

    public static void handleFrame(PlayDeadFrame message) {
        var player = Minecraft.getInstance().player;
        if (player == null || Minecraft.getInstance().level == null || message.subject().hasPlayerId()) {
            return;
        }
        int entityId = message.subject().entityId();
        Entry entry = ENTRIES.get(entityId);
        if (entry == null || entry.phase == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE) {
            // 控制锁只能由服务端状态建立。ALIVE 之后到达的迟到/重复帧不能再把本地
            // 玩家锁回装死；否则一次丢包或重排就会一直卡到重生。
            return;
        }
        if (entry.phase == PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING) {
            entry.recoveryFrames++;
        }
        if (message.initial()) {
            entry.initialFrame = message;
        }
        entry.lastFrame = message;
        var entity = Minecraft.getInstance().level.getEntity(entityId);
        if (entity instanceof AbstractClientPlayer clientPlayer) {
            tryApply(clientPlayer, entry);
        }
    }

    private static void tryApply(AbstractClientPlayer player, Entry entry) {
        if (entry.ragdoll == null && entry.initialFrame != null) {
            entry.ragdoll = PlayDeadRemoteRagdoll.create(player);
        }
        if (entry.ragdoll == null) {
            return;
        }
        try {
            PlayDeadFrame initial = entry.initialFrame;
            if (initial != null) {
                // 初始帧只用于建立模型命中/相机锚点，应用一次后立刻丢弃。旧实现
                // 每收到一帧都重放初始帧，导致相机在初始躺姿和最新帧之间来回插值。
                entry.ragdoll.apply(initial);
                if (entry.lastFrame == initial) {
                    entry.initialFrame = null;
                    return;
                }
            }
            if (entry.lastFrame != null) {
                entry.ragdoll.apply(entry.lastFrame);
            }
            if (initial != null) {
                entry.initialFrame = null;
            }
        } catch (RuntimeException failure) {
            Kinetic.LOGGER.debug("[play dead] remote ragdoll pose failed", failure);
            entry.ragdoll.close();
            entry.ragdoll = null;
        }
    }

    public static void clear() {
        for (Entry entry : ENTRIES.values()) {
            if (entry.ragdoll != null) {
                entry.ragdoll.close();
            }
        }
        ENTRIES.clear();
        lastLevel = null;
    }

    // ------------------------------------------------------------ lifecycle/render

    @SubscribeEvent
    public static void onRenderLiving(RenderLivingEvent.Pre<?, ?> event) {
        if (event.getEntity() instanceof Player player && isHidden(player)) {
            event.setCanceled(true);
        }
    }

    private static boolean isHidden(Player player) {
        Entry entry = ENTRIES.get(player.getId());
        return entry != null && entry.phase != PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE
                && entry.ragdoll != null;
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES
                || ENTRIES.isEmpty() || Minecraft.getInstance().level == null) {
            return;
        }
        Vec3 camera = event.getCamera().getPosition();
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        for (var iterator = ENTRIES.entrySet().iterator(); iterator.hasNext(); ) {
            var item = iterator.next();
            Entry entry = item.getValue();
            if (entry.ragdoll == null) {
                continue;
            }
            if (Minecraft.getInstance().level.getEntity(item.getKey()) == null) {
                entry.ragdoll.close();
                iterator.remove();
                continue;
            }
            draw(entry.ragdoll, event.getPoseStack(), buffers, camera);
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        var minecraft = Minecraft.getInstance();
        if (minecraft.level != lastLevel) {
            clear();
            lastLevel = minecraft.level;
        }
        if (minecraft.level == null) {
            return;
        }
        for (var entry : ENTRIES.values()) {
            if (entry.ragdoll == null && entry.initialFrame != null) {
                var entity = minecraft.level.getEntity(entry.initialFrame.subject().entityId());
                if (entity instanceof AbstractClientPlayer clientPlayer) {
                    tryApply(clientPlayer, entry);
                }
            }
        }
        LocalPlayer local = minecraft.player;
        if (local != null && isLocalLocked()) {
            local.setSprinting(false);
            local.setJumping(false);
            local.setShiftKeyDown(false);
        }
    }

    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        if (!isLocalLocked() || !(event.getEntity() instanceof LocalPlayer)) {
            return;
        }
        Input input = event.getInput();
        input.leftImpulse = 0f;
        input.forwardImpulse = 0f;
        input.up = false;
        input.down = false;
        input.left = false;
        input.right = false;
        input.jumping = false;
        input.shiftKeyDown = false;
    }

    @SubscribeEvent
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (isLocalLocked()) {
            event.setSwingHand(false);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLoggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    @SubscribeEvent
    public static void onClone(ClientPlayerNetworkEvent.Clone event) {
        clear();
    }

    // ------------------------------------------------------------ queries / hotkey

    public static boolean isLocalLocked() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        Entry entry = ENTRIES.get(player.getId());
        return entry != null && entry.phase != PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE;
    }

    public static PlayDeadPhase localPhase() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE;
        }
        Entry entry = ENTRIES.get(player.getId());
        return entry == null ? PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE : entry.phase;
    }

    public static void requestFromHotkey() {
        if (!Kinetic.isAvailable() || Minecraft.getInstance().player == null) {
            return;
        }
        PlayDeadPhase phase = localPhase();
        // 已经躺下或正在起身时都发送 EXIT；服务端重复请求只回报权威阶段，不会重新进入。
        ClientProtocolGateway.requestPlayDead(
                phase == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE);
    }

    // ------------------------------------------------------------ camera / control lock

    /** 相机绑在头部刚体上时不再渲染第一人称手臂/手持物，否则手臂会僵在屏幕前。 */
    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        if (isLocalLocked()) {
            event.setCanceled(true);
        }
    }

    /**
     * 本地玩家装死期间把相机绑定到服务端权威布娃娃的头部刚体。
     *
     * <p>位置取头部刚体位置（与命中盒同一份权威姿态）沿头部自身眼睛偏移；角度由该刚体的
     * 世界朝向反解 yaw/pitch/roll，玩家鼠标输入在装死期间已被拦截，相机不会因玩家转动而
     * 改变。头部随物理翻倒时画面随之侧倾；起身阶段同样绑定，直到状态回到 ALIVE。
     */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGH)
    public static void onCameraSetup(ViewportEvent.ComputeCameraAngles event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer local = minecraft.player;
        if (local == null || !isLocalLocked()) {
            return;
        }
        Entry entry = ENTRIES.get(local.getId());
        if (entry == null || entry.ragdoll == null) {
            return;
        }
        PlayDeadRemoteRagdoll ragdoll = entry.ragdoll;
        float partialTick = (float) event.getPartialTick();
        if (!ragdoll.applyCamera(event.getCamera(), partialTick)) {
            return;
        }
        float yaw = ragdoll.cameraYaw();
        float pitch = ragdoll.cameraPitch();
        float roll = ragdoll.cameraRoll();
        // 起身最后 6 帧把相机平滑交还给玩家自己的眼睛与视角（此时仍锁定，控制权尚未恢复）。
        // 这样 ALIVE 解绑的那一帧相机不会突然从头部视角跳到玩家视角。
        int recoveryFrames = entry.recoveryFrames;
        int handoffStart = PlayDeadRecovery.TICKS - 6;
        if (entry.phase == PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING
                && recoveryFrames >= handoffStart) {
            float progress = Math.min(1f, (recoveryFrames - handoffStart + partialTick) / 6f);
            progress = progress * progress * (3f - 2f * progress);
            Vec3 eye = local.getEyePosition(partialTick);
            Vec3 position = ragdoll.cameraPosition();
            var accessor = (com.kinetic.mixin.client.CameraAccessor) event.getCamera();
            accessor.kinetic$setPosition(new Vec3(
                    Mth.lerp(progress, position.x, eye.x),
                    Mth.lerp(progress, position.y, eye.y),
                    Mth.lerp(progress, position.z, eye.z)));
            yaw = Mth.rotLerp(progress, yaw, local.getYRot());
            pitch = Mth.lerp(progress, pitch, local.getXRot());
            roll = Mth.lerp(progress, roll, 0f);
            accessor.kinetic$setRotation(yaw, pitch);
        }
        // GameRenderer 在事件之后会调用 camera.setAnglesInternal(event.yaw/pitch)，
        // 因此必须把角度写回事件，而不是只改 Camera 字段，否则会被默认值覆盖。
        event.setYaw(yaw);
        event.setPitch(pitch);
        event.setRoll(roll);
        // 不修改 local 的 yaw/pitch：它保存着装死开始时服务端锁定的视角，起身结束、
        // 控制权恢复时正好接上；鼠标转向在锁定期间已被拦截。
    }

    // ------------------------------------------------------------ drawing

    private static void draw(PlayDeadRemoteRagdoll ragdoll, PoseStack poseStack,
                             MultiBufferSource buffers, Vec3 camera) {
        var renderState = ragdoll.renderState();
        ResourceLocation texture = ragdoll.texture();
        if (texture == null || !renderState.isValid()) {
            return;
        }
        poseStack.pushPose();
        try {
            poseStack.translate(ragdoll.anchorX() - camera.x, ragdoll.anchorY() - camera.y,
                    ragdoll.anchorZ() - camera.z);
            poseStack.scale(ragdoll.widthScale(), ragdoll.heightScale(), ragdoll.widthScale());
            boolean insideHead = cameraInsideHead(camera.x, camera.y, camera.z,
                    ragdoll.bodyPositions());
            var renderType = IGeoRenderer.entityRenderType(texture,
                    renderState.hasTranslucentVertices(), insideHead);
            int packedLight = LevelRenderer.getLightColor(Minecraft.getInstance().level,
                    BlockPos.containing(ragdoll.anchorX(), ragdoll.anchorY() + 1.0,
                            ragdoll.anchorZ()));
            NativeRenderer.render(buffers.getBuffer(renderType), poseStack.last(),
                    renderState.getNativeState(), renderState.getVertexCount(),
                    packedLight, OverlayTexture.NO_OVERLAY, Color.WHITE.getColor(),
                    RenderContextType.LEVEL);
        } finally {
            poseStack.popPose();
        }
    }

    private static boolean cameraInsideHead(double cameraX, double cameraY, double cameraZ,
                                            float[] bodyPositions) {
        double dx = cameraX - bodyPositions[2 * 3];
        double dy = cameraY - bodyPositions[2 * 3 + 1];
        double dz = cameraZ - bodyPositions[2 * 3 + 2];
        return dx * dx + dy * dy + dz * dz < 0.25;
    }
}
