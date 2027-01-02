package com.kinetic.hitbox;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 从内置动画资源里采样骨骼姿态：只认**可确定性求值**的那一小部分语法。
 *
 * <p>为什么需要它：蹲伏、骑乘这类动作是循环动画，没有"静止帧"可取。要得到一副覆盖整个循环的
 * 基形，必须按相位采样再取包络。采样只在烘焙期发生，产物是一组固定的盒；运行期不碰动画数据。
 *
 * <p>刻意不实现完整 Molang：命中判定必须能在服务端确定复现。除数值常量、关键帧与
 * {@code kinetic.bone_rot}/{@code kinetic.head_*}/prone 混合式外，仅对 {@code elytra_fly}
 * 额外接受由 {@link PlayerElytraPoseTracker} 按服务端状态重建的 {@code kinetic.elytra_rot_z}
 * 与精确的 {@code kinetic.second_order('鞘翅yaw'/'鞘翅pitch', ...)}。其它表达式按 0 处理并
 * 记入 {@link #unsupported()}，由调用方决定整组回退。
 */
final class AnimationPoseSampler {

    private static final Pattern BONE_ROT =
            Pattern.compile("kinetic\\.bone_rot\\('([^']+)'\\)\\.([xyz])");
    private static final Pattern BLEND = Pattern.compile(
            "(.+?)\\*\\(1-([A-Za-z0-9_.]+)\\)\\+\\(?(-?[0-9.]+)\\)?\\*([A-Za-z0-9_.]+)");
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

    private final Clips clips;
    private final Map<String, String> unsupported = new LinkedHashMap<>();
    /** 混合进度（{@code kinetic.prone_roll} 之类）。 */
    private double progress = 1.0;
    /**
     * 头部朝向与潜行状态。运行期由服务端样本提供，表达式会求值到当前骨骼旋转；
     * 不再把固定头部朝向烘进静态包围盒。
     */
    private double headYaw;
    private double headPitch;
    private boolean sneaking;
    private double elytraRotZDegrees;
    private double elytraYawSpringDegrees;
    private double elytraPitchSpringDegrees;
    private boolean elytraStateKnown;

    AnimationPoseSampler(JsonObject animationFile) {
        this(new Clips(animationFile));
    }

    AnimationPoseSampler(Clips clips) {
        this.clips = clips;
    }

    void progress(double value) {
        this.progress = value;
    }

    /** 运行期由服务端 yHeadRot-yBodyRot、XRot 与潜行状态给出。 */
    void head(double yaw, double pitch, boolean isSneaking) {
        this.headYaw = yaw;
        this.headPitch = pitch;
        this.sneaking = isSneaking;
    }

    /** 运行期由 {@link PlayerElytraPoseTracker} 给出的鞘翅渲染变量（角度制）。 */
    void elytra(HitPoseSample.ElytraPose pose) {
        this.elytraRotZDegrees = pose.rotZDegrees();
        this.elytraYawSpringDegrees = pose.yawSpringDegrees();
        this.elytraPitchSpringDegrees = pose.pitchSpringDegrees();
        this.elytraStateKnown = true;
    }

    boolean has(String animation) {
        JsonObject all = clips.animations.getAsJsonObject("animations");
        return all != null && all.has(animation);
    }

    Map<String, String> unsupported() {
        return unsupported;
    }

    /**
     * 把某动作在 {@code time} 时刻的角度与位移写进 {@code builder}。
     *
     * @param upstream 解析 {@code bone_rot} 时读取的上游姿态；{@code null} 表示按 0 处理
     */
    void apply(HitRigBuilder builder, String animation, double time, AnimationPoseSampler upstream) {
        JsonObject all = clips.animations.getAsJsonObject("animations");
        if (all == null || !all.has(animation)) {
            return;
        }
        JsonObject bones = all.getAsJsonObject(animation).getAsJsonObject("bones");
        if (bones == null) {
            return;
        }
        for (String bone : bones.keySet()) {
            // 无盒骨骼（定位器、molang 变量载体）的通道不影响受击形状，不能因其表达式失败拖垮整副 rig。
            int index = builder.template().indexOf(bone);
            if (index < 0 || !builder.template().drivesGeometry(index)) {
                continue;
            }
            JsonObject channels = bones.getAsJsonObject(bone);
            double[] rot = channel(animation, bone, channels, "rotation", time, upstream);
            double[] pos = channel(animation, bone, channels, "position", time, upstream);
            if (rot != null) {
                builder.rotate(index, rot[0], rot[1], rot[2]);
            }
            if (pos != null) {
                // 动画位移是模型坐标：X 镜像，Y/Z 原样。
                builder.translate(index, -pos[0], pos[1], pos[2]);
            }
        }
    }

    /**
     * 取某个通道在 {@code time} 时刻的值。
     *
     * <p>关键帧之间**线性插值**。这一点不能省：早先取"最近关键帧"，采样器在时间上就是分段常数，
     * 相位网格加密到 96 或 960 都只访问到同一批关键帧（实测 walk 三种密度去重后都是 20 个姿态），
     * 于是"包含所有相位"变成了空话——真实动画在关键帧之间是连续插值的，那些帧从未被覆盖。
     */
    private double[] channel(String animation, String bone, JsonObject channels, String name,
                             double time, AnimationPoseSampler upstream) {
        if (!channels.has(name)) {
            return null;
        }
        JsonElement element = channels.get(name);
        if (element.isJsonArray()) {
            return triple(element.getAsJsonArray(), upstream);
        }
        if (!element.isJsonObject()) {
            return null;
        }
        Track track = clips.tracks.computeIfAbsent(new ChannelKey(animation, bone, name),
                ignored -> Track.parse(element.getAsJsonObject()));
        if (track.times.length == 0 || Double.isNaN(time)) {
            return null;
        }
        int index = Arrays.binarySearch(track.times, time == 0.0 ? 0.0 : time);
        if (index >= 0) {
            return valueAt(track.values[index], upstream);
        }
        int after = -index - 1;
        if (after == 0) {
            return valueAt(track.values[0], upstream);
        }
        int before = after - 1;
        if (after == track.times.length) {
            return valueAt(track.values[before], upstream);
        }
        double[] a = valueAt(track.values[before], upstream);
        double[] b = valueAt(track.values[after], upstream);
        if (a == null || b == null) {
            return a != null ? a : b;
        }
        double k = (time - track.times[before]) / (track.times[after] - track.times[before]);
        return new double[]{
                a[0] + (b[0] - a[0]) * k,
                a[1] + (b[1] - a[1]) * k,
                a[2] + (b[2] - a[2]) * k};
    }

    private double[] valueAt(JsonElement value, AnimationPoseSampler upstream) {
        if (value.isJsonObject() && value.getAsJsonObject().has("post")) {
            value = value.getAsJsonObject().get("post");
        }
        return value.isJsonArray() ? triple(value.getAsJsonArray(), upstream) : null;
    }

    /** One index per read-only animation resource. Values still evaluate against the current sample. */
    static final class Clips {
        private final JsonObject animations;
        private final Map<ChannelKey, Track> tracks = new ConcurrentHashMap<>();

        Clips(JsonObject animations) {
            this.animations = animations;
        }
    }

    private record ChannelKey(String animation, String bone, String channel) {
    }

    private record Track(double[] times, JsonElement[] values) {
        static Track parse(JsonObject keys) {
            Map<Double, JsonElement> sorted = new TreeMap<>();
            for (var entry : keys.entrySet()) {
                try {
                    double time = Double.parseDouble(entry.getKey());
                    if (!Double.isNaN(time)) {
                        sorted.putIfAbsent(time == 0.0 ? 0.0 : time, entry.getValue());
                    }
                } catch (NumberFormatException ignored) {
                    // Ignore non-numeric metadata, as in the original scan.
                }
            }
            double[] times = new double[sorted.size()];
            JsonElement[] values = new JsonElement[sorted.size()];
            int index = 0;
            for (var entry : sorted.entrySet()) {
                times[index] = entry.getKey();
                values[index++] = entry.getValue();
            }
            return new Track(times, values);
        }
    }

    private double[] triple(JsonArray array, AnimationPoseSampler upstream) {
        if (array.size() < 3) {
            return null;
        }
        return new double[]{
                scalar(array.get(0), upstream),
                scalar(array.get(1), upstream),
                scalar(array.get(2), upstream)};
    }

    private double scalar(JsonElement element, AnimationPoseSampler upstream) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return element.getAsDouble();
        }
        if (!element.isJsonPrimitive()) {
            return 0;
        }
        String text = element.getAsString().trim();
        if (NUMBER.matcher(text).matches()) {
            return Double.parseDouble(text);
        }
        AnimationPoseSampler source = upstream == null ? this : upstream;
        try {
            double value = new PoseExpression(text, source::pose, progress,
                    headYaw, headPitch, sneaking,
                    elytraRotZDegrees, elytraYawSpringDegrees,
                    elytraPitchSpringDegrees, elytraStateKnown).evaluate();
            if (!Double.isFinite(value)) {
                // `1/0`、`0/0` 语法合法但结果是 Inf/NaN：必须当作"求不出来"，
                // 否则它会一路流进盒尺寸，最后在 RigBox 的校验里抛异常而不是回退。
                unsupported.put(text, "non-finite: " + value);
                return 0;
            }
            return value;
        } catch (RuntimeException e) {
            // 不认识的写法一律记下来：上层据此整组回退，绝不静默当成 0。
            unsupported.put(text, e.getMessage() == null ? text : e.getMessage());
            return 0;
        }
    }

    private double[] pose(String bone) {
        return cached == null ? null : cached.get(bone);
    }

    private Map<String, double[]> cached;

    /** 记录"刚应用完的这一层"的骨骼角度，供下游层读 {@code bone_rot}。 */
    void snapshot(HitRigBuilder builder) {
        RigBone[] bones = builder.template().bones();
        Map<String, double[]> map = new LinkedHashMap<>();
        for (int i = 0; i < bones.length; i++) {
            map.put(bones[i].name(), builder.rotationOf(i));
        }
        cached = map;
    }
}
