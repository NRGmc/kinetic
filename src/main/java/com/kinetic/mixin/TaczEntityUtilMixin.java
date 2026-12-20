package com.kinetic.mixin;

import com.kinetic.hitbox.HitShapeProbe;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.TaczGunPoseProvider;
import com.kinetic.hitbox.TaczHitResolver;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * TaCZ 玩家命中：按 TaCZ 的 ping 下标取同一历史姿态样本，再重算最近目标与穿透顺序。
 * 样本缺失、候选超预算或任何异常都保留 TaCZ 原结果，不提交半改状态。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil", remap = false)
public class TaczEntityUtilMixin {
    static {
        TaczGunPoseProvider.register();
    }

    @Inject(method = "findEntityOnPath", at = @At("TAIL"), cancellable = true, require = 0)
    private static void kinetic$shapePhase(Projectile projectile, Vec3 start, Vec3 end,
                                           CallbackInfoReturnable<Object> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            Object resolved = TaczHitResolver.single(projectile, start, end, cir.getReturnValue());
            if (resolved != cir.getReturnValue()) {
                cir.setReturnValue(resolved);
            }
        } catch (Exception failure) {
            kinetic$warnOnce("single-target historical shape phase", failure);
        }
    }

    @Inject(method = "findEntitiesOnPath", at = @At("TAIL"), cancellable = true, require = 0)
    private static void kinetic$shapePhaseMulti(Projectile projectile, Vec3 start, Vec3 end,
                                                CallbackInfoReturnable<List<?>> cir) {
        if (HitShapeToggle.disabled || cir.getReturnValue() == null) {
            return;
        }
        try {
            @SuppressWarnings({"unchecked", "rawtypes"})
            var resolved = TaczHitResolver.multi(projectile, start, end,
                    (List) cir.getReturnValue());
            if (resolved != cir.getReturnValue()) {
                cir.setReturnValue(resolved);
            }
        } catch (Exception failure) {
            kinetic$warnOnce("multi-target historical shape phase", failure);
        }
    }

    private static boolean warned;

    private static void kinetic$warnOnce(String what, Exception failure) {
        HitShapeProbe.lastError = failure.toString();
        if (!warned) {
            warned = true;
            org.apache.logging.log4j.LogManager.getLogger("kinetic").warn(
                    "[KINETIC] TaCZ historical shape phase failed at {} — keeping original TaCZ hits",
                    what, failure);
        }
    }
}
