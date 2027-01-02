package com.kinetic.playdead;

import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.RigTemplate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class PlayDeadHistoryTest {
    @Test
    void preservesTheExactLagWindowThroughSleepAndRecovery() {
        var history = new PlayDeadHistory();
        var poses = new HitRig[62];
        for (int tick = 100; tick < 162; tick++) {
            poses[tick - 100] = rigAt(tick);
            history.record(tick, poses[tick - 100]);
        }
        assertSame(poses[1], history.at(101, true));
        assertNull(history.at(100, true));
        history.hold(162);
        assertSame(poses[61], history.at(162, true));
        assertSame(poses[2], history.at(102, false));
        assertNull(history.at(101, false));
        var recoveryPose = rigAt(163);
        history.record(163, recoveryPose);
        assertSame(poses[61], history.at(162, false));
        assertSame(recoveryPose, history.at(1_000, true));
        assertNull(history.at(1_000, false));
    }

    private static HitRig rigAt(int tick) {
        var template = new RigTemplate("test-" + tick,
                List.of(new RigBone("Head", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                List.of(new RigBox(0, 0, 0, 0, 0.1, 0.1, 0.1, HitPart.HEAD)), 1, 1, 1);
        var builder = new HitRigBuilder(template);
        builder.translate(0, tick, 0, 0);
        return builder.rebuild();
    }
}
