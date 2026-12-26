package com.kinetic.client.playerragdoll;

import com.kinetic.Kinetic;
import com.kinetic.geckolib3.core.util.Color;
import com.kinetic.geckolib3.geo.IGeoRenderer;
import com.kinetic.natives.render.NativeRenderer;
import com.kinetic.natives.render.RenderContextType;
import com.kinetic.network.forge.ClientProtocolGateway;
import com.kinetic.proto.network.PlayDeadFrame;
import com.kinetic.proto.network.PlayDeadPhase;
import com.kinetic.proto.network.PlayDeadState;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.Input;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.MovementInputUpdateEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.jetbrains.annotations.Nullable;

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
        @Nullable PlayDeadRemoteRagdoll ragdoll;
        @Nullable PlayDeadFrame initialFrame;
        @Nullable PlayDeadFrame lastFrame;
    }

    // ------------------------------------------------------------ network entry

    public static void handleState(PlayDeadState message) {
        var player = Minecraft.getInstance().player;
        if (player == null || player.connection == null) {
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
        entry.phase = message.phase();
    }

    public static void handleFrame(PlayDeadFrame message) {
        var player = Minecraft.getInstance().player;
        if (player == null || Minecraft.getInstance().level == null) {
            return;
        }
        int entityId = message.subject().entityId();
        Entry entry = ENTRIES.computeIfAbsent(entityId, id -> new Entry());
        if (entry.phase == PlayDeadPhase.PLAY_DEAD_PHASE_ALIVE) {
            // 状态包先于帧；若状态包因重进/乱序晚到，先按装死渲染，服务端随后仍会校准。
            entry.phase = PlayDeadPhase.PLAY_DEAD_PHASE_RAGDOLL;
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
            if (entry.initialFrame != null && entry.initialFrame != entry.lastFrame) {
                entry.ragdoll.apply(entry.initialFrame);
            }
            if (entry.lastFrame != null) {
                entry.ragdoll.apply(entry.lastFrame);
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
        if (phase == PlayDeadPhase.PLAY_DEAD_PHASE_RECOVERING) {
            return;
        }
        ClientProtocolGateway.requestPlayDead(
                phase != PlayDeadPhase.PLAY_DEAD_PHASE_RAGDOLL);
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
