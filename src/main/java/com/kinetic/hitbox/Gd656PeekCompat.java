package com.kinetic.hitbox;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * GD656Peek（0.1.1）探头姿态的只读兼容层。
 *
 * <p>GD656Peek 在服务端保存插值中的探头角度与侧移，客户端用它给玩家模型做整体侧倾
 * （未安装 PlayerAnimator 时的 legacy 渲染，以及 KINETIC 替换玩家渲染时的兜底）。
 * 这里只读取 {@code PeekServerRuntime} 的两个公开静态 getter；缺少模组、版本不含该
 * 类或读取失败时全部返回空，不改变任何命中逻辑。所有值都来自服务端，不读取客户端骨骼。
 *
 * <p>侧倾仿射与 GD656Peek 在 {@code RenderPlayerEvent.Pre} 中对 PoseStack 施加的
 * legacy 变换一致：
 * {@code Ry(-bodyYaw) · Rz(angle) · T(shift,0,0) · Ry(bodyYaw)}，绕脚底原点。
 * 客户端在 PlayerAnimator 会接管 legacy 变换而 KINETIC 自定义模型又不消费其骨骼动画时，
 * 由 {@code Gd656PeekRenderCompat} 补上同一变换；因此命中窄相与服务端看到的整体侧倾保持一致。
 */
public final class Gd656PeekCompat {
    /** 与 GD656Peek 客户端默认 {@code maxAbs = 15} 对应的平移：{@code 0.15 * angle / 15}。 */
    private static final double SHIFT_PER_DEGREE = 0.01D;
    private static final double ANGLE_EPSILON = 0.05D;
    private static final String RUNTIME_CLASS = "org.mods.gd656peek.server.PeekServerRuntime";

    /** 服务端当前探头姿态；{@code angleDegrees} 为 GD656Peek 的符号约定。 */
    public record Lean(float angleDegrees, float lateralOffset) {
        public boolean active() {
            return Math.abs(angleDegrees) > ANGLE_EPSILON;
        }
    }

    private static final class CacheEntry {
        private long tick = Long.MIN_VALUE;
        private Lean lean;
    }

    private static final Map<Player, CacheEntry> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile boolean initialised;
    private static volatile boolean available;
    private static Method currentAngle;
    private static Method currentOffset;

    private Gd656PeekCompat() {
    }

    private static boolean initialise() {
        if (!initialised) {
            synchronized (Gd656PeekCompat.class) {
                if (!initialised) {
                    try {
                        Class<?> runtime = Class.forName(RUNTIME_CLASS, false,
                                Gd656PeekCompat.class.getClassLoader());
                        currentAngle = runtime.getMethod("getCurrentAngle", ServerPlayer.class);
                        currentOffset = runtime.getMethod("getCurrentOffset", ServerPlayer.class);
                        available = true;
                    } catch (Throwable ignored) {
                        currentAngle = null;
                        currentOffset = null;
                        available = false;
                    }
                    initialised = true;
                }
            }
        }
        return available;
    }

    /** 是否检测到带服务端运行态的 GD656Peek。 */
    public static boolean isPresent() {
        return initialise();
    }

