package com.kinetic.client.animation.molang.variable;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MoveInputVariableTest {
    private static final double EPS = 1.0E-6;

    @Test
    void forwardAndStrafeFollowMovementRelativeToViewYaw() {
        // Yaw 0 faces +Z: moving +Z is pure forward.
        assertEquals(1.0, MoveInputVariable.forward(0, 1, 0f), EPS);
        assertEquals(0.0, MoveInputVariable.strafe(0, 1, 0f), EPS);
        // Moving -Z is pure backward.
        assertEquals(-1.0, MoveInputVariable.forward(0, -1, 0f), EPS);
        // Yaw 0 facing +Z, right is -X.
        assertEquals(0.0, MoveInputVariable.forward(-1, 0, 0f), EPS);
        assertEquals(1.0, MoveInputVariable.strafe(-1, 0, 0f), EPS);
        // Yaw -90 faces +X.
        assertEquals(1.0, MoveInputVariable.forward(1, 0, -90f), EPS);
        assertEquals(0.0, MoveInputVariable.strafe(1, 0, -90f), EPS);
    }

    @Test
    void stationaryDisplacementProducesZeroAxes() {
        assertEquals(0.0, MoveInputVariable.forward(0, 0, 0f), EPS);
        assertEquals(0.0, MoveInputVariable.strafe(0, 0, 90f), EPS);
    }
}
