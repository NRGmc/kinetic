package com.kinetic.hitbox;

import com.kinetic.util.EquipmentUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 服务端重建 {@code elytra_fly} 使用的三个客户端渲染变量。
 *
 * <p>客户端 {@code ElytraModel.setupAnim} 每渲染帧把翼角 {@code elytraRotZ} 向当前速度目标
 * 做 {@code += (target - value) * 0.1}；动画里的 {@code second_order('鞘翅yaw'/'鞘翅pitch')}
 * 是逐帧弹簧。它们都只存在于客户端，服务端不能读取，只能在服务端 tick 上按相同状态机近似。
 * 这里按常见 60 FPS（每 tick 3 帧）推进第一阶滤波，第二阶弹簧使用与客户端相同的参数
 * {@code frequency=1, coefficient=0.8, response=0} 与固定 50ms 步长。
 *
 * <p>重建值只由服务端可验证状态驱动：是否鞘翅飞行、是否蹲伏、服务端速度、头/身体朝向。
 * 逐渲染帧的过渡相位与客户端 FPS 有关，不能和客户端逐帧完全相同，但不会再把整个
 * 鞘翅姿态退回原版 AABB，也不会用错位的静态形状。
 */
final class PlayerElytraPoseTracker {
    private static final double RENDER_FRAMES_PER_TICK = 3.0;
    private static final double FIRST_ORDER_RETENTION_PER_FRAME = 0.9;
    private static final float TICK_SECONDS = 0.05F;
    /**
     * 与客户端 {@code SecondOrder}（frequency=1, coefficient=0.8, response=0）相同。
     * 动画中两个 key 的参数都是这三个常量；以后若资源变化，必须同步扩展解析与参数。
     */
    private static final float SPRING_FREQUENCY = 1.0F;
    private static final float SPRING_COEFFICIENT = 0.8F;
    private static final float SPRING_RESPONSE = 0.0F;

    private static final Map<Player, State> STATES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private PlayerElytraPoseTracker() {
    }

    private static final class State {
        long tick;
        double rotZDegrees;
        boolean springsInitialized;
        final SecondOrderFilter yawSpring = new SecondOrderFilter();
        final SecondOrderFilter pitchSpring = new SecondOrderFilter();
        float yawInput;
        float pitchInput;

        State(long tick, double rotZDegrees) {
            this.tick = tick;
            this.rotZDegrees = rotZDegrees;
        }
    }

    /**
     * 与客户端 {@code SecondOrder} 相同的弹簧积分；初值取当前输入，避免客户端首次赋值
     * 返回输入与服务端初始化之间出现凭空的大幅偏转。
     */
    static final class SecondOrderFilter {
        private final float frequency = SPRING_FREQUENCY;
        private final float coefficient = SPRING_COEFFICIENT;
        private final float response = SPRING_RESPONSE;
        private float input;
        private float inputFunction;
        private float lastSimulation;
        private float lastSimulationDot;

        void reset(float value) {
            this.input = value;
            this.inputFunction = value;
            this.lastSimulation = value;
            this.lastSimulationDot = 0.0F;
        }

        float value() {
            return lastSimulation;
        }

        void step(float value, float timeStep) {
            this.input = value;
            float f = Mth.clamp(frequency, 0.0F, 5.0F);
            float c = Mth.clamp(coefficient, 0.0F, 1.0F);
            float r = response;
            float k1 = c / ((float) Math.PI) / f;
            float k2 = 1.0F / (2.0F * (float) Math.PI * f)
                    / (2.0F * (float) Math.PI * f);
            float k3 = r * c / 2.0F / (float) Math.PI / f;

            float inputFunctionDot = (input - inputFunction) / timeStep;
            inputFunction = input;
            float maxTimeStep = (float) Math.sqrt(4.0F * k2 + k1 * k1) - k1;
            int cycleTime = Math.max(1, (int) Math.ceil(timeStep / maxTimeStep));
            float step = timeStep / cycleTime;

            float simulation = lastSimulation;
            float simulationDot = lastSimulationDot;
            for (; cycleTime > 0; cycleTime--) {
                simulation += step * simulationDot;
                simulationDot += step * (k3 * inputFunctionDot + input - simulation
                        - k1 * simulationDot) / k2;
            }
            lastSimulation = simulation;
            lastSimulationDot = simulationDot;
        }
    }

    /** 鞘翅主频道变量的当前服务端重建值；调用前必须已完成本 tick 的 {@link #tick}。 */
    static HitPoseSample.ElytraPose sample(Player player) {
        tick(player);
        State state = STATES.get(player);
        if (state == null) {
            return new HitPoseSample.ElytraPose(rotZTargetDegrees(player),
                    yawSpringTarget(player), pitchSpringTarget(player));
        }
        if (!state.springsInitialized) {
            float yaw = yawSpringTarget(player);
            float pitch = pitchSpringTarget(player);
            state.yawSpring.reset(yaw);
            state.pitchSpring.reset(pitch);
            state.springsInitialized = true;
        }
        return new HitPoseSample.ElytraPose(state.rotZDegrees,
                state.yawSpring.value(), state.pitchSpring.value());
    }

