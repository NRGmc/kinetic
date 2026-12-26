package com.kinetic.playdead;

import com.kinetic.hitbox.HitBonePose;
import com.kinetic.hitbox.HitPoseFactory;
import com.kinetic.hitbox.HitPoseSample;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import com.kinetic.hitbox.RagdollHitRig;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 服务端装死布娃娃初始姿态必须来自服务端命中骨架，且左右镜像不能反。 */
class PlayDeadBodyPoseTest {
    private static final String STEVE = "misc/2_steve";

    @Test
    void producesFiniteMirroredBodyPoseAndMatchingHitRig() {
        var sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, 0,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, STEVE, null,
                0.0, false, false, false);
        HitBonePose bones = HitPoseFactory.captureBonePose(sample);
        assertNotNull(bones);
        PlayDeadBodyPose body = PlayDeadBodyPose.capture(bones);
        assertNotNull(body);
        for (float value : body.positions) {
            assertTrue(Float.isFinite(value));
        }
        for (float value : body.rotations) {
            assertTrue(Float.isFinite(value));
        }
        for (float value : body.localRotations) {
            assertTrue(Float.isFinite(value));
        }
        // 内置模型的 RightArm 立方体在镜像后的 +X 侧，LeftArm 在 -X 侧。
        assertTrue(body.positions[3 * 3] > 0f);
        assertTrue(body.positions[6 * 3] < 0f);
        // 头的高度应明显高于脚。
        assertTrue(body.positions[2 * 3 + 1] > body.positions[14 * 3 + 1] + 0.6f);

        var rig = new RagdollHitRig();
        rig.write(body.positions, body.rotations);
        HitRig hit = rig.rig();
        assertTrue(hit.isBuilt());
        assertEquals(15, hit.boxCount());
        double headX = body.positions[2 * 3];
        double headY = body.positions[2 * 3 + 1];
        double headZ = body.positions[2 * 3 + 2];
        assertTrue(hit.raycastSegment(headX, headY + 2.0, headZ,
                headX, headY - 2.0, headZ));
        assertTrue(hit.hitPart() == com.kinetic.hitbox.HitPart.HEAD);
    }

    @Test
    void restPositionsAreStandingShape() {
        var sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, 0,
                ProjectilePlayerHitQuery.SupportedPose.CROUCHING, STEVE, null,
                0.0, false, false, false);
        var body = PlayDeadBodyPose.capture(HitPoseFactory.captureBonePose(sample));
        assertNotNull(body);
        // 恢复目标必须回到站立高度，而不是把蹲姿当成最终站姿。
        assertTrue(body.restPositions[2 * 3 + 1] > 1.4f);
        assertTrue(body.restPositions[14 * 3 + 1] < 0.2f);
    }
}
