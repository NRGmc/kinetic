package com.kinetic.playdead;

import com.kinetic.client.playerragdoll.PlayerRagdollRig;
import com.kinetic.hitbox.HitPoseFactory;
import com.kinetic.hitbox.HitPoseSample;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 起身插值必须保持关节连接，并在结束时回到静止站姿。 */
class PlayDeadRecoveryTest {
    private static final String STEVE = "misc/2_steve";
    private static final int BODIES = PlayerRagdollRig.BODY_COUNT;

    @Test
    void recoveryStaysConnectedAndEndsAtRest() {
        var sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, 0,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, STEVE, null,
                0.0, false, false, false);
        PlayDeadBodyPose body = PlayDeadBodyPose.capture(HitPoseFactory.captureBonePose(sample));
        assertNotNull(body);

        float[] startPositions = body.restPositions.clone();
        float[] startRotations = new float[BODIES * 4];
        for (int i = 0; i < BODIES; i++) {
            startRotations[i * 4 + 3] = 1f;
        }
        // 起点取明显的倒地姿态：骨盆绕 X 转 90°，右前臂再转 60°。
        setQuat(startRotations, 0, new Quaternionf().rotateX((float) (Math.PI / 2)));
        setQuat(startRotations, 4 * 4, new Quaternionf().rotateX((float) (Math.PI / 3)));

        float[] outPositions = new float[BODIES * 3];
        float[] outRotations = new float[BODIES * 4];
        for (int step = 1; step <= PlayDeadService.RECOVERY_TICKS; step++) {
            PlayDeadRecovery.step(startPositions, startRotations, body.restPositions,
                    outPositions, outRotations, body.anchorsX, body.anchorsY, body.anchorsZ,
                    step / (float) PlayDeadService.RECOVERY_TICKS);
            assertJointsConnected(outPositions, outRotations, body);
        }
        for (int i = 0; i < outPositions.length; i++) {
            assertEquals(body.restPositions[i], outPositions[i], 1.0e-3f,
                    "recovery must end at rest position " + i);
        }
        for (int i = 0; i < BODIES; i++) {
            assertEquals(0f, outRotations[i * 4], 1.0e-4f);
            assertEquals(0f, outRotations[i * 4 + 1], 1.0e-4f);
            assertEquals(0f, outRotations[i * 4 + 2], 1.0e-4f);
            assertEquals(1f, outRotations[i * 4 + 3], 1.0e-4f);
        }
    }

    @Test
    void getupPassesThroughSittingBeforeStanding() {
        var sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, 0, 0,
                ProjectilePlayerHitQuery.SupportedPose.STANDING, STEVE, null,
                0.0, false, false, false);
        PlayDeadBodyPose body = PlayDeadBodyPose.capture(HitPoseFactory.captureBonePose(sample));
        assertNotNull(body);
        // 起点模拟仰躺：骨盆绕 X -90°（躯干朝上轴变成 +Z），腿也基本放平。
        float[] startPositions = body.restPositions.clone();
        startPositions[0 * 3 + 1] = 0.14f;
        float[] startRotations = new float[BODIES * 4];
        for (int i = 0; i < BODIES; i++) {
            setQuat(startRotations, i * 4, new Quaternionf().rotateX((float) -Math.PI / 2));
        }
        float[] positions = new float[BODIES * 3];
        float[] rotations = new float[BODIES * 4];
        // 约 45% 进度应是坐起姿态：骨盆明显离开地面但还没到站姿高度，躯干接近竖直。
        PlayDeadRecovery.step(startPositions, startRotations, body.restPositions,
                positions, rotations, body.anchorsX, body.anchorsY, body.anchorsZ, 0.45f);
        assertTrue(positions[1] > 0.2f && positions[1] < body.restPositions[1] - 0.3f,
                "mid get-up should sit between floor and standing height: " + positions[1]);
        Quaternionf torso = quat(rotations, 0);
        Vector3f up = new Vector3f(0f, 1f, 0f).rotate(torso);
        assertTrue(up.y > 0.8f, "torso must be upright at sitting stage: up.y=" + up.y);
        assertJointsConnected(positions, rotations, body);
        // 约 65% 进度应是蹲起：比坐姿高、仍在站姿之下。
        PlayDeadRecovery.step(startPositions, startRotations, body.restPositions,
                positions, rotations, body.anchorsX, body.anchorsY, body.anchorsZ, 0.65f);
        assertTrue(positions[1] > 0.55f && positions[1] < body.restPositions[1],
                "mid get-up should crouch below standing height: " + positions[1]);
        assertJointsConnected(positions, rotations, body);
    }

    private static void assertJointsConnected(float[] positions, float[] rotations,
                                              PlayDeadBodyPose body) {
        for (int i = 1; i < BODIES; i++) {
            int parent = PlayerRagdollRig.BODIES[i].parent();
            assertTrue(parent >= 0);
            float ax = body.anchorsX[i] * PlayerRagdollRig.MODEL_UNIT;
            float ay = body.anchorsY[i] * PlayerRagdollRig.MODEL_UNIT;
            float az = body.anchorsZ[i] * PlayerRagdollRig.MODEL_UNIT;
            Vector3f parentAnchor = new Vector3f(
                    ax - PlayerRagdollRig.centerX(parent),
                    ay - PlayerRagdollRig.centerY(parent),
                    az - PlayerRagdollRig.centerZ(parent))
                    .rotate(quat(rotations, parent))
                    .add(positions[parent * 3], positions[parent * 3 + 1],
                            positions[parent * 3 + 2]);
            Vector3f childAnchor = new Vector3f(
                    ax - PlayerRagdollRig.centerX(i),
                    ay - PlayerRagdollRig.centerY(i),
                    az - PlayerRagdollRig.centerZ(i))
                    .rotate(quat(rotations, i))
                    .add(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]);
            assertEquals(0f, parentAnchor.distance(childAnchor), 1.0e-3f,
                    "joint " + parent + "->" + i + " separated during recovery");
        }
    }

    private static void setQuat(float[] rotations, int offset, Quaternionf value) {
        rotations[offset] = value.x;
        rotations[offset + 1] = value.y;
        rotations[offset + 2] = value.z;
        rotations[offset + 3] = value.w;
    }

    private static Quaternionf quat(float[] rotations, int body) {
        return new Quaternionf(rotations[body * 4], rotations[body * 4 + 1],
                rotations[body * 4 + 2], rotations[body * 4 + 3]);
    }
}
