package com.kinetic.mixin;

import com.kinetic.hitbox.TaczBulletSpawn;
import com.tacz.guns.resource.pojo.data.gun.BulletData;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** TaCZ 1.2.0 把子弹放在半 tick 旧位置；移动时因此从身体侧后方出弹。改为服务端当前眼位。 */
@Pseudo
@Mixin(targets = "com.tacz.guns.entity.EntityKineticBullet", remap = false)
public class TaczBulletSpawnMixin {
    @Shadow
    private Vec3 startPos;

    @Inject(method = "<init>(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/resources/ResourceLocation;"
            + "Lnet/minecraft/resources/ResourceLocation;ZLcom/tacz/guns/resource/pojo/data/gun/GunData;"
            + "Lcom/tacz/guns/resource/pojo/data/gun/BulletData;)V",
            at = @At("TAIL"), require = 0)
    private void kinetic$useCurrentEyePosition(EntityType<? extends Projectile> type, Level world,
                                                LivingEntity shooter, ItemStack gunItem,
                                                ResourceLocation ammoId, ResourceLocation gunId,
                                                ResourceLocation gunDisplayId, boolean tracer,
                                                GunData gunData, BulletData bulletData, CallbackInfo ci) {
        Vec3 current = TaczBulletSpawn.currentEyePosition(shooter);
        ((Projectile) (Object) this).setPos(current.x, current.y, current.z);
        // startPos 还参与 TaCZ 的距离伤害衰减，必须与修正后的实体起点一致。
        this.startPos = current;
    }
}
