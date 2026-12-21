package com.kinetic.client.animation.molang.roaming;

import com.kinetic.geckolib3.core.molang.util.StringPool;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalRoamingStructTest {
    private static final int MODEL_KEY = 7;

    @Test
    void capsDistinctNamesAtWireCapacity() {
        var struct = new LocalRoamingStruct(MODEL_KEY, new Int2FloatOpenHashMap());
        for (int i = 0; i < LocalRoamingStruct.MAX_SIZE; i++) {
            struct.putProperty(name("bounded" + i), i + 1);
        }
        assertEquals(LocalRoamingStruct.MAX_SIZE, struct.popChanges().variables.size());
        assertFalse(struct.isDirty());

        int overflowName = name("bounded-overflow");
        struct.putProperty(overflowName, 1F);

        var snapshot = struct.snapshotValues();
        assertEquals(LocalRoamingStruct.MAX_SIZE, snapshot.size());
        assertFalse(snapshot.containsKey(overflowName));
        assertFalse(struct.isDirty());
        assertTrue(struct.popChanges().variables.isEmpty());

        // Existing names remain writable and still produce a delta after the capacity is reached.
        struct.putProperty(name("bounded0"), 100F);
        assertTrue(struct.isDirty());
        var changes = struct.popChanges();
        assertEquals(1, changes.variables.size());
        assertEquals(100F, changes.variables.get(name("bounded0")));
    }

    @Test
    void zeroValuedNewNameIsStoredAndRecordedAsAChange() {
        var struct = new LocalRoamingStruct(MODEL_KEY, new Int2FloatOpenHashMap());
        int zero = name("new-zero");

        struct.putProperty(zero, 0F);

        assertTrue(struct.isDirty());
        assertTrue(struct.snapshotValues().containsKey(zero));
        var changes = struct.popChanges();
        assertEquals(1, changes.variables.size());
        assertEquals(0F, changes.variables.get(zero));
    }

    private static int name(String value) {
        return StringPool.computeIfAbsent(value);
    }
}
