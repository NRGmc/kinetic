package com.kinetic.hitbox;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/** TaCZ 子弹起点的唯一坐标约定：服务端当前实体中心 + 当前眼高。 */
public final class TaczBulletSpawn {
    private TaczBulletSpawn() {
    }

    public static Vec3 currentEyePosition(LivingEntity shooter) {
        return position(shooter.getX(), shooter.getY(), shooter.getZ(), shooter.getEyeHeight());
    }

    static Vec3 position(double x, double y, double z, float eyeHeight) {
        return new Vec3(x, y + eyeHeight, z);
    }
}
