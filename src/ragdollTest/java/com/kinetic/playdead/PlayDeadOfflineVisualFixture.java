package com.kinetic.playdead;

import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.JobSystemSingleThreaded;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TempAllocatorImpl;
import com.kinetic.client.playerragdoll.PlayerRagdollRig;
import com.kinetic.client.playerragdoll.ServerRagdollWorld;
import com.kinetic.geckolib3.core.util.MathUtil;
import com.kinetic.hitbox.HitPoseFactory;
import com.kinetic.hitbox.HitPoseSample;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import com.raiiiden.zarith.core.jolt.ZarithJolt;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 导出玩家装死/起身动画的真实服务端刚体帧，供离线纹理渲染器生成 GIF。
 *
 * <p>这是离线诊断帧，不是 Minecraft 客户端录屏。物理起点/起始姿态与生产一样来自
 * 服务端命中骨架；步进 20 Hz、静止阈值与起身错峰插值均与 {@link PlayDeadService}
 * 当前实现同源（本测试没有 Player 实体，因此直接驱动同一 {@link ServerRagdollWorld}）。
 *
 * <p>平地/靠墙/凹坑是离线场景夹具：静态盒直接加进同一个 Jolt 世界，不是什么客户端
 * 地图录屏；生产服务端当前仍只在脚下放一块局部地板，不扫描世界地形。
 */
class PlayDeadOfflineVisualFixture {
    private static final String STEVE = "misc/2_steve";
    private static final int PREROLL = 8;
    private static final int HOLD = 4;
    private static final int MAX_PHYSICS_TICKS = 220;
    private static final int QUIET_LIMIT = 15;

    @Test
    void exportStandingFeignGetupFrames() throws Exception {
        ZarithJolt.setGameDirectory(Path.of("build", "jolt-test-dir"));
        assertTrue(ZarithJolt.load(), "Jolt native must load: " + ZarithJolt.failureReason());
        TempAllocator allocator = new TempAllocatorImpl(32 << 20);
        JobSystem jobSystem = new JobSystemSingleThreaded(2048);

        HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO,
                0.0f, 0.0f, 0.0f, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                STEVE, null, 0.0, false, false, false);
        PlayDeadBodyPose body = PlayDeadBodyPose.capture(HitPoseFactory.captureBonePose(sample));
        assertNotNull(body, "server bone pose must produce a ragdoll body pose");
        // 视觉父级跟随模型层级：腿在 DownBody 下，没有本表刚体祖先；手臂仍挂在胸口下。
        assertEquals(-1, body.parentBodies[9], "RightLeg must not inherit UpBody through physics parent");
        assertEquals(1, body.parentBodies[3], "RightArm's nearest driven ancestor is UpperBody");

        List<Terrain> terrains = terrains();
        List<Scenario> scenarios = new ArrayList<>();
        int physicsTicks = 0;
        for (Terrain terrain : terrains) {
            Scenario scenario = simulate(terrain, body, allocator, jobSystem);
            scenarios.add(scenario);
            physicsTicks = Math.max(physicsTicks, scenario.physicsFrames.size());
        }
        assertTrue(physicsTicks > 0);

