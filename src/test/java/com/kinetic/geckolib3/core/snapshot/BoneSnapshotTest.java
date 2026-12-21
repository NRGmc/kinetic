package com.kinetic.geckolib3.core.snapshot;

import com.kinetic.geckolib3.core.processor.BoneView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoneSnapshotTest {
    @Test
    void copyFromKeepsOwnAndChildVisibilityChannelsSeparate() {
        var bone = new StubBone(false, true);

        var snapshot = new BoneSnapshot(bone);

        assertFalse(snapshot.hidden, "own cube visibility must not inherit the children channel");
        assertTrue(snapshot.childrenHidden);
    }

    @Test
    void copyFromReadsOwnVisibilityIndependently() {
        var snapshot = new BoneSnapshot(new StubBone(true, false));

        assertTrue(snapshot.hidden);
        assertFalse(snapshot.childrenHidden);
    }

    private static final class StubBone implements BoneView {
        private final boolean cubesHidden;
        private final boolean childrenHidden;

        private StubBone(boolean cubesHidden, boolean childrenHidden) {
            this.cubesHidden = cubesHidden;
            this.childrenHidden = childrenHidden;
        }

        @Override
        public String getName() {
            return "test";
        }

        @Override
        public int getPooledName() {
            return 1;
        }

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
        public float getPivotX() { return 0; }

        @Override
        public float getPivotY() { return 0; }

        @Override
        public float getPivotZ() { return 0; }

        @Override
        public boolean areCubesHidden() {
            return cubesHidden;
        }

        @Override
        public boolean areChildrenHidden() {
            return childrenHidden;
        }
    }
}
