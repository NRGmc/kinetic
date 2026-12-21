package com.kinetic.client.animation.molang.functions;

import com.kinetic.client.animation.molang.struct.Vec3fStruct;
import com.kinetic.geckolib3.core.processor.BoneView;
import org.jetbrains.annotations.NotNull;

public final class BoneAbsolutePivot extends BoneParamFunction {
    @Override
    protected Vec3fStruct getParam(@NotNull BoneView bone) {
        return new BonePivotStruct(bone);
    }

    private static final class BonePivotStruct extends Vec3fStruct {
        private final BoneView bone;

        public BonePivotStruct(BoneView bone) {
            this.bone = bone;
        }

        @Override
        protected float getX() {
            return bone.getPivotX();
        }

        @Override
        protected float getY() {
            return bone.getPivotY();
        }

        @Override
        protected float getZ() {
            return bone.getPivotZ();
        }
    }
}
