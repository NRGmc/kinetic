package com.kinetic.geckolib3.model.provider.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityModelDataTest {
    private static final float THRESHOLD = 0.15F;

    @Test
    void movingUsesMagnitudeInsteadOfTheSignedValue() {
        assertFalse(EntityModelData.movingFromLimbSwing(0F, THRESHOLD));
        assertFalse(EntityModelData.movingFromLimbSwing(0.10F, THRESHOLD));
        assertFalse(EntityModelData.movingFromLimbSwing(-0.10F, THRESHOLD));
        assertFalse(EntityModelData.movingFromLimbSwing(THRESHOLD, THRESHOLD));
        assertFalse(EntityModelData.movingFromLimbSwing(-THRESHOLD, THRESHOLD));

        assertTrue(EntityModelData.movingFromLimbSwing(0.16F, THRESHOLD));
        assertTrue(EntityModelData.movingFromLimbSwing(-0.16F, THRESHOLD));
    }
}
