package com.kinetic.client.animation.molang.variable;

import com.kinetic.geckolib3.core.molang.context.IContext;
import com.kinetic.geckolib3.core.util.MathUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

public class MoveInputVariable {
    public static double getVertical(IContext<Entity> context) {
        Entity entity = context.entity();
        float partialTick = context.animationEvent().getPartialTick();
        var delta = context.animatableEntity().getStateTracker().getPositionDelta();
        return forward(delta.x, delta.z, entity.getViewYRot(partialTick));
    }

    public static double getHorizontal(IContext<Entity> context) {
        Entity entity = context.entity();
        float partialTick = context.animationEvent().getPartialTick();
        var delta = context.animatableEntity().getStateTracker().getPositionDelta();
        return strafe(delta.x, delta.z, entity.getViewYRot(partialTick));
    }

    /**
     * Forward/backward component of a horizontal displacement relative to the view yaw.
     * Used as a displacement-derived replacement for the server-side input axes on remote players.
     */
    static double forward(double x, double z, float viewYRot) {
        var relative = relativeAngles(x, z, viewYRot);
        return relative == null ? 0 : Mth.cos(MathUtil.degreesToRadians(relative));
    }

    /** Right/left component of a horizontal displacement relative to the view yaw. */
    static double strafe(double x, double z, float viewYRot) {
        var relative = relativeAngles(x, z, viewYRot);
        return relative == null ? 0 : Mth.sin(MathUtil.degreesToRadians(relative));
    }

    private static Float relativeAngles(double x, double z, float viewYRot) {
        if (Math.sqrt(x * x + z * z) < 1.0E-4) {
            return null;
        }
        float moveAngleDeg = MathUtil.radiansToDegrees((float) Mth.atan2(z, x));
        float entityYawDeg = 90 - Mth.wrapDegrees(-viewYRot);
        return Mth.wrapDegrees(moveAngleDeg - entityYawDeg);
    }
}
