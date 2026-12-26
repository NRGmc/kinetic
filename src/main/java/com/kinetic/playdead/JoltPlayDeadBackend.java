package com.kinetic.playdead;

import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.JobSystemSingleThreaded;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TempAllocatorImpl;
import com.kinetic.Kinetic;
import com.kinetic.client.playerragdoll.ServerRagdollWorld;
import com.raiiiden.zarith.core.jolt.ZarithJolt;

/** 只在确认服务端装有 Zarith 后由 {@link PlayDeadEngine} 调用的 Jolt 实现。 */
final class JoltPlayDeadBackend {
    private static TempAllocator allocator;
    private static JobSystem jobSystem;
    private static boolean failed;

    private JoltPlayDeadBackend() {
    }

    static PlayDeadSimulation create(float[] anchorX, float[] anchorY, float[] anchorZ,
                                     float[] positions, float[] rotations) {
        if (failed) {
            return null;
        }
        try {
            ZarithJolt.load();
            if (!ZarithJolt.isReady()) {
                Kinetic.LOGGER.warn("[play dead] Zarith Jolt is not ready: {}",
                        ZarithJolt.failureReason());
                failed = true;
                return null;
            }
            if (allocator == null) {
                allocator = new TempAllocatorImpl(16 << 20);
            }
            if (jobSystem == null) {
                jobSystem = new JobSystemSingleThreaded(2048);
            }
            return new Session(anchorX, anchorY, anchorZ, positions, rotations);
        } catch (Throwable failure) {
            Kinetic.LOGGER.warn("[play dead] could not initialize Jolt ragdoll", failure);
            failed = true;
            return null;
        }
    }

    private static final class Session implements PlayDeadSimulation {
        private final ServerRagdollWorld world;

        private Session(float[] anchorX, float[] anchorY, float[] anchorZ,
                        float[] positions, float[] rotations) {
            this.world = new ServerRagdollWorld(anchorX, anchorY, anchorZ,
                    positions, rotations, allocator, jobSystem);
        }

        @Override
        public void step(float seconds) {
            world.step(seconds);
        }

        @Override
        public void read() {
            world.read();
        }

        @Override
        public float[] positions() {
            return world.positions();
        }

        @Override
        public float[] rotations() {
            return world.rotations();
        }

        @Override
        public boolean allAsleep() {
            return world.allAsleep();
        }

        @Override
        public float maxLinearSpeed() {
            return world.maxLinearSpeed();
        }

        @Override
        public float maxAngularSpeed() {
            return world.maxAngularSpeed();
        }

        @Override
        public void close() {
            world.close();
        }
    }
}
