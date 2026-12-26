package com.kinetic.capability;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayDeadCapabilityTest {
    @Test
    void allowedDefaultsFalseAndMissingTagStaysFalse() {
        var capability = new PlayDeadCapability();
        assertFalse(capability.isAllowed());
        capability.deserializeNBT(new CompoundTag());
        assertFalse(capability.isAllowed());
    }

    @Test
    void onlyPermissionIsPersistedAndCloneResetsTransientState() {
        var source = new PlayDeadCapability();
        source.setAllowed(true);
        source.setPhase(PlayDeadCapability.Phase.RAGDOLL);
        source.setNextToggleTick(12345L);

        CompoundTag tag = source.serializeNBT();
        assertTrue(tag.getBoolean("allowed"));
        assertFalse(tag.contains("phase"));
        assertFalse(tag.contains("nextToggleTick"));

        var clone = new PlayDeadCapability();
        clone.deserializeNBT(tag);
        assertTrue(clone.isAllowed());
        assertTrue(clone.phase() == PlayDeadCapability.Phase.ALIVE);
        assertTrue(clone.nextToggleTick() == 0L);

        var copy = new PlayDeadCapability();
        copy.copyPermissionFrom(source);
        assertTrue(copy.isAllowed());
        assertTrue(copy.phase() == PlayDeadCapability.Phase.ALIVE);
        assertTrue(copy.nextToggleTick() == 0L);
    }
}
