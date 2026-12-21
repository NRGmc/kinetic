package com.kinetic.network.forge;

import com.kinetic.geckolib3.core.molang.util.StringPool;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalPlayerStateReporterTest {
    @Test
    void wireProjectionDropsInvalidFieldsInsteadOfThrowing() {
        var values = new Int2FloatOpenHashMap();
        values.put(name("ok"), 1.5F);
        values.put(name(""), 2F);
        values.put(name("x".repeat(33)), 4F);
        values.put(name("nan"), Float.NaN);
        values.put(name("infinite"), Float.POSITIVE_INFINITY);

        assertEquals(Map.of("ok", 1.5F), LocalPlayerStateReporter.roaming(values));
    }

    @Test
    void wireProjectionIsCappedAtTheProtocolVariableLimit() {
        var values = new Int2FloatOpenHashMap();
        for (int i = 0; i < 70; i++) {
            values.put(name("capped" + i), i);
        }

        assertEquals(64, LocalPlayerStateReporter.roaming(values).size());
    }

    private static int name(String value) {
        return StringPool.computeIfAbsent(value);
    }
}
