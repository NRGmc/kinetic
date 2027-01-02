package com.kinetic.hitbox;

import com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose;
import net.minecraft.world.phys.Vec3;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Manual before/after probe. Compare dumps from the same JVM and resource versions. */
public final class ComparePoses {
    private static volatile double sink;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected an output path for the geometry dump");
        }
        var poses = new ArrayList<HitPoseSample>();
        for (String model : List.of("misc/2_steve", "misc/1_alex")) {
            for (var pose : List.of(SupportedPose.STANDING, SupportedPose.CROUCHING,
                    SupportedPose.PRONE, SupportedPose.ELYTRA, SupportedPose.LADDER)) {
                for (int i = 0; i < 128; i++) {
                    String gun = switch (i % 4) {
                        case 0 -> null;
                        case 1 -> "tac:aim:pistol";
                        case 2 -> "tac:hold$tacz:minigun";
                        default -> pose == SupportedPose.PRONE ? "tac:climb:rifle" : "tac:hold:rifle";
                    };
                    poses.add(new HitPoseSample(i, Vec3.ZERO, new Vec3(0, i % 3 - 1, 0),
                            13, 23, i % 85 - 42, i % 68 - 30, pose, model, gun, i / 91.0,
                            i % 9 != 0, i % 2 == 0, pose == SupportedPose.CROUCHING,
                            i % 5 == 0 ? "tac:reload:rifle" : null, i / 70.0, null,
                            pose == SupportedPose.ELYTRA ? new HitPoseSample.ElytraPose(-17, 12, 7) : null));
                }
            }
        }
        try (var output = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))) {
            for (var sample : poses) {
                for (boolean outer : new boolean[]{false, true}) {
                    var rig = Objects.requireNonNull(HitPoseFactory.build(sample, outer));
                    for (double value : rig.data()) {
                        output.writeDouble(value);
                    }
                    output.write(rig.parts());
                }
            }
        }

        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int round = 0; round < 6; round++) {
            double total = 0;
            long before = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int pass = 0; pass < 4; pass++) {
                for (var sample : poses) {
                    var rig = HitPoseFactory.build(sample, pass % 2 == 0);
                    total += rig.maxX() + rig.minZ() + rig.minY();
                }
            }
            long elapsed = System.nanoTime() - start;
            long bytes = bean.getCurrentThreadAllocatedBytes() - before;
            sink = total;
            int count = 4 * poses.size();
            System.out.printf("uncached build: %d ns %d B/pose sink=%.9f%n", elapsed / count, bytes / count, sink);
        }
    }
}
