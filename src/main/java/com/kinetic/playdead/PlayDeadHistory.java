package com.kinetic.playdead;

import com.kinetic.hitbox.HitRig;
import org.jetbrains.annotations.Nullable;

/** Server-thread history: the current tick and the preceding 60 ticks, in entity-local space. */
final class PlayDeadHistory {
    private static final int WIDTH = 61;
    private final long[] ticks = new long[WIDTH];
    private final HitRig[] rigs = new HitRig[WIDTH];
    private long latestTick;

    void record(long tick, HitRig rig) {
        int slot = Math.floorMod(tick, WIDTH);
        ticks[slot] = tick;
        rigs[slot] = rig;
        latestTick = tick;
    }

    /** The geometry is frozen during sleep; the entity's translation lives in the hit pose sample. */
    void hold(long tick) {
        record(tick, rigs[Math.floorMod(latestTick, WIDTH)]);
    }

    @Nullable
    HitRig at(long tick, boolean active) {
        // A live query can precede the player's tick. Never extend the last pose past recovery.
        if (active && tick > latestTick) {
            tick = latestTick;
        }
        int slot = Math.floorMod(tick, WIDTH);
        return ticks[slot] == tick && tick >= latestTick - (WIDTH - 1) ? rigs[slot] : null;
    }
}