    /**
     * 每个服务端 tick 推进一次。佩戴鞘翅或正在鞘翅飞行时存在状态；没有鞘翅且不在飞行时清掉，
     * 与客户端（只有 {@code CustomPlayerElytraLayer} 装备鞘翅时才调用 model.setupAnim）一致。
     */
    /** 丢弃单个玩家的翼角/弹簧状态；死亡/旁观/重生克隆时与姿态历史一起清空。 */
    static void clear(Player player) {
        STATES.remove(player);
    }

    static void tick(Player player) {
        if (player.isRemoved() || player.isDeadOrDying() || player.isSpectator()) {
            STATES.remove(player);
            return;
        }
        boolean flying = player.isFallFlying() && player.getPose() == Pose.FALL_FLYING;
        boolean wearingElytra = !EquipmentUtil.getEquippedElytraItem(player).isEmpty();
        if (!flying && !wearingElytra) {
            STATES.remove(player);
            return;
        }
        State state = STATES.get(player);
        if (state == null) {
            state = new State(player.tickCount, rotZTargetDegrees(player));
            if (flying) {
                state.yawInput = yawSpringTarget(player);
                state.pitchInput = pitchSpringTarget(player);
                state.yawSpring.reset(state.yawInput);
                state.pitchSpring.reset(state.pitchInput);
                state.springsInitialized = true;
            }
            STATES.put(player, state);
            return;
        }
        long elapsed = player.tickCount - state.tick;
        if (elapsed <= 0) {
            if (flying && !state.springsInitialized) {
                state.yawInput = yawSpringTarget(player);
                state.pitchInput = pitchSpringTarget(player);
                state.yawSpring.reset(state.yawInput);
                state.pitchSpring.reset(state.pitchInput);
                state.springsInitialized = true;
            }
            return;
        }
        int steps = (int) Math.min(elapsed, 20L);
        double target = rotZTargetDegrees(player);
        state.rotZDegrees += (target - state.rotZDegrees)
                * firstOrderStep(steps);
        if (flying) {
            state.yawInput = yawSpringTarget(player);
            state.pitchInput = pitchSpringTarget(player);
            if (!state.springsInitialized) {
                state.yawSpring.reset(state.yawInput);
                state.pitchSpring.reset(state.pitchInput);
                state.springsInitialized = true;
            }
        }
        if (state.springsInitialized) {
            // 客户端 PhysicsManager 在任意动画期间都继续推进已有弹簧；不飞行时保持最后一次
            // 输入，和客户端不再重设 second_order 参数的行为一致。
            for (int i = 0; i < steps; i++) {
                state.yawSpring.step(state.yawInput, TICK_SECONDS);
                state.pitchSpring.step(state.pitchInput, TICK_SECONDS);
            }
        }
        state.tick = player.tickCount;
    }

    /**
     * 一 tick 对应多少渲染帧只能假设。60 FPS 下每 tick 3 帧，保留率为 0.9^3。
     * 超过一 tick 的跳跃最多按 20 tick 推进，避免读档/传送后锁在旧值。
     */
    static double firstOrderStep(int ticks) {
        return 1.0 - Math.pow(FIRST_ORDER_RETENTION_PER_FRAME,
                RENDER_FRAMES_PER_TICK * Math.max(1, ticks));
    }

    /** 客户端 ElytraModel.setupAnim 中 f1 的角度值（负数）。 */
    static double rotZTargetDegrees(Player player) {
        return rotZTargetDegrees(player.isFallFlying(), player.isCrouching(),
                player.getDeltaMovement());
    }

    static double rotZTargetDegrees(boolean fallFlying, boolean crouching, Vec3 movement) {
        if (fallFlying) {
            double f4 = 1.0;
            if (movement.y < 0.0) {
                Vec3 normalized = movement.normalize();
                f4 = 1.0 - Math.pow(-normalized.y, 1.5);
            }
            double radians = f4 * (-Math.PI / 2.0) + (1.0 - f4) * Math.toRadians(-15.0);
            return Math.toDegrees(radians);
        }
        if (crouching) {
            return -45.0;
        }
        return -15.0;
    }

    /**
     * 动画输入分别是 {@code -kinetic.head_yaw} 与 {@code -kinetic.head_pitch}。
     * {@code kinetic.head_yaw} 是服务端样本中 netHeadYaw 的值，{@code head_pitch} 是 -XRot。
     */
    static float yawSpringTarget(Player player) {
        float headYaw = -Mth.clamp(Mth.wrapDegrees(player.getYHeadRot() - player.yBodyRot),
                -85.0F, 85.0F);
        return -headYaw;
    }

    static float pitchSpringTarget(Player player) {
        float headPitch = -player.getXRot();
        return -headPitch;
    }
}
