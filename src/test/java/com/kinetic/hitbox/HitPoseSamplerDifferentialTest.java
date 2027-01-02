package com.kinetic.hitbox;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies the track index without tying the result to one JVM's trigonometry implementation. */
class HitPoseSamplerDifferentialTest {
    @Test
    void indexedTracksPreserveEndpointsInterpolationAndPerSampleExpressions() {
        var clips = new AnimationPoseSampler.Clips(JsonParser.parseString("""
                {"animations":{"test":{"bones":{"Head":{
                  "position":{
                    "1.0":{"post":[-16,32,48]},
                    "metadata":{},
                    "0.25":["kinetic.head_yaw",0,0],
                    "0.250":[160,160,160]
                  }
                }}}}}
                """).getAsJsonObject());
        var template = new RigTemplate("test", List.of(new RigBone("Head", RigBone.ROOT,
                0, 0, 0, 0, 0, 0)), List.of(new RigBox(0, 0, 0, 0, 1, 1, 1, HitPart.HEAD)),
                1.0 / 16, 1.0 / 16, 1.0 / 16);
        assertPose(template, clips, -1.0, 8, -0.5, 0.0, 0.0);
        assertPose(template, clips, 0.25, 16, -1.0, 0.0, 0.0);
        assertPose(template, clips, 0.625, 16, 0.0, 1.0, 1.5);
        assertPose(template, clips, 1.0, 24, 1.0, 2.0, 3.0);
        assertPose(template, clips, 2.0, 24, 1.0, 2.0, 3.0);
    }

    private static void assertPose(RigTemplate template, AnimationPoseSampler.Clips clips,
                                   double time, double yaw, double x, double y, double z) {
        var sampler = new AnimationPoseSampler(clips);
        var builder = new HitRigBuilder(template);
        sampler.head(yaw, 0, false);
        sampler.apply(builder, "test", time, null);
        assertTrue(sampler.unsupported().isEmpty());
        var rig = builder.rebuild();
        assertEquals(x, rig.boxCenterX(0), 1e-12);
        assertEquals(y, rig.boxCenterY(0), 1e-12);
        assertEquals(z, rig.boxCenterZ(0), 1e-12);
    }
}