        StringBuilder settle = new StringBuilder();
        List<List<Frame>> framesByTerrain = new ArrayList<>();
        for (Scenario scenario : scenarios) {
            List<Frame> frames = new ArrayList<>();
            // 站立预卷：使用服务端抓取到的 idle 起始姿态（局部骨骼旋转）。
            for (int i = 0; i < PREROLL; i++) {
                frames.add(frame("standing", 0, body, body.positions, body.rotations));
            }
            // 三列同步：短的那一列用静止后的权威姿态补齐。
            for (int i = 0; i < physicsTicks; i++) {
                if (i < scenario.physicsFrames.size()) {
                    Frame source = scenario.physicsFrames.get(i);
                    frames.add(frame("ragdoll", i + 1, body, source.positions, source.rotations));
                } else {
                    frames.add(frame("ragdoll", i + 1, body,
                            scenario.finalPositions, scenario.finalRotations));
                }
            }
            int ticks = physicsTicks;
            // 静止后等待再次按 Alt+G：展示最后权威姿态的短暂停留。
            for (int i = 0; i < HOLD; i++) {
                frames.add(frame("lying", ticks + i + 1, body,
                        scenario.finalPositions, scenario.finalRotations));
            }
            ticks += HOLD;

            // 与 PlayDeadService.tickRecovery 相同的 12 tick 分肢错峰起身。
            float[] positions = scenario.finalPositions.clone();
            float[] rotations = scenario.finalRotations.clone();
            for (int step = 1; step <= PlayDeadService.RECOVERY_TICKS; step++) {
                float t = step / (float) PlayDeadService.RECOVERY_TICKS;
                float[] rp = new float[positions.length];
                float[] rq = new float[rotations.length];
                for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                    float delay = switch (i) {
                        case 1 -> 0.08f;
                        case 2 -> 0.22f;
                        case 3, 6 -> 0.16f;
                        case 4, 7 -> 0.25f;
                        case 5, 8 -> 0.32f;
                        default -> 0f;
                    };
                    float local = delay >= 1f ? 1f : Math.max(0f, (t - delay) / (1f - delay));
                    local = local * local * (3f - 2f * local);
                    int p = i * 3;
                    rp[p] = lerp(positions[p], body.restPositions[p], local);
                    rp[p + 1] = lerp(positions[p + 1], body.restPositions[p + 1], local);
                    rp[p + 2] = lerp(positions[p + 2], body.restPositions[p + 2], local);
                    int q = i * 4;
                    slerpIdentity(rotations, q, local, rq, q);
                }
                positions = rp;
                rotations = rq;
                frames.add(frame("recovery", ticks + step, body, positions, rotations));
            }
            ticks += PlayDeadService.RECOVERY_TICKS;

            // 恢复完成后的站姿（服务端目标：静止站姿；客户端随后恢复活体渲染）。
            for (int i = 0; i < 8; i++) {
                frames.add(frame("recovered", ticks + i + 1, body, positions, rotations));
            }
            framesByTerrain.add(frames);

