package com.kinetic.hitbox;

import com.google.gson.JsonObject;
import com.kinetic.capability.ModelInfoCapabilityProvider;
import com.kinetic.capability.ModelSelectionService;
import com.kinetic.model.catalog.builtin.BuiltinModelIndex;
import com.kinetic.model.service.ServerModelService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/** 按服务端样本求值内置玩家动画，生成与可见动作对应的逐立方体命中形状。 */
public final class HitPoseFactory {
    interface GunAnimationProvider {
        @Nullable
        GunPose resolve(Player player, ProjectilePlayerHitQuery.SupportedPose pose,
                        boolean moving, boolean sprinting);
    }

    /**
     * 枪械频道选中的动画：主频道提供 hold/aim/run/climb，一次性频道提供开火/换弹/近战覆盖，
     * 与客户端“主频道 + fire 频道”两层实际叠法一致。
     */
    record GunPose(String animationName, @Nullable String overlayAnimation, double overlayTime) {
    }

    private record PoseAssets(RigTemplate template, JsonObject main, JsonObject tac,
                              AnimationPoseSampler.Clips mainClips, AnimationPoseSampler.Clips tacClips,
                              Set<String> tacAnimations) {
    }

    private static final class CacheEntry {
        private long tick;
        private long signature;
        private String modelId;
        private boolean outerLayer;
        private HitRigBuilder builder;
        private HitRig rig;
    }

    private static final Map<String, PoseAssets> ASSETS = new ConcurrentHashMap<>();
    private static final Map<Player, CacheEntry> RIG_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Player, ModelEntry> MODEL_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile GunAnimationProvider gunProvider;

    private record ModelEntry(long tick, String modelId) {
    }

    private HitPoseFactory() {
    }

    static void registerGunAnimationProvider(GunAnimationProvider provider) {
        gunProvider = Objects.requireNonNull(provider);
    }

    static boolean gunAnimationProviderPresent() {
        return gunProvider != null;
    }

    /**
     * 内置模型是否带有某个 TaCZ 动画名。客户端 ConditionTAC 允许按具体枪 id
     * （{@code tac:hold$tacz:minigun}）覆盖通用枪型动画；服务端必须用同一份资源
     * 判断，只有确实存在该动画时才选中，否则仍回退到枪型分类。
     */
    static boolean hasGunAnimation(Player player, String animationName) {
        PoseAssets assets = assets(hitboxModelId(player), PlayerHitboxLayer.outerSkin());
        if (assets == null) {
            return false;
        }
        return assets.tacAnimations().contains(animationName);
    }

