package com.kinetic.hitbox;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedList;
import java.util.Map;
import java.util.WeakHashMap;

/** 与 TaCZ HitboxHelper.onPlayerTick 同点采样的有界姿态历史。仅服务端线程访问。 */
public final class PlayerPoseHistory {
    private static final Map<Player, LinkedList<HitPoseSample>> SAMPLES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile int capacity = 20;

    private PlayerPoseHistory() {
    }

    public static void capacity(int samples) {
        capacity = Math.max(1, samples);
    }

    /** 在 TaCZ 更新它自己的三个队列之后调用；dead 玩家按同一规则清空。 */
    public static void capture(Player player) {
        if (player.isDeadOrDying()) {
            SAMPLES.remove(player);
            return;
        }
        LinkedList<HitPoseSample> previous = SAMPLES.get(player);
        Vec3 velocity = previous == null || previous.isEmpty() ? Vec3.ZERO
                : player.position().subtract(previous.getFirst().position());
        HitPoseSample live = HitPoseFactory.live(player);
        HitPoseSample sample = new HitPoseSample(live.tick(), live.position(), velocity,
                live.bodyYaw(), live.renderYaw(), live.headYaw(), live.pitch(), live.pose(), live.modelId(),
                live.gunAnimation(), live.animationTime(), live.moving(), live.sprinting(),
                live.sneaking(), live.gunOverlayAnimation(), live.gunOverlayTime(),
                live.boundingBox(), live.elytra());
        LinkedList<HitPoseSample> samples = previous;
        if (samples == null) {
            samples = new LinkedList<>();
            SAMPLES.put(player, samples);
        }
        samples.addFirst(sample);
        while (samples.size() > capacity) {
            samples.removeLast();
        }
    }

    /** 与 HitboxHelper.getBoundingBox/getVelocity 相同的 ping-tick 下标语义。 */
    @Nullable
    public static HitPoseSample at(Player player, int pingTicks) {
        LinkedList<HitPoseSample> samples = SAMPLES.get(player);
        if (samples == null || samples.isEmpty()) {
            return null;
        }
        int index = Math.max(0, Math.min(pingTicks, samples.size() - 1));
        return samples.get(index);
    }

    @Nullable
    public static HitPoseSample live(Player player) {
        return HitPoseFactory.live(player);
    }

    public static void clear(Player player) {
        SAMPLES.remove(player);
    }

    public static int queuedSamples(Player player) {
        LinkedList<HitPoseSample> samples = SAMPLES.get(player);
        return samples == null ? 0 : samples.size();
    }
}
