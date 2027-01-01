package com.kinetic.hitbox;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * KINETIC 自己的服务端玩家最终姿态历史。
 *
 * <p>TaCZ 可选适配启用时，每个服务端玩家 tick 的 END LOWEST（ParCool 等模组写
 * {@code Pose} 之后）由 {@link PlayerHitPoseClock} 记录一份最终服务端状态。这里不镜像 TaCZ 的历史下标、
 * 固定 AABB 或死亡生命周期，也不拿 TaCZ 的私有历史做对账；命中形状只依赖 KINETIC
 * 自己记录的样本。死亡、旁观、登出与 PlayerEvent.Clone 都会清空历史，服务端重生后新玩家从空历史开始，
 * 从当前姿态重新累积。
 *
 * <p>历史用于按玩家延迟取最近的姿态形状；样本不足时按现存样本夹到最近
 * （{@link #at}），命中解析在样本缺失或姿态不受支持时再回退当前实时姿态。样本
 * 的位置和 AABB 是该 tick 的最终值，速度取相邻 KINETIC 样本的位置差。
 */
public final class PlayerPoseHistory {
    private static final Map<Player, LinkedList<HitPoseSample>> SAMPLES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile int capacity = 20;

    private PlayerPoseHistory() {
    }

    public static void capacity(int samples) {
        capacity = Math.max(1, samples);
    }

    /**
     * 记录当前服务端最终姿态。调用方必须已经处理完本 tick 的所有姿态/动画状态
     * （{@link PlayerHitPoseClock} 在 END LOWEST 调用）。
     */
    public static void recordCurrent(Player player) {
        LinkedList<HitPoseSample> samples = SAMPLES.get(player);
        Vec3 previous = samples == null || samples.isEmpty()
                ? null : samples.getFirst().position();
        HitPoseSample sample = HitPoseFactory.liveForHistory(player, previous);
        if (sample == null) {
            return;
        }
        if (samples == null) {
            samples = new LinkedList<>();
            SAMPLES.put(player, samples);
        }
        samples.addFirst(sample);
        while (samples.size() > capacity) {
            samples.removeLast();
        }
    }

    /** 取延迟对应下标；样本不足时夹到现存范围。 */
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
