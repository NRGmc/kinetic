package com.kinetic.hitbox;

import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/**
 * 装死布娃娃命中形状的提供口。
 *
 * <p>命中层不依赖 Jolt/布娃娃实现；服务端装死服务注册一个提供者，按玩家与采样 tick
 * 返回由服务端权威刚体直接生成的 {@link HitRig}。没有提供者时调用方按现有规则回退 AABB。
 */
public final class PlayDeadHitRigProvider {
    public interface Provider {
        @Nullable
        HitRig rig(Player player, long tick);
    }

    private static volatile Provider provider;

    private PlayDeadHitRigProvider() {
    }

    public static void install(Provider value) {
        provider = value;
    }

    @Nullable
    public static HitRig rig(Player player, long tick) {
        Provider current = provider;
        return current == null ? null : current.rig(player, tick);
    }
}
