package com.kinetic.client.animation.molang.functions;

import com.kinetic.client.animation.molang.KineticBinding;
import com.kinetic.geckolib3.core.molang.util.StringPool;
import com.kinetic.geckolib3.core.processor.BoneView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class BoneAbsolutePivotTest {
    private static final int X = StringPool.computeIfAbsent("x");
    private static final int Y = StringPool.computeIfAbsent("y");
    private static final int Z = StringPool.computeIfAbsent("z");

    @Test
    void returnsTheBoneModelSpacePivot() {
        var value = new BoneAbsolutePivot().getParam(new StubBone(2F, 26.75F, -1F));

        assertEquals(2F, value.getProperty(X));
        assertEquals(26.75F, value.getProperty(Y));
        assertEquals(-1F, value.getProperty(Z));
    }

    @Test
    void bindingExposesCurrentAndLegacyNames() throws Exception {
        var binding = KineticBinding.INSTANCE.get();
        var current = binding.getProperty("bone_pivot_abs");
        var legacy = binding.getProperty("bone_absolute_pivot");

        assertNotNull(current);
        assertNotNull(legacy);
        assertSame(current, legacy);
    }

    private static final class StubBone implements BoneView {
        private final float pivotX;
        private final float pivotY;
        private final float pivotZ;

        private StubBone(float pivotX, float pivotY, float pivotZ) {
            this.pivotX = pivotX;
            this.pivotY = pivotY;
            this.pivotZ = pivotZ;
        }

        @Override
        public String getName() { return "test"; }

        @Override
        public int getPooledName() { return 1; }

        @Override
        public float getPositionX() { return 0; }

        @Override
        public float getPositionY() { return 0; }

        @Override
        public float getPositionZ() { return 0; }

        @Override
        public float getInitialRotationX() { return 0; }

        @Override
        public float getInitialRotationY() { return 0; }

        @Override
        public float getInitialRotationZ() { return 0; }

        @Override
        public float getScaleX() { return 1; }

        @Override
        public float getScaleY() { return 1; }

        @Override
        public float getScaleZ() { return 1; }

        @Override
        public float getRotationX() { return 0; }

        @Override
        public float getRotationY() { return 0; }

        @Override
        public float getRotationZ() { return 0; }

        @Override
        public float getPivotX() { return pivotX; }

        @Override
        public float getPivotY() { return pivotY; }

        @Override
        public float getPivotZ() { return pivotZ; }

        @Override
        public boolean areCubesHidden() { return false; }

        @Override
        public boolean areChildrenHidden() { return false; }
    }
}