    public static String modelFor(Player player) {
        long tick = player.level().getGameTime();
        ModelEntry cached = MODEL_CACHE.get(player);
        if (cached != null && cached.tick() == tick) {
            return cached.modelId();
        }
        String result = BuiltinModelIndex.INTRINSIC_DEFAULT_PATH.value();
        try {
            var capability = player.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP)
                    .resolve().orElse(null);
            if (capability != null) {
                var snapshot = ServerModelService.current().flatMap(ServerModelService::catalog).orElse(null);
                if (snapshot != null) {
                    result = ModelSelectionService.displayId(capability, snapshot);
                }
            }
        } catch (RuntimeException ignored) {
            // 模型服务尚不可用时只保留内置默认；不会把未知模型映射到 Steve。
        }
        MODEL_CACHE.put(player, new ModelEntry(tick, result));
        return result;
    }

    /**
     * 命中形状使用的服务端人形骨架。玩家当前选择的是非内置模型时，仍用内置 Steve
     * 骨架近似，而不是把整个玩家退回原版 AABB；动作分类、姿态与动画时间仍按真实
     * 服务端状态求值。命中体验的主路径不能因为“模型没被严格识别”而消失。
     */
    static String hitboxModelId(Player player) {
        String modelId = modelFor(player);
        return BuiltinModelIndex.isBuiltinPlayerModel(modelId)
                ? modelId : BuiltinModelIndex.INTRINSIC_DEFAULT_PATH.value();
    }

    @Nullable
    private static GunPose gunFor(Player player, ProjectilePlayerHitQuery.SupportedPose pose,
                                  boolean moving, boolean sprinting) {
        GunAnimationProvider provider = gunProvider;
        if (provider == null) {
            return null;
        }
        try {
            return provider.resolve(player, pose, moving, sprinting);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static HitPoseSample live(Player player) {
        return live(player, player.position(), new Vec3(player.getX() - player.xOld,
                player.getY() - player.yOld, player.getZ() - player.zOld));
    }

    /**
     * 历史采样入口：速度直接取当前样本位置与上一个 KINETIC 样本位置之差，在一个样本内
     * 完成构造；旧实现先构造 `live()` 再复制替换速度，会用同一批状态分配两枚样本。
     */
    static HitPoseSample liveForHistory(Player player, @Nullable Vec3 previousPosition) {
        Vec3 position = player.position();
        Vec3 velocity = previousPosition == null ? Vec3.ZERO
                : position.subtract(previousPosition);
        return live(player, position, velocity);
    }

    private static HitPoseSample live(Player player, Vec3 position, Vec3 velocity) {
        var pose = ProjectilePlayerHitQuery.supportedPose(player);
        boolean moving = Math.abs(player.walkAnimation.speed()) > 0.05f;
        boolean sprinting = player.isSprinting();
        float headYaw = -Mth.clamp(Mth.wrapDegrees(player.getYHeadRot() - player.yBodyRot), -85f, 85f);
        boolean sneaking = player.onGround() && player.getPose() == Pose.CROUCHING;
        double animationTime = PlayerHitPoseClock.elapsedSeconds(player, pose, moving, sprinting,
                PlayerHitPoseClock.ladderDirection(player));
        if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            // 不支持的姿态不会进入形状求值（命中帧会用当前姿态或回退），不需要求值枪械
            // 动画、模型目录和鞘翅弹簧；时间轴仍照常推进，回到支持姿态时时钟行为不变。
            return new HitPoseSample(player.level().getGameTime(), position, velocity,
                    player.yBodyRot, player.yBodyRot, headYaw, -player.getXRot(), pose,
                    BuiltinModelIndex.INTRINSIC_DEFAULT_PATH.value(), null, animationTime,
                    moving, sprinting, sneaking, null, 0.0, player.getBoundingBox(), null);
        }
        float renderYaw = renderYaw(player, player.yBodyRot);
        GunPose gun = gunFor(player, pose, moving, sprinting);
        HitPoseSample.ElytraPose elytra = pose == ProjectilePlayerHitQuery.SupportedPose.ELYTRA
                ? PlayerElytraPoseTracker.sample(player) : null;
        return new HitPoseSample(player.level().getGameTime(), position, velocity,
                player.yBodyRot, renderYaw, headYaw, -player.getXRot(), pose, hitboxModelId(player),
                gun == null ? null : gun.animationName(), animationTime, moving,
                sprinting, sneaking, gun == null ? null : gun.overlayAnimation(),
                gun == null ? 0.0 : gun.overlayTime(), player.getBoundingBox(), elytra);
    }

    /**
     * 复刻 {@code GeoReplacedEntityRenderer.setupRotations}：爬梯时若脚下是可水平定向的
     * 攀爬方块（梯子），模型朝向改为方块 FACING 的反方向；藤蔓等没有 FACING 的保持不变。
     * 这个朝向只改变渲染器的世界朝向，不改变动画表达式的 bodyYaw/headYaw。
     */
    static float renderYaw(Player player, float bodyYaw) {
        if (!player.onClimbable()) {
            return bodyYaw;
        }
        Optional<BlockPos> climbable = player.getLastClimbablePos();
        if (climbable.isEmpty()) {
            return bodyYaw;
        }
        BlockState state = player.level().getBlockState(climbable.get());
        Optional<Direction> facing = state.getOptionalValue(HorizontalDirectionalBlock.FACING);
        return facing.map(direction -> (float) (direction.getOpposite().get2DDataValue() * 90))
                .orElse(bodyYaw);
    }

    @Nullable
    static HitRig rigFor(Player player, HitPoseSample sample) {
        if (sample.pose() == ProjectilePlayerHitQuery.SupportedPose.PLAY_DEAD) {
            return PlayDeadHitRigProvider.rig(player, sample.tick());
        }
        boolean outerLayer = PlayerHitboxLayer.outerSkin();
        long signature = signature(sample);
        CacheEntry entry = RIG_CACHE.get(player);
        if (entry != null && entry.tick == sample.tick() && entry.signature == signature
                && entry.outerLayer == outerLayer) {
            return entry.rig;
        }
        if (entry == null) {
            entry = new CacheEntry();
            RIG_CACHE.put(player, entry);
        }
        PoseAssets assets = assets(sample.modelId(), outerLayer);
        if (entry.builder == null || !sample.modelId().equals(entry.modelId)
                || entry.outerLayer != outerLayer) {
            entry.builder = assets == null ? null : new HitRigBuilder(assets.template());
            entry.modelId = sample.modelId();
            entry.outerLayer = outerLayer;
        }
        entry.rig = entry.builder == null ? null : build(sample, entry.builder, assets);
        entry.tick = sample.tick();
        entry.signature = signature;
        return entry.rig;
    }

    /** 无缓存构建入口：动画几何回归测试直接用它，避免 Player/Forge 服务端。 */
    @Nullable
    static HitRig build(HitPoseSample sample) {
        return build(sample, PlayerHitboxLayer.outerSkin());
    }

    @Nullable
    static HitRig build(HitPoseSample sample, boolean outerLayer) {
        PoseAssets assets = assets(sample.modelId(), outerLayer);
        return assets == null ? null : build(sample, new HitRigBuilder(assets.template()), assets);
    }

    /**
     * 抓取当前动画姿态的完整骨架世界矩阵，供服务端装死布娃娃初始化。只读取服务端可复算的
     * 同一套动画（不含客户端骨骼），低频调用。
     */
    @Nullable
    public static HitBonePose captureBonePose(HitPoseSample sample) {
        PoseAssets assets = assets(sample.modelId(), false);
        if (assets == null) {
            return null;
        }
        var builder = new HitRigBuilder(assets.template());
        HitRig rig = build(sample, builder, assets);
        if (rig == null || !rig.isBuilt()) {
            return null;
        }
        double[] current = builder.worldMatrices();
        var restBuilder = new HitRigBuilder(assets.template());
        restBuilder.reset();
        HitRig restRig = restBuilder.rebuild();
        if (!restRig.isBuilt()) {
            return null;
        }
        return new HitBonePose(assets.template(), current, restBuilder.worldMatrices());
    }

    @Nullable
    private static HitRig build(HitPoseSample sample, HitRigBuilder builder, PoseAssets assets) {
        if (assets == null) {
            return null;
        }
        builder.reset();
        AnimationPoseSampler main = new AnimationPoseSampler(assets.mainClips());
        main.head(sample.headYaw(), sample.pitch(), sample.sneaking());
        if (sample.pose() == ProjectilePlayerHitQuery.SupportedPose.ELYTRA) {
            if (sample.elytra() == null) {
                return null;
            }
            main.elytra(sample.elytra());
        }
        String base = switch (sample.pose()) {
            case PRONE -> sample.moving() ? "climb" : "climbing";
            case CROUCHING -> sample.moving() ? "sneak" : "sneaking";
            case STANDING -> sample.moving() ? (sample.sprinting() ? "run" : "walk") : "idle";
            case ELYTRA -> "elytra_fly";
            case LADDER -> ladderAnimation(sample.velocity().y);
            case PLAY_DEAD, UNSUPPORTED -> null;
        };
        if (base == null || !main.has(base)) {
            return null;
        }
        boolean timeDriven = sample.moving()
                || sample.pose() == ProjectilePlayerHitQuery.SupportedPose.ELYTRA
                || sample.pose() == ProjectilePlayerHitQuery.SupportedPose.LADDER;
        main.apply(builder, base, timeDriven
                ? time(assets.main(), base, sample.animationTime(), false) : 0.0, null);
        if (!main.unsupported().isEmpty()) {
            return null;
        }

        if (sample.gunAnimation() != null) {
            AnimationPoseSampler gun = new AnimationPoseSampler(assets.tacClips());
            gun.head(sample.headYaw(), sample.pitch(), sample.sneaking());
            if (gun.has(sample.gunAnimation())) {
                double time = sample.moving() ? sample.animationTime() : 0.0;
                gun.apply(builder, sample.gunAnimation(),
                        time(assets.tac(), sample.gunAnimation(), time, false), null);
                if (!gun.unsupported().isEmpty()) {
                    return null;
                }
            }
            // 枪械动画是叠加层：资源里没有这一条时保持基础姿态即可。动作分类与
            // 身体形状仍然有效，不能因为一个可选枪械动画缺失就整发退回原版 AABB。
        }
        if (sample.gunOverlayAnimation() != null) {
            AnimationPoseSampler overlay = new AnimationPoseSampler(assets.tacClips());
            overlay.head(sample.headYaw(), sample.pitch(), sample.sneaking());
            if (overlay.has(sample.gunOverlayAnimation())) {
                overlay.apply(builder, sample.gunOverlayAnimation(),
                        time(assets.tac(), sample.gunOverlayAnimation(),
                                sample.gunOverlayTime(), true), null);
                if (!overlay.unsupported().isEmpty()) {
                    return null;
                }
            }
        }
        // 客户端 CustomHumanoidEntity.codeAnimation 在所有动画频道之后，把实体数据里的
        // headPitch / netHeadYaw 再加到 Head 骨骼的渲染空间旋转上。服务端此前只把这两个值
        // 喂给 Molang，没有做这一步，导致所有不使用 kinetic.head_yaw 的头部转向丢失。
        // rotationOf 返回模型 JSON 符号；rotX/rotY 在渲染空间取负，所以这里减去增量。
        int head = builder.template().indexOf("Head");
        if (head < 0) {
            return null;
        }
        double[] headRotation = builder.rotationOf(head);
        builder.rotate(head, headRotation[0] - sample.pitch(),
                headRotation[1] - sample.headYaw(), headRotation[2]);
        HitRig rig = builder.rebuild();
        return rig.isBuilt() ? rig : null;
    }

    private static long signature(HitPoseSample sample) {
        long hash = sample.pose().ordinal();
        hash = 31 * hash + sample.modelId().hashCode();
        hash = 31 * hash + Float.floatToIntBits(sample.bodyYaw());
        hash = 31 * hash + Float.floatToIntBits(sample.renderYaw());
        hash = 31 * hash + (sample.gunAnimation() == null ? 0 : sample.gunAnimation().hashCode());
        hash = 31 * hash + Double.doubleToLongBits(sample.animationTime());
        hash = 31 * hash + (sample.gunOverlayAnimation() == null ? 0
                : sample.gunOverlayAnimation().hashCode());
        hash = 31 * hash + Double.doubleToLongBits(sample.gunOverlayTime());
        hash = 31 * hash + Float.floatToIntBits(sample.headYaw());
        hash = 31 * hash + Float.floatToIntBits(sample.pitch());
        hash = 31 * hash + (sample.moving() ? 1 : 0);
        hash = 31 * hash + (sample.sprinting() ? 1 : 0);
        hash = 31 * hash + (sample.sneaking() ? 1 : 0);
        hash = 31 * hash + PlayerHitPoseClock.ladderDirection(sample.velocity().y);
        if (sample.elytra() != null) {
            hash = 31 * hash + Double.doubleToLongBits(sample.elytra().rotZDegrees());
            hash = 31 * hash + Double.doubleToLongBits(sample.elytra().yawSpringDegrees());
            hash = 31 * hash + Double.doubleToLongBits(sample.elytra().pitchSpringDegrees());
        }
        return hash;
    }

    private static String ladderAnimation(double verticalVelocity) {
        return switch (PlayerHitPoseClock.ladderDirection(verticalVelocity)) {
            case 1 -> "ladder_up";
            case -1 -> "ladder_down";
            default -> "ladder_stillness";
        };
    }

    private static double time(JsonObject animations, String name, double phase, boolean clamp) {
        var all = animations.getAsJsonObject("animations");
        if (all == null || !all.has(name)) {
            return 0.0;
        }
        var node = all.getAsJsonObject(name);
        double length = node.has("animation_length") ? node.get("animation_length").getAsDouble() : 1.0;
        if (!(length > 0.0) || !Double.isFinite(length)) {
            return 0.0;
        }
        if (clamp) {
            return Math.max(0.0, Math.min(phase, length));
        }
        double value = phase % length;
        return value < 0.0 ? value + length : value;
    }

    @Nullable
    private static PoseAssets assets(String modelId, boolean outerLayer) {
        if (!BuiltinModelIndex.isBuiltinPlayerModel(modelId)) {
            return null;
        }
        String key = modelId + (outerLayer ? "|outer" : "|inner");
        return ASSETS.computeIfAbsent(key, ignored -> {
            String root = "/assets/kinetic/builtin/" + modelId + "/";
            var bones = BuiltinRig.bones(root + "models/main.json");
            if (bones == null) {
                return null;
            }
            RigTemplate template = PerBoneBoxes.bakePerCube(modelId, bones, 1.0, 1.0, outerLayer);
            JsonObject main = BaseShapes.readAnimationsFromClasspath(
                    root + "animations/main.animation.json");
            JsonObject tac = BaseShapes.readAnimationsFromClasspath(
                    root + "animations/tac.animation.json");
            Set<String> tacAnimations = Set.of();
            var animationNode = tac.get("animations");
            if (animationNode != null && animationNode.isJsonObject()) {
                tacAnimations = Set.copyOf(animationNode.getAsJsonObject().keySet());
            }
            return new PoseAssets(template, main, tac, new AnimationPoseSampler.Clips(main),
                    new AnimationPoseSampler.Clips(tac), tacAnimations);
        });
    }
}
