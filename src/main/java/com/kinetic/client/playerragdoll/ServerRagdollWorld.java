package com.kinetic.client.playerragdoll;

import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.TempAllocator;

/**
 * 服务端装死布娃娃使用的 Jolt 世界门面。
 *
 * <p>与客户端死亡布娃娃共用同一套 15 刚体、关节和 Jolt 求解器；区别只在：
 * 服务端在实体局部系里模拟、脚下一块静态地板，由服务端线程每 tick 推进并把姿态同步出去。
 * 该类只在服务端进程确认 Zarith/Jolt 可用后加载，未装 Zarith 的服务器不会解析这里的类型。
 */
public final class ServerRagdollWorld implements AutoCloseable {
    private final PlayerRagdollSimulation simulation;
    private final float[] positions = new float[PlayerRagdollRig.BODY_COUNT * 3];
    private final float[] rotations = new float[PlayerRagdollRig.BODY_COUNT * 4];

    public ServerRagdollWorld(float[] anchorX, float[] anchorY, float[] anchorZ,
                              float[] positions, float[] rotations,
                              TempAllocator allocator, JobSystem jobSystem) {
        this(anchorX, anchorY, anchorZ, positions, rotations, allocator, jobSystem, true);
    }

    /**
     * @param defaultFloor 是否加服务端装死默认的脚下局部地板。离线场景夹具传 false，
     *                     再通过 {@link #addStaticBox} 加自己的地形。
     */
    public ServerRagdollWorld(float[] anchorX, float[] anchorY, float[] anchorZ,
                              float[] positions, float[] rotations,
                              TempAllocator allocator, JobSystem jobSystem,
                              boolean defaultFloor) {
        var rig = PlayerRagdollRig.anchorsOnly(anchorX, anchorY, anchorZ);
        this.simulation = PlayerRagdollSimulation.create(rig, positions, rotations,
                null, null, allocator, jobSystem);
        if (defaultFloor) {
            // 装死只在实体脚下这一块局部平面上倒下；服务端不需要扫描整个区块地形。
            this.simulation.addStaticBox(0f, -0.5f, 0f, 8f, 0.5f, 8f);
        }
        this.simulation.optimizeBroadPhase();
        read();
    }

    /** 离线场景夹具用的静态盒；中心/半尺寸均为实体局部系，单位格。 */
    public void addStaticBox(float centerX, float centerY, float centerZ,
                             float halfX, float halfY, float halfZ) {
        simulation.addStaticBox(centerX, centerY, centerZ, halfX, halfY, halfZ);
    }

    public void optimizeBroadPhase() {
        simulation.optimizeBroadPhase();
    }

    public void step(float seconds) {
        simulation.step(seconds);
    }

    public void read() {
        simulation.readTransforms(positions, rotations);
    }

    public float[] positions() {
        return positions;
    }

    public float[] rotations() {
        return rotations;
    }

    public boolean allAsleep() {
        return simulation.allAsleep();
    }

    public float maxLinearSpeed() {
        float max = 0f;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            max = Math.max(max, simulation.linearSpeed(i));
        }
        return max;
    }

    public float maxAngularSpeed() {
        float max = 0f;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            max = Math.max(max, simulation.angularSpeed(i));
        }
        return max;
    }

    @Override
    public void close() {
        simulation.close();
    }
}