    /**
     * 当前服务端探头状态；非 ServerPlayer、模组缺失或角度为 0 时返回 {@code null}。
     * 同一 tick 内对同一玩家复用读取结果，避免每个子弹候选都反射两次。
     */
    @Nullable
    public static Lean activeLean(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer) || !initialise()) {
            return null;
        }
        long tick = player.level().getGameTime();
        CacheEntry entry = CACHE.get(player);
        if (entry != null && entry.tick == tick) {
            return entry.lean;
        }
        Lean lean = null;
        try {
            float angle = ((Number) currentAngle.invoke(null, serverPlayer)).floatValue();
            float offset = ((Number) currentOffset.invoke(null, serverPlayer)).floatValue();
            if (Float.isFinite(angle) && Float.isFinite(offset) && Math.abs(angle) > ANGLE_EPSILON) {
                lean = new Lean(angle, offset);
            }
        } catch (Throwable ignored) {
            // 状态缺失时按未探头处理；不能因为兼容模组读取失败而取消原本的玩家形状。
        }
        if (entry == null) {
            entry = new CacheEntry();
            CACHE.put(player, entry);
        }
        entry.tick = tick;
        entry.lean = lean;
        return lean;
    }

    /**
     * 为候选粗筛保留探头后仍可达的余量。整体侧倾绕脚底，最大 30° 时 2 格高的模型
     * 横向移动约 1 格，再加 legacy 平移；只扩大候选收集，不扩大玩家实际 AABB 或命中形状。
     */
    public static AABB expandSearch(AABB box) {
        if (!initialise()) {
            return box;
        }
        return box.inflate(1.5D, 0.0D, 1.5D);
    }

    /**
     * 扩大粗筛后，只保留原搜索盒内的候选，以及正在探头的玩家。非玩家/未探头玩家即使被
     * 扩大后的盒捞到，也不得参与这次命中；否则会改变调用方原有候选范围。
     */
    public static boolean preserveCandidate(Entity candidate, AABB originalSearchBox) {
        return originalSearchBox.intersects(candidate.getBoundingBox())
                || (candidate instanceof Player player && activeLean(player) != null);
    }

    /** 世界相对坐标 → 去掉 legacy 侧倾后的相对坐标。 */
    public static void inverseLean(double x, double y, double z, float bodyYawDegrees,
                                   double angleDegrees, double[] out) {
        double yaw = Math.toRadians(bodyYawDegrees);
        double angle = Math.toRadians(angleDegrees);
        double cy = Math.cos(yaw);
        double sy = Math.sin(yaw);
        double ca = Math.cos(angle);
        double sa = Math.sin(angle);

        // M = Ry(-bodyYaw) · Rz(angle) · T(shift) · Ry(bodyYaw)
        // M^-1 = Ry(-bodyYaw) · T(-shift) · Rz(-angle) · Ry(bodyYaw)，
        // 按矩阵从右到左依次作用：Ry(bodyYaw), Rz(-angle), T(-shift), Ry(-bodyYaw)。
        double x1 = cy * x + sy * z;
        double z1 = -sy * x + cy * z;
        double x2 = ca * x1 + sa * y;
        double y2 = -sa * x1 + ca * y;
        x2 -= SHIFT_PER_DEGREE * angleDegrees;
        out[0] = cy * x2 - sy * z1;
        out[1] = y2;
        out[2] = sy * x2 + cy * z1;
    }

    /** 相对坐标 → 施加 legacy 侧倾后的相对坐标；与 "inverseLean 的逆" 一致，供测试与诊断使用。 */
    public static void forwardLean(double x, double y, double z, float bodyYawDegrees,
                                   double angleDegrees, double[] out) {
        double yaw = Math.toRadians(bodyYawDegrees);
        double angle = Math.toRadians(angleDegrees);
        double cy = Math.cos(yaw);
        double sy = Math.sin(yaw);
        double ca = Math.cos(angle);
        double sa = Math.sin(angle);

        double x1 = cy * x + sy * z;
        double z1 = -sy * x + cy * z;
        x1 += SHIFT_PER_DEGREE * angleDegrees;
        double x2 = ca * x1 - sa * y;
        double y2 = sa * x1 + ca * y;
        out[0] = cy * x2 - sy * z1;
        out[1] = y2;
        out[2] = sy * x2 + cy * z1;
    }

    /**
     * 只旋转一个相对位移向量，不叠加探头平移。用于把模型空间的 {@code (0, y, 0)}
     * 偏移换算成世界空间；渲染端的 {@code translate(0, 0.01, 0)} 位于探头旋转之后，
     * 所以不能简单地在世界 Y 上相加。
     */
    public static void forwardLeanVector(double x, double y, double z, float bodyYawDegrees,
                                         double angleDegrees, double[] out) {
        double yaw = Math.toRadians(bodyYawDegrees);
        double angle = Math.toRadians(angleDegrees);
        double cy = Math.cos(yaw);
        double sy = Math.sin(yaw);
        double ca = Math.cos(angle);
        double sa = Math.sin(angle);

        double x1 = cy * x + sy * z;
        double z1 = -sy * x + cy * z;
        double x2 = ca * x1 - sa * y;
        double y2 = sa * x1 + ca * y;
        out[0] = cy * x2 - sy * z1;
        out[1] = y2;
        out[2] = sy * x2 + cy * z1;
    }

    public static double shiftFor(double angleDegrees) {
        return SHIFT_PER_DEGREE * angleDegrees;
    }
}
