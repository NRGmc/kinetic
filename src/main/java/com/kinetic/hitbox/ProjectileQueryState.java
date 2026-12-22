package com.kinetic.hitbox;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 一次 {@code ProjectileUtil.getEntityHitResult} 调用内的可变状态。
 *
 * <p>该方法客户端和服务端都会走，集成服务器里两个线程可以同时查询不同玩家。
 * 早先这些字段是 Mixin 类的静态字段，会互相覆盖；现在由调用线程各自持有。
 */
public final class ProjectileQueryState {
    public Entity bestEntity;
    public Vec3 bestHit;
    public double bestDistance = Double.MAX_VALUE;

    public void reset() {
        bestEntity = null;
        bestHit = null;
        bestDistance = Double.MAX_VALUE;
    }
}
