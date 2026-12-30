package com.kinetic.client.animation;

import com.kinetic.geckolib3.core.util.RateLimiter;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemoteMotionTest {
    @Test void slowWalkDoesNotSprintWhenFramesAreSkipped() {
        var state = new MovementAnimationState();
        for (int t : new int[]{0, 2, 5, 7, 13}) {
            state.updateFromPosition(true, false, t * 0.09, 0, t);
            assertFalse(state.isMeasuredSprinting());
        }
        state.updateFromPosition(true, false, 1.77, 0, 16);
        assertTrue(state.isMeasuredSprinting());
    }

    @Test void jumpUsesSimulationTicks() {
        var state = new MovementAnimationState();
        state.updateFromPosition(true, false, 0, 0, 0);
        state.updateFromPosition(false, false, 0.18, 0, 2);
        assertEquals(MovementAnimationState.JumpStyle.WALKING, state.jumpStyle());
        state.updateFromPosition(false, false, 0.4, 0, 14);
        assertEquals(13, state.airTicks());
        assertFalse(state.insideJumpArc());
    }

    @Test void isolatedCatchUpIsContinuousBoundedAndRepaid() {
        var m = new RemoteMotion();
        m.sample(1, .12, .16);
        m.sample(2, 0, 0);
        m.sample(3, .24, .32);
        assertEquals(0, m.x(0));
        double x = m.x(1), z = m.z(1);
        assertEquals(.0625, Math.hypot(x, z), 1e-8);
        assertEquals(.3375, Math.hypot(.24 + x, .32 + z), 1e-8);
        m.sample(3, .24, .32);
        assertEquals(x, m.x(1));
        m.sample(4, .12, .16);
        assertEquals(x, m.x(0));
        assertEquals(z, m.z(0));
        assertEquals(0, m.x(1));
        assertEquals(0, m.z(1));
    }

    @Test void noLagOnSteadyMotionLongStallTeleportOrReentry() {
        var m = new RemoteMotion();
        for (int i = 0; i < 20; i++) {
            m.sample(i, .2, 0);
            assertEquals(0, m.x(.5f));
        }
        for (int i = 20; i < 24; i++) m.sample(i, 0, 0);
        m.sample(24, .5, 0);
        assertEquals(0, m.x(1));
        m.sample(25, 0, 0);
        m.sample(26, 10, 0);
        assertEquals(0, m.x(1));
        m.sample(27, .2, 0);
        m.sample(28, 0, 0);
        m.sample(30, .5, 0);
        assertEquals(0, m.x(1));
    }

    @Test void recurringBurstsStayBoundedWithoutDrift() {
        var m = new RemoteMotion();
        m.sample(0, .2, 0);
        for (int i = 1; i < 100; i += 2) {
            m.sample(i, 0, 0);
            assertEquals(0, m.x(1));
            m.sample(i + 1, .4, 0);
            assertEquals(-.0625, m.x(1));
        }
        m.reset();
        assertEquals(0, m.x(.5f));
    }

    @Test void hiddenProbeOnlySchedulesDueSamples() {
        var limiter = new RateLimiter();
        limiter.setLimit(10);
        limiter.reset();
        int scheduled = 0;
        for (int i = 0; i < 600; i++) {
            float time = i / 60f;
            if (limiter.due(time, 10)) {
                assertTrue(limiter.request(time));
                scheduled++;
            }
        }
        assertEquals(100, scheduled);
    }
}
