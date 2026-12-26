package com.kinetic.playdead;

/** 服务端装死布娃娃物理的窄接口；Jolt 类型不进入服务状态机。 */
public interface PlayDeadSimulation extends AutoCloseable {
    void step(float seconds);

    void read();

    float[] positions();

    float[] rotations();

    boolean allAsleep();

    float maxLinearSpeed();

    float maxAngularSpeed();

    @Override
    void close();
}
