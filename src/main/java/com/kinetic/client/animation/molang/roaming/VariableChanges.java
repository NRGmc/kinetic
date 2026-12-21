package com.kinetic.client.animation.molang.roaming;

import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;

public class VariableChanges {
    public final long modelKey;
    public final Int2FloatOpenHashMap variables;

    public VariableChanges(long modelKey, int initSize) {
        this.modelKey = modelKey;
        this.variables = new Int2FloatOpenHashMap(initSize);
    }
}