            settle.append(scenario.terrain.id).append('=')
                    .append(scenario.physicsFrames.size()).append('/').append(physicsTicks)
                    .append(scenario.settled ? "" : "!").append(' ');
        }

        Path output = Path.of("build", "figures", "playdead", "poses.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, json(body, scenarios, framesByTerrain));
        Path metadata = Path.of("build", "figures", "playdead", "meta.txt");
        Files.writeString(metadata, "frames=" + framesByTerrain.get(0).size()
                + " standing=" + PREROLL + " ragdoll=" + physicsTicks
                + " lying=" + HOLD + " recovery=" + PlayDeadService.RECOVERY_TICKS
                + " recovered=8\n" + settle.toString().trim() + "\n");
        assertTrue(framesByTerrain.get(0).size() > 30);
        assertTrue(framesByTerrain.stream().allMatch(fs -> fs.size() == framesByTerrain.get(0).size()));
    }

    private static Scenario simulate(Terrain terrain, PlayDeadBodyPose body,
                                     TempAllocator allocator, JobSystem jobSystem) {
        List<Frame> physics = new ArrayList<>();
        float[] finalPositions;
        float[] finalRotations;
        int quiet = 0;
        int ticks = 0;
        try (ServerRagdollWorld world = new ServerRagdollWorld(
                body.anchorsX, body.anchorsY, body.anchorsZ,
                body.positions.clone(), body.rotations.clone(),
                allocator, jobSystem, false)) {
            for (TerrainBox box : terrain.boxes) {
                world.addStaticBox(box.cx, box.cy, box.cz, box.hx, box.hy, box.hz);
            }
            world.optimizeBroadPhase();
            finalPositions = world.positions().clone();
            finalRotations = world.rotations().clone();
            for (; ticks < MAX_PHYSICS_TICKS; ) {
                ticks++;
                // 与生产一致：服务端每 tick 对每个活跃会话做 1/20 秒单步。
                world.step(1f / 20f);
                world.read();
                finalPositions = world.positions().clone();
                finalRotations = world.rotations().clone();
                physics.add(frame("ragdoll", ticks, body, finalPositions, finalRotations));

                if (world.allAsleep()
                        || (world.maxLinearSpeed() < 0.15f && world.maxAngularSpeed() < 0.7f)) {
                    quiet++;
                } else {
                    quiet = 0;
                }
                if (quiet >= QUIET_LIMIT) {
                    break;
                }
            }
        }
        return new Scenario(terrain, physics, finalPositions, finalRotations, quiet >= QUIET_LIMIT);
    }

    private static List<Terrain> terrains() {
        List<TerrainBox> flat = List.of(
                floor(0f, -0.5f, 0f, 4f, 0.5f, 4f));
        List<TerrainBox> wall = List.of(
                floor(0f, -0.5f, 0f, 4f, 0.5f, 4f),
                new TerrainBox(0f, 1.5f, 1.15f, 4f, 1.5f, 0.15f, "wall"));
        // 2.6 x 2.6 的坑口，坑底比地面低 1 格；人物起始位于坑口正上方。
        List<TerrainBox> pit = List.of(
                new TerrainBox(-2.65f, -0.5f, 0f, 1.35f, 0.5f, 4f, "floor"),
                new TerrainBox(2.65f, -0.5f, 0f, 1.35f, 0.5f, 4f, "floor"),
                new TerrainBox(0f, -0.5f, -2.65f, 1.3f, 0.5f, 1.35f, "floor"),
                new TerrainBox(0f, -0.5f, 2.65f, 1.3f, 0.5f, 1.35f, "floor"),
                new TerrainBox(0f, -1.25f, 0f, 1.3f, 0.25f, 1.3f, "pit"));
        return List.of(
                new Terrain("flat", "平地", flat),
                new Terrain("wall", "靠墙", wall),
                new Terrain("pit", "凹坑", pit));
    }

    private static TerrainBox floor(float cx, float cy, float cz,
                                    float hx, float hy, float hz) {
        return new TerrainBox(cx, cy, cz, hx, hy, hz, "floor");
    }

    private static Frame frame(String stage, int tick, PlayDeadBodyPose body,
                               float[] positions, float[] rotations) {
        return new Frame(stage, tick, positions.clone(), rotations.clone(),
                poseDegrees(body, rotations));
    }

    /** 15 个骨骼的局部姿态（度）；X/Y 按渲染器约定取反，Z 原样。 */
    private static double[][] poseDegrees(PlayDeadBodyPose body, float[] rotations) {
        Quaternionf[] capturedGlobal = new Quaternionf[15];
        Quaternionf[] capturedLocal = new Quaternionf[15];
        Quaternionf[] chain = new Quaternionf[15];
        Quaternionf[] delta = new Quaternionf[15];
        for (int i = 0; i < 15; i++) {
            capturedGlobal[i] = quat(body.rotations, i);
            capturedLocal[i] = quat(body.localRotations, i);
            chain[i] = new Quaternionf(capturedGlobal[i]).mul(new Quaternionf(capturedLocal[i]).conjugate());
            delta[i] = quat(rotations, i).mul(new Quaternionf(capturedGlobal[i]).conjugate());
        }
        double[][] out = new double[15][3];
        Vector3f euler = new Vector3f();
        for (int i = 0; i < 15; i++) {
            // 与客户端 rebuildPose 一致：按模型真实层级找被驱动祖先。
            int parent = body.parentBodies[i];
            Quaternionf local = new Quaternionf(chain[i]).conjugate();
            if (parent >= 0) {
                local.mul(new Quaternionf(delta[parent]).conjugate());
            }
            local.mul(delta[i]).mul(chain[i]).mul(capturedLocal[i]);
            MathUtil.getEulerAnglesZYX(local, euler);
            out[i][0] = -Math.toDegrees(euler.x);
            out[i][1] = -Math.toDegrees(euler.y);
            out[i][2] = Math.toDegrees(euler.z);
        }
        return out;
    }

    private static Quaternionf quat(float[] values, int body) {
        return new Quaternionf(values[body * 4], values[body * 4 + 1],
                values[body * 4 + 2], values[body * 4 + 3]).normalize();
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static void slerpIdentity(float[] from, int offset, float t,
                                      float[] out, int outOffset) {
        Quaternionf q = new Quaternionf(from[offset], from[offset + 1],
                from[offset + 2], from[offset + 3]).normalize();
        if (q.w < 0.0f) {
            q.set(-q.x, -q.y, -q.z, -q.w);
        }
        if (q.w > 0.9995f) {
            q.set(q.x * (1f - t), q.y * (1f - t), q.z * (1f - t), q.w * (1f - t) + t).normalize();
        } else {
            float angle = (float) Math.acos(Math.max(-1f, Math.min(1f, q.w)));
            float sin = (float) Math.sin(angle);
            float a = (float) Math.sin((1f - t) * angle) / sin;
            float b = (float) Math.sin(t * angle) / sin;
            q.set(q.x * a, q.y * a, q.z * a, q.w * a + b).normalize();
        }
        out[outOffset] = q.x;
        out[outOffset + 1] = q.y;
        out[outOffset + 2] = q.z;
        out[outOffset + 3] = q.w;
    }

    private static String json(PlayDeadBodyPose body, List<Scenario> scenarios,
                               List<List<Frame>> framesByTerrain) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"model\": \"2_steve\",\n  \"fps\": 20,\n");
        sb.append("  \"captured_global\": [");
        appendFloats(sb, body.rotations);
        sb.append("],\n  \"captured_local\": [");
        appendFloats(sb, body.localRotations);
        sb.append("],\n  \"rest_positions\": [");
        appendFloats(sb, body.restPositions);
        sb.append("],\n  \"terrains\": [\n");
        for (int t = 0; t < scenarios.size(); t++) {
            Scenario scenario = scenarios.get(t);
            sb.append("    {\"id\": \"").append(scenario.terrain.id)
                    .append("\", \"label\": \"").append(scenario.terrain.label)
                    .append("\", \"boxes\": [");
            for (int b = 0; b < scenario.terrain.boxes.size(); b++) {
                TerrainBox box = scenario.terrain.boxes.get(b);
                if (b > 0) {
                    sb.append(',');
                }
                sb.append("{\"center\":[");
                appendFloats(sb, new float[]{box.cx, box.cy, box.cz});
                sb.append("],\"half\":[");
                appendFloats(sb, new float[]{box.hx, box.hy, box.hz});
                sb.append("],\"kind\":\"").append(box.kind).append("\"}");
            }
            sb.append("], \"frames\": [\n");
            List<Frame> frames = framesByTerrain.get(t);
            for (int f = 0; f < frames.size(); f++) {
                Frame frame = frames.get(f);
                sb.append("      {\"stage\": \"").append(frame.stage)
                        .append("\", \"tick\": ").append(frame.tick)
                        .append(", \"positions\": [");
                appendFloats(sb, frame.positions);
                sb.append("], \"rotations\": [");
                appendFloats(sb, frame.rotations);
                sb.append("], \"pose\": [");
                for (int b = 0; b < 15; b++) {
                    if (b > 0) {
                        sb.append(',');
                    }
                    sb.append('[');
                    for (int k = 0; k < 3; k++) {
                        if (k > 0) {
                            sb.append(',');
                        }
                        sb.append(format((float) frame.pose[b][k]));
                    }
                    sb.append(']');
                }
                sb.append("]}");
                sb.append(f + 1 < frames.size() ? ",\n" : "\n");
            }
            sb.append("    ]}");
            sb.append(t + 1 < scenarios.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    private static void appendFloats(StringBuilder sb, float[] values) {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(format(values[i]));
        }
    }

    private static String format(float value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private record TerrainBox(float cx, float cy, float cz,
                              float hx, float hy, float hz, String kind) {
    }

    private record Terrain(String id, String label, List<TerrainBox> boxes) {
    }

    private record Scenario(Terrain terrain, List<Frame> physicsFrames,
                            float[] finalPositions, float[] finalRotations, boolean settled) {
    }

    private record Frame(String stage, int tick, float[] positions, float[] rotations,
                         double[][] pose) {
    }
}
