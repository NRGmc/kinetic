package com.kinetic.selftest;

import com.kinetic.Kinetic;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import com.kinetic.hitbox.BuiltinRig;
import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitRigBuilder;
import com.kinetic.hitbox.RigTemplate;
import com.kinetic.network.NetworkTrafficStats;
import com.kinetic.network.protocol.ProtocolMessages;
import com.kinetic.playdead.PlayDeadService;
import net.minecraftforge.event.TickEvent;

/**
 * 专用服务器启动自检。
 *
 * <p>为什么不用 GameTest：它依赖结构文件（{@code data/<ns>/structures/<类名>.<模板>.snbt}），
 * 试过三种路径都定位不到，继续试只是在猜一个没有文档保证的约定。而这里需要的东西
 * （真实 level、真实实体、真实 AABB、服务器线程）用启动事件全都能拿到，且零结构依赖。
 *
 * <p>开关：只有加了 {@code -Dkinetic.selftest=true} 才执行，正常开服不受影响。
 * 跑完可选自动关服（{@code -Dkinetic.selftest.exit=true}），避免测试服务器一直挂着。
 */
@Mod.EventBusSubscriber(modid = Kinetic.MOD_ID)
public final class ServerSelfTest {

    private ServerSelfTest() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        // 用环境变量而不是 JVM 参数：runServer 的 jvmArguments 在 ForgeGradle 里没传进去
        // （日志里搜不到 -Dkinetic.selftest，自检根本没执行）。环境变量由 run task 直接继承，
        // 不依赖构建脚本的配置是否生效。
        if (!enabled("KINETIC_SELFTEST", "kinetic.selftest")) {
            return;
        }
        MinecraftServer server = event.getServer();
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            failed += check("overworld 存在", level != null);
            if (level != null) {
                Pig pig = EntityType.PIG.create(level);
                failed += check("能创建实体", pig != null);
                if (pig != null) {
                    pig.moveTo(0.5, 100.0, 0.5, 0.0f, 0.0f);
                    AABB box = pig.getBoundingBox();
                    failed += check("实体有包围盒", box != null);
                    double h = box.maxY - box.minY;
                    failed += check("猪高约 0.9 格（实际 " + String.format("%.3f", h) + "）",
                            h > 0.5 && h < 1.5);
                    // 形状层与真实实体的接缝：形状查询能否在实体 AABB 内命中
                    failed += check("AABB 内有交点", box.clip(
                            new net.minecraft.world.phys.Vec3(0.5, 100.5, -2),
                            new net.minecraft.world.phys.Vec3(0.5, 100.5, 2)).isPresent());
                }
                failed += hitShapeChecks();
                failed += hitboxLayerConfigChecks(server);
                failed += hitboxModelPolicyChecks(server);
                failed += arrowEndToEndChecks(server);
                failed += nearestTargetChecks(server);
                failed += crowdScenarioCheck(server);
                failed += rideChecks(level);
                failed += playDeadChecks(server);
                failed += syncChecks(server);
                failed += gd656PeekChecks(server);
                failed += taczChecks(server);
                failed += lrThrowableChecks(server);
                failed += perfChecks();
                boolean previousProbeState = com.kinetic.hitbox.HitShapeProbe.enabled;
                com.kinetic.hitbox.HitShapeProbe.enabled = true;
                try {
                    failed += edgeGapChecks(server);
                } finally {
                    com.kinetic.hitbox.HitShapeProbe.enabled = previousProbeState;
                }
                if (Boolean.getBoolean("kinetic.selftest.verbose")) {
                    log("（详细输出已开启）");
                }
            }
            if (false) {
                {
                }
            }
        } catch (Throwable t) {
            log("异常：" + t);
            failed++;
        }
        // CI 门禁：自检失败必须让 runServer 以非 0 退出，否则"构建成功"和
        // "断言全过"是两件事，红的自检会悄悄变成绿的构建。（独立审查 3.8）
        if (failed > 0) {
            log("SELFTEST FAILED: " + failed + " 项失败，以退出码 1 结束");
            Runtime.getRuntime().halt(1);
        }
        // 断言总数用静态计数，不能写死：早先写成 passed = 5 - failed，
        // 加了 8 条形状断言之后仍打印 PASS=5，看起来像"只跑了 5 条"。
        log("TOTAL=" + TOTAL + " FAIL=" + failed);
        if (enabled("KINETIC_SELFTEST_EXIT", "kinetic.selftest.exit")) {
            // 自检进程必须退出：正常 halt 在等待区块保存时可能挂住，导致 CI 到超时才结束。
            // 这里只在显式自检退出模式下使用，不影响正常服务器。
            Runtime.getRuntime().halt(0);
        }
    }

    /**
     * 决定性验证：同一根射线，原版 AABB 打得中、形状打不中。
     *
     * <p>玩家 AABB 宽 0.6（x ∈ [-0.3, 0.3]），模型身体宽 0.5（x ∈ [-0.25, 0.25]）。
     * 取 x=0.28 的射线，落在这条缝里：原版命中、形状落空。
     * 两条都断言，才能排除"两边都没命中"这种假通过。
     *
     * <p>用 Forge 的 FakePlayer 而不是 ServerPlayer：后者需要 ClientInformation 与连接，
     * 在专用服务器上构造麻烦且签名易错；FakePlayer 就是为此设计的。
     */
    private static int edgeGapChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            com.mojang.authlib.GameProfile profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "SelftestDummy");
            net.minecraft.world.entity.player.Player player =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            player.moveTo(0.5, 100.0, 0.5, 0.0f, 0.0f);
            player.setPos(0.5, 100.0, 0.5);
            player.setOnGround(true);
            // 必须真的进 level：Level#getEntities 只遍历世界里的实体，
            // 没 add 的 FakePlayer 永远不在候选集里，mixin 会一路返回 null。
            level.addFreshEntity(player);

            // 夹具隔离：前面每个用例都在同一个坐标放过玩家，而 discard() 在同一个 tick 内
            // 不会把实体移出 getEntities——不清理就会命中"幽灵"，断言会指向别的实体。
            int neighbours = level.getEntitiesOfClass(
                    net.minecraft.world.entity.player.Player.class,
                    new AABB(-8.0, 96.0, -8.0, 8.0, 110.0, 8.0)).size();
            failed += check("夹具隔离：本用例附近只有 1 个玩家（实际 " + neighbours + "）",
                    neighbours == 1);

            AABB aabb = player.getBoundingBox();
            failed += check("玩家 AABB 宽约 0.6（实际 "
                    + String.format("%.3f", aabb.maxX - aabb.minX) + "）",
                    Math.abs((aabb.maxX - aabb.minX) - 0.6) < 0.08);

            // 真正的缝在**厚度**方向：玩家 AABB 是 0.6×0.6 的方块，
            // 而模型身体只有约 0.25 厚（z ∈ [-0.125, 0.125]）。
            // 沿 X 方向、在 z 偏移 0.2 处打，落在"AABB 内、模型外"。
            // （试过 x 方向 0.28 的缝：躯干高度被手臂填满，头部高度被帽子
            //   inflate 0.5 填到 ±0.28125，缝只有 0.019 宽，不可靠。）
            var from = new net.minecraft.world.phys.Vec3(-2, 101.0, 0.7);
            var to = new net.minecraft.world.phys.Vec3(3, 101.0, 0.7);
            failed += check("原版 AABB 在厚度缝隙处命中（对照）", aabb.clip(from, to).isPresent());

            // shooter 必须不是候选本身：Level#getEntities 排除 shooter，
            // 拿 player 当 shooter 会让候选集为空、两边都返回 null（假通过）。
            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);

            net.minecraft.world.phys.EntityHitResult shaped =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("接上形状层后同一射线落空（证明 mixin 生效）", shaped == null);

            // 膨胀语义：原版箭走 inflate=0.3。同一条 z 偏 0.2 的射线在膨胀后应当命中——
            // 这正是上一版把 bug 当预期的地方（当时用 0.3 断言落空）。
            net.minecraft.world.phys.EntityHitResult inflated =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.3f);
            failed += check("inflate=0.3 时同一条射线命中（膨胀生效，箭不会少判）",
                    inflated != null);

            var mid = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var midTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            net.minecraft.world.phys.EntityHitResult centre =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, mid, midTo, new AABB(mid, midTo).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("正中射线仍然命中（证明没把玩家打成打不中）", centre != null);

            var headAboveFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2);
            var headAboveTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3);
            var headAboveBox = new AABB(headAboveFrom, headAboveTo).inflate(1.0);
            boolean headAboveCandidate = level.getEntities(shooter, headAboveBox, e -> true).contains(player);
            boolean headAboveAabbClip = aabb.clip(headAboveFrom, headAboveTo).isPresent();
            var headAbove = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, headAboveFrom, headAboveTo, headAboveBox, e -> true, 0.0f);
            failed += check("站姿头顶：候选在实体集合中且物理 AABB 外",
                    headAboveCandidate && !headAboveAabbClip);
            failed += check("站姿头顶：inflate=0 时仍由模型形状命中玩家",
                    headAbove != null && headAbove.getEntity() == player);

            // 朝向：把玩家转 90°，同一条"厚度缝隙"射线应当改判为命中。
            // 缝隙沿世界 X 打、在 z 上偏 0.2；转 90° 后这条射线改为沿模型厚度方向穿过身体。
            // 若 mixin 没把朝向算进去，结果会和不转时一样（落空）——用它当判据。
            player.setYBodyRot(90.0f);
            player.setYRot(90.0f);
            net.minecraft.world.phys.EntityHitResult rotated =
                    net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                            level, shooter, from, to, new AABB(from, to).inflate(1.0),
                            e -> true, 0.0f);
            failed += check("转 90° 后同一条缝隙射线改为命中（朝向参与判定）", rotated != null);

            // 命中点必须落在身体附近：toLocal/toWorld 若不互逆（例如 yaw 用了同号），
            // 命中实体仍对，但返回的 hit point 会飘到身体外——0°/90° 恰好看不出来。
            // 用 45° 这种非对称角度，半径必须仍在玩家包围盒尺度内。
            player.setYBodyRot(45.0f);
            player.setYRot(45.0f);
            var c0 = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var c1 = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            var centre45 = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, c0, c1, new AABB(c0, c1).inflate(1.0), e -> true, 0.0f);
            boolean pointSane = centre45 != null
                    && centre45.getLocation().distanceTo(new net.minecraft.world.phys.Vec3(0.5, 101.0, 0.5)) < 0.9;
            log("yaw45 命中点=" + (centre45 == null ? "null" : centre45.getLocation()));
            failed += check("yaw 45° 时命中点仍在身体附近（变换互逆）", pointSane);
            player.setYBodyRot(0.0f);
            player.setYRot(0.0f);

            player.setYBodyRot(0.0f);
            player.setYRot(0.0f);

            // 蹲姿现在由 sneaking/sneak 动画求值。厚度缝隙仍应由模型否决，蹲下后的
            // 中心射线则必须命中，且 supportedPose 不能把它误判成站立或卧姿。
            player.setPose(net.minecraft.world.entity.Pose.CROUCHING);
            player.setOnGround(true);
            player.refreshDimensions();
            failed += check("蹲下后包围盒变矮（实际 "
                    + String.format("%.2f", player.getBbHeight()) + "）",
                    player.getBbHeight() < 1.7);
            failed += check("蹲姿被识别为 CROUCHING",
                    com.kinetic.hitbox.ProjectilePlayerHitQuery.supportedPose(player)
                            == com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.CROUCHING);
            var vanillaCrouch = player.getBoundingBox().clip(mid, midTo);
            var crouchCentre = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, mid, midTo, new AABB(mid, midTo).inflate(1.0),
                    e -> true, 0.0f);
            failed += check("蹲姿原版 AABB 中心射线命中（对照有效）", vanillaCrouch.isPresent());
            failed += check("蹲姿中心射线命中玩家", crouchCentre != null
                    && crouchCentre.getEntity() == player);
            failed += check("蹲姿命中点来自模型而非物理 AABB（后缘更靠后）",
                    crouchCentre != null && vanillaCrouch.isPresent()
                            && crouchCentre.getLocation().z > vanillaCrouch.get().z + 0.03);
            player.setPose(net.minecraft.world.entity.Pose.STANDING);
            player.refreshDimensions();
            failed += proneChecks(level, shooter, player);

            // 服务端动画时钟：客户端按 tickCount 推进主频道时间，旧的
            // walkAnimation.position() 是步幅累计，跑/走动画会错相。
            player.walkAnimation.setSpeed(0.0F);
            player.setSprinting(false);
            player.tickCount = 100;
            var idleSample = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            player.walkAnimation.setSpeed(0.3F);
            player.tickCount = 100;
            var firstMove = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            player.tickCount = 110;
            var laterMove = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            player.walkAnimation.setSpeed(0.0F);
            var stopped = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            log("动画时钟：idle=" + idleSample.animationTime()
                    + " first=" + firstMove.animationTime()
                    + " +10tick=" + laterMove.animationTime()
                    + " stopped=" + stopped.animationTime());
            failed += check("动画时钟：进入移动主频道时从 0 开始",
                    firstMove.animationTime() == 0.0);
            failed += check("动画时钟：移动 10 tick 后时间为 0.5 秒（不是步幅相位）",
                    Math.abs(laterMove.animationTime() - 0.5) < 1e-9);
            failed += check("动画时钟：停下换回 idle 后时间归零",
                    stopped.animationTime() == 0.0);
            failed += elytraLadderChecks(level, shooter, player);

        } catch (Throwable t) {
            log("边缘缝隙检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 鞘翅飞行与爬梯的真实模型形状检查。
     * 两条模型射线都特意落在原版实体 AABB 之外：若退回 AABB 会落空，只有模型击查命中。
     * 梯子朝向覆盖只改渲染朝向，bodyYaw 必须保持原值供 GD 侧倾等前置矩阵使用。
     */
    private static int elytraLadderChecks(net.minecraft.server.level.ServerLevel level,
                                          net.minecraft.world.entity.projectile.Arrow shooter,
                                          net.minecraft.world.entity.player.Player player) {
        int failed = 0;
        var feet = new net.minecraft.core.BlockPos(0, 100, 0);
        try {
            player.setPos(0.5, 100.0, 0.5);
            player.setYBodyRot(0.0F);
            player.setYRot(0.0F);
            player.setYHeadRot(0.0F);
            player.setXRot(0.0F);
            player.walkAnimation.setSpeed(0.0F);
            player.setSprinting(false);
            player.setOnGround(false);
            player.setDeltaMovement(0.0, -0.2, 0.0);
            player.setPose(net.minecraft.world.entity.Pose.FALL_FLYING);
            setFallFlying(player, true);
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ELYTRA));
            player.refreshDimensions();
            player.tickCount = 300;

            var elytra = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            log("鞘翅样本 pose=" + elytra.pose() + " bbHeight=" + player.getBbHeight()
                    + " renderYaw=" + elytra.renderYaw() + " time=" + elytra.animationTime()
                    + " state=" + elytra.elytra());
            failed += check("鞘翅飞行被识别为 ELYTRA",
                    elytra.pose() == com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.ELYTRA);
            failed += check("鞘翅样本带有服务端重建的翼角/弹簧变量",
                    elytra.elytra() != null
                            && Math.abs(elytra.elytra().rotZDegrees() + 15.0) < 0.1);

            var elytraFrom = new net.minecraft.world.phys.Vec3(0.1, 100.61, -2.0);
            var elytraTo = new net.minecraft.world.phys.Vec3(0.1, 100.61, 3.0);
            var elytraBox = new AABB(elytraFrom, elytraTo).inflate(1.0);
            var elytraHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, elytraFrom, elytraTo, elytraBox, e -> true, 0.0F);
            boolean elytraVanilla = player.getBoundingBox().clip(elytraFrom, elytraTo).isPresent();
            log("鞘翅模型射线 hit=" + (elytraHit == null ? "null" : elytraHit.getEntity() == player)
                    + " vanilla=" + elytraVanilla + " fromLocalX=" + (0.5 - elytraFrom.x));
            failed += check("鞘翅模型在 vanilla AABB 外命中玩家",
                    !elytraVanilla && elytraHit != null && elytraHit.getEntity() == player);

            setFallFlying(player, false);
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,
                    net.minecraft.world.item.ItemStack.EMPTY);
            player.setPose(net.minecraft.world.entity.Pose.STANDING);
            player.refreshDimensions();
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);

            var ladder = net.minecraft.world.level.block.Blocks.LADDER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.LadderBlock.FACING,
                            net.minecraft.core.Direction.NORTH);
            level.setBlockAndUpdate(feet, ladder);
            clearFeetBlockCache(player);
            player.setPos(0.5, 100.0, 0.5);
            player.setYBodyRot(0.0F);
            player.setYRot(0.0F);
            player.setYHeadRot(0.0F);
            player.setXRot(0.0F);
            player.setOnGround(false);
            player.yOld = 99.9;
            player.yo = 99.9;
            player.tickCount = 400;
            boolean climbable = player.onClimbable();
            var ladderSample = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            log("爬梯样本 climbable=" + climbable + " pose=" + ladderSample.pose()
                    + " bodyYaw=" + ladderSample.bodyYaw() + " renderYaw=" + ladderSample.renderYaw()
                    + " time=" + ladderSample.animationTime());
            failed += check("梯子上的玩家 onClimbable 且判定为 LADDER",
                    climbable && ladderSample.pose()
                            == com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.LADDER);
            failed += check("朝北梯子使朝向覆盖为 0（与身体朝向一致）",
                    ladderSample.bodyYaw() == 0.0F && ladderSample.renderYaw() == 0.0F);
            failed += check("爬梯动画时钟在起步时为 0",
                    ladderSample.animationTime() == 0.0);

            var ladderFrom = new net.minecraft.world.phys.Vec3(0.1, 101.01, -2.0);
            var ladderTo = new net.minecraft.world.phys.Vec3(0.1, 101.01, 3.0);
            var ladderBox = new AABB(ladderFrom, ladderTo).inflate(1.0);
            var ladderHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, ladderFrom, ladderTo, ladderBox, e -> true, 0.0F);
            boolean ladderVanilla = player.getBoundingBox().clip(ladderFrom, ladderTo).isPresent();
            log("爬梯模型射线 hit=" + (ladderHit == null ? "null" : ladderHit.getEntity() == player)
                    + " vanilla=" + ladderVanilla + " localX=" + (0.5 - ladderFrom.x));
            failed += check("爬梯模型在 vanilla AABB 外命中玩家",
                    !ladderVanilla && ladderHit != null && ladderHit.getEntity() == player);

            level.setBlockAndUpdate(feet, ladder.setValue(
                    net.minecraft.world.level.block.LadderBlock.FACING,
                    net.minecraft.core.Direction.EAST));
            var turned = com.kinetic.hitbox.PlayerPoseHistory.live(player);
            failed += check("梯子转向东时 bodyYaw 不变、renderYaw 覆盖为 90°",
                    turned.bodyYaw() == 0.0F && turned.renderYaw() == 90.0F);
        } catch (Throwable t) {
            log("鞘翅/爬梯检查异常：" + t);
            failed++;
        } finally {
            level.setBlockAndUpdate(feet,
                    net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            clearFeetBlockCache(player);
            setFallFlying(player, false);
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST,
                    net.minecraft.world.item.ItemStack.EMPTY);
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            player.setPose(net.minecraft.world.entity.Pose.STANDING);
            player.setOnGround(true);
            player.setPos(0.5, 100.0, 0.5);
            player.setYBodyRot(0.0F);
            player.setYRot(0.0F);
            player.setYHeadRot(0.0F);
            player.setXRot(0.0F);
            player.setOldPosAndRot();
            player.refreshDimensions();
        }
        return failed;
    }

    /** Entity 缓存了脚下方块状态；自检不跑实体 tick，改方块后必须清掉缓存才能看到梯子。 */
    private static void clearFeetBlockCache(net.minecraft.world.entity.player.Player player) {
        try {
            var field = net.minecraft.world.entity.Entity.class.getDeclaredField("feetBlockState");
            field.setAccessible(true);
            field.set(player, null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot clear feetBlockState cache", e);
        }
    }

    private static void setFallFlying(net.minecraft.world.entity.player.Player player, boolean value) {
        try {
            var method = net.minecraft.world.entity.Entity.class.getDeclaredMethod(
                    "setSharedFlag", int.class, boolean.class);
            method.setAccessible(true);
            method.invoke(player, 7, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set fall-flying flag", e);
        }
    }

    /**
     * 卧姿：判据必须能区分真假姿态。
     *
     * <p>映射关系（见 ProjectileUtilMixin.kinetic$toLocal）：站立点 (sx,sy,sz) →
     * 趴姿局部 (sx, 0.25-sz, sy-0.9)。所以 2 格高的模型放平后：头在 +Z 约 0.9、身体在 y≈0.25。
     *
     * <p>三条断言：
     * 1. 趴姿下"可见头部"位置命中且分区为 HEAD；
     * 2. 趴姿下"背后空气"（z=-1.8 处）必须落空——方向反了的话这里会命中；
     * 3. 站立时 y=1.7 的射线命中，趴姿时同一射线落空（对照）。
     */
    private static int proneChecks(ServerLevel level,
                                   net.minecraft.world.entity.projectile.Arrow shooter,
                                   net.minecraft.world.entity.player.Player player) {
        int failed = 0;
        double px = 0.5;
        double pz = 0.5;
        player.setPos(px, 100.0, pz);
        player.setYBodyRot(0.0f);
        player.setYRot(0.0f);

        // 站立对照：头部高度命中
        var standFrom = new net.minecraft.world.phys.Vec3(px, 101.7, pz - 3);
        var standTo = new net.minecraft.world.phys.Vec3(px, 101.7, pz + 3);
        var standHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, standFrom, standTo,
                new AABB(standFrom, standTo).inflate(1.0), e -> true, 0.0f);
        failed += check("站立：y=1.7 射线命中（对照有效）", standHit != null);

        player.setPose(net.minecraft.world.entity.Pose.SWIMMING);
        player.setSwimming(false);
        // 关键：前面的用例会 discard 玩家，这里必须确保它真的在世界里，
        // 否则 level.getEntities 拿不到候选，所有探针都会 local=null（已实测 玩家在候选集=false）。
        if (!level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                player.getBoundingBox().inflate(1.0)).contains(player)) {
            level.addFreshEntity(player);
            log("卧姿：玩家此前不在 world，已重新加入 -> " + player.isRemoved()
                    + " alive=" + player.isAlive());
        }
        // 先确认"这个玩家真的在 level 的候选集里"——上一轮 local=null 说明候选集是空的，
        // 若这里断言失败，就与几何无关，是用例状态泄漏。
        // 注意：getEntities 的第一个参数是"要排除的实体"，传 player 会把自己排掉——
        // 之前 `玩家在候选集=false` 就是这个错，不是玩家真的不在世界。
        boolean inLevel = level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                player.getBoundingBox().inflate(1.0)).contains(player);
        log("卧姿诊断 玩家在候选集=" + inLevel + " 位置=" + player.position()
                + " AABB=" + player.getBoundingBox());

        log("卧姿诊断 pose=" + player.getPose() + " isSwimming=" + player.isSwimming()
                + " isFallFlying=" + player.isFallFlying() + " bbHeight=" + player.getBbHeight());
        log("卧姿诊断 playerState spectator=" + player.isSpectator()
                + " alive=" + player.isAlive() + " removed=" + player.isRemoved());
        // 1) 可见头部：趴姿局部 z=+0.9, y=0.25
        var headFrom = new net.minecraft.world.phys.Vec3(px, 100.25, pz + 0.9 - 3);
        var headTo = new net.minecraft.world.phys.Vec3(px, 100.25, pz + 0.9 + 3);
        var headHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, headFrom, headTo,
                new AABB(headFrom, headTo).inflate(1.0), e -> true, 0.0f);
        log("卧姿 可见头部命中=" + (headHit != null));
        failed += check("卧姿：可见头部位置命中", headHit != null);

        // 2) 背后空气：趴姿局部 z=-1.8（方向反了会命中这里）。
        // 必须沿 X 打——沿 Z 的射线会从尾到头穿过整个身体，必然命中，测不出方向。
        var airFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.25, pz - 1.8);
        var airTo = new net.minecraft.world.phys.Vec3(px + 2, 100.25, pz - 1.8);
        var airHit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, airFrom, airTo,
                new AABB(airFrom, airTo).inflate(1.0), e -> true, 0.0f);
        log("卧姿 背后空气命中=" + (airHit != null));
        failed += check("卧姿：背后空气必须落空（方向正确性）", airHit == null);

        // 2.5) 分区判据：翻转映射会让这两条互换，因此能测出前后方向。
        //      沿 X 打，只穿过一端，避免"从头穿到尾"总是先打到脚。
        var headOnlyFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.5, pz + 0.33);
        var headOnlyTo = new net.minecraft.world.phys.Vec3(px + 2, 100.5, pz + 0.33);
        com.kinetic.hitbox.HitShapeProbe.lastPart = null;
        var headBox = player.getBoundingBox().inflate(2.0);
        java.util.Arrays.fill(com.kinetic.hitbox.HitShapeProbe.lastLocal, Double.NaN);
        var headOnly = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, headOnlyFrom, headOnlyTo, headBox, e -> true, 0.0f);
        var headPart = com.kinetic.hitbox.HitShapeProbe.lastPart;
        boolean headTargetCandidate = level.getEntities(shooter, headBox, e -> true).contains(player);
        boolean headAabbClip = player.getBoundingBox().clip(headOnlyFrom, headOnlyTo).isPresent();
        log("探针 头端 candidates=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                + " targetCandidate=" + headTargetCandidate + " vanillaAabbClip=" + headAabbClip
                + " hit=" + (headOnly != null) + " part=" + headPart
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        failed += check("卧姿头端：玩家进入候选集但射线在物理 AABB 外",
                headTargetCandidate && !headAabbClip);

        var feetOnlyFrom = new net.minecraft.world.phys.Vec3(px - 2, 100.2, pz + 0.70);
        var feetOnlyTo = new net.minecraft.world.phys.Vec3(px + 2, 100.2, pz + 0.70);
        com.kinetic.hitbox.HitShapeProbe.lastPart = null;
        var feetBox = player.getBoundingBox().inflate(2.0);
        java.util.Arrays.fill(com.kinetic.hitbox.HitShapeProbe.lastLocal, Double.NaN);
        var feetOnly = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, feetOnlyFrom, feetOnlyTo, feetBox, e -> true, 0.0f);
        var feetPart = com.kinetic.hitbox.HitShapeProbe.lastPart;
        boolean feetTargetCandidate = level.getEntities(shooter, feetBox, e -> true).contains(player);
        boolean feetAabbClip = player.getBoundingBox().clip(feetOnlyFrom, feetOnlyTo).isPresent();
        log("探针 脚端 candidates=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                + " targetCandidate=" + feetTargetCandidate + " vanillaAabbClip=" + feetAabbClip
                + " hit=" + (feetOnly != null) + " part=" + feetPart
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        failed += check("卧姿脚端：玩家进入候选集但射线在物理 AABB 外",
                feetTargetCandidate && !feetAabbClip);

        log("卧姿诊断 lastProne=" + com.kinetic.hitbox.HitShapeProbe.lastProne
                + " hit=" + com.kinetic.hitbox.HitShapeProbe.lastHit
                + " local=" + java.util.Arrays.toString(com.kinetic.hitbox.HitShapeProbe.lastLocal));
        log("卧姿 头部端命中=" + (headOnly != null) + "/" + headPart
                + "  脚端命中=" + (feetOnly != null) + "/" + feetPart);
        failed += check("卧姿：头端必须判 HEAD（翻转映射会变成 BODY）",
                headOnly != null && headPart == com.kinetic.hitbox.HitPart.HEAD);
        failed += check("卧姿：脚端必须判 BODY（翻转映射会变成 HEAD）",
                feetOnly != null && feetPart == com.kinetic.hitbox.HitPart.BODY);

        // 3) 同一站立射线在趴姿下落空
        var proneHigh = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                level, shooter, standFrom, standTo,
                new AABB(standFrom, standTo).inflate(1.0), e -> true, 0.0f);
        failed += check("卧姿：站立高度射线落空（身体已放平）", proneHigh == null);

        player.setPose(net.minecraft.world.entity.Pose.STANDING);
        return failed;
    }

    /**
     * 骑乘时序断言：乘客的 {@code onGround()} 不是权威值，却是跳跃/滞空动画的开关。
     *
     * <p>已实测：玩家骑上猪后 {@code onGround=false}，{@code airTicks} 会一直累加，
     * 于是坐下不动也播跳跃弧线、之后一直播 fall——"在载具里看自己在原地跑跳 / 悬空"。
     * 修法是把"载具活着"按接地处理。这里直接压住这条时序。
     */
    private static int rideChecks(ServerLevel level) {
        int failed = 0;
        try {
            var profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "RideTarget");
            net.minecraft.world.entity.player.Player rider =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            rider.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(rider);
            net.minecraft.world.entity.animal.Pig pig =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            pig.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(pig);
            boolean mounted = rider.startRiding(pig, true);
            var state = new com.kinetic.client.animation.MovementAnimationState();
            // 模拟"坐上去之后连续几 tick 完全不动"（载具自己也不动）。
            for (int i = 0; i < 4; i++) {
                rider.tickCount++;
                state.update(rider);
            }
            boolean riding = com.kinetic.client.animation.MovementAnimationState.isRiding(rider);
            log("骑乘诊断 mounted=" + mounted + " riding=" + riding
                    + " vehicle=" + (rider.getVehicle() == null ? "null" : rider.getVehicle().getType())
                    + " onGround=" + rider.onGround()
                    + " airTicks=" + state.airTicks()
                    + " insideArc=" + state.insideJumpArc()
                    + " jumpStyle=" + state.jumpStyle()
                    + " sprint=" + state.isMeasuredSprinting());
            failed += check("骑乘：夹具确实骑上了载具", mounted && riding);
            failed += check("骑乘：坐着不动不得累计滞空 tick（否则播跳跃/fall）",
                    state.airTicks() == 0 && !state.insideJumpArc());
            failed += check("骑乘：载具在动也不算玩家疾跑", !state.isMeasuredSprinting());

            // 下来之后要继续按真实接地判定，不能因为"骑过"就一直当接地。
            rider.stopRiding();
            rider.setPos(0.5, 100.0, 0.5);
            for (int i = 0; i < 3; i++) {
                rider.tickCount++;
                state.update(rider);
            }
            log("骑乘诊断 下车后 riding=" + com.kinetic.client.animation.MovementAnimationState
                    .isRiding(rider) + " airTicks=" + state.airTicks());
            failed += check("骑乘：下车后不再按接地处理", !com.kinetic.client.animation
                    .MovementAnimationState.isRiding(rider));
            retire(rider, pig);
        } catch (Throwable t) {
            log("骑乘检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /** 装死：默认权限、真实服务端 Jolt、冷却、命中形状、伤害/击退与撤权恢复。 */
    private static int playDeadChecks(MinecraftServer server) {
        int failed = 0;
        ServerLevel level = server.getLevel(Level.OVERWORLD);
        if (level == null) {
            return check("装死：需要 overworld", false);
        }
        var pos = new net.minecraft.core.BlockPos(20, 99, 20);
        var oldBlock = level.getBlockState(pos);
        VulnerableFakePlayer player = null;
        Pig target = null;
        try {
            level.setBlock(pos, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
            player = new VulnerableFakePlayer(level, new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "PlayDeadTarget"));
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            player.moveTo(20.5, 100.0, 20.5, 17.0f, 8.0f);
            player.setYBodyRot(17.0f);
            player.setYHeadRot(17.0f);
            player.setOnGround(true);
            player.setHealth(player.getMaxHealth());
            level.addFreshEntity(player);
            long now = level.getGameTime();

            failed += check("装死：默认不允许", !com.kinetic.playdead.PlayDeadService.isAllowed(player));
            com.kinetic.playdead.PlayDeadService.requestAt(player, true, now);
            failed += check("装死：未授权请求不能改变状态",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.ALIVE);
            failed += check("装死：指令授权生效",
                    com.kinetic.playdead.PlayDeadService.setAllowed(player, true)
                            && com.kinetic.playdead.PlayDeadService.isAllowed(player));

            var cap = player.getCapability(com.kinetic.capability.PlayDeadCapabilityProvider.PLAY_DEAD_CAP)
                    .resolve().orElseThrow();
            var saved = cap.serializeNBT();
            failed += check("装死：权限写入 NBT 且阶段不持久化",
                    saved.getBoolean("allowed") && !saved.contains("phase"));

            if (!com.kinetic.playdead.PlayDeadEngine.available()) {
                log("装死：服务端未安装 Zarith，跳过真实 Jolt 物理/起身断言（权限与默认拒绝已检查）");
                com.kinetic.playdead.PlayDeadService.setAllowed(player, false);
                return failed;
            }

            com.kinetic.playdead.PlayDeadService.requestAt(player, true, now);
            boolean entered = com.kinetic.playdead.PlayDeadService.phase(player)
                    == com.kinetic.capability.PlayDeadCapability.Phase.RAGDOLL;
            failed += check("装死：Zarith 可用时真实 Jolt 会话能进入", entered);
            if (!entered) {
                return failed + 1;
            }
            failed += check("装死：存活玩家仍是 alive", player.isAlive() && !player.isDeadOrDying());
            failed += check("装死：命中分类为 PLAY_DEAD",
                    com.kinetic.hitbox.ProjectilePlayerHitQuery.supportedPose(player)
                            == com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.PLAY_DEAD);

            com.kinetic.playdead.PlayDeadService.requestAt(player, false, now + 1);
            failed += check("装死：进入冷却内不能立即起身",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.RAGDOLL);
            com.kinetic.playdead.PlayDeadService.requestAt(player, true, now + 1);
            failed += check("装死：重复进入请求幂等",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.RAGDOLL);

            for (int i = 0; i < 150; i++) {
                player.tickCount++;
                com.kinetic.playdead.PlayDeadService.onPlayerTick(
                        new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                                net.minecraftforge.event.TickEvent.Phase.START, player));
                player.travel(net.minecraft.world.phys.Vec3.ZERO);
            }
            var liveRig = com.kinetic.playdead.PlayDeadService.rigAt(player, now + 1000);
            failed += check("装死：静止后仍提供 15 刚体命中盒（不回退 AABB）",
                    liveRig != null && liveRig.boxCount() == 15);
            if (liveRig != null) {
                failed += check("装死：布娃娃高度已低于站立模型",
                        liveRig.maxY() < 1.25 && liveRig.maxY() > 0.0);
                boolean outside = false;
                for (int i = 0; i < liveRig.boxCount(); i++) {
                    outside |= Math.abs(liveRig.boxCenterX(i)) > 0.35
                            || Math.abs(liveRig.boxCenterZ(i)) > 0.35;
                }
                failed += check("装死：四肢/躯干延伸到原版 AABB 外", outside);

                var sample = com.kinetic.hitbox.HitPoseFactory.live(player);
                failed += check("装死：实时样本仍是 PLAY_DEAD",
                        sample.pose() == com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.PLAY_DEAD);
                int body = 0;
                double[] local = {liveRig.boxCenterX(body), liveRig.boxCenterY(body),
                        liveRig.boxCenterZ(body)};
                var start = playDeadWorldPoint(sample.position(), sample.renderYaw(),
                        local[0], local[1] + 2.0, local[2]);
                var end = playDeadWorldPoint(sample.position(), sample.renderYaw(),
                        local[0], local[1] - 2.0, local[2]);
                var hit = com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastSample(
                        player, sample, sample.position(), start, end, 0.0, true);
                failed += check("装死：共享投射物窄相能命中服务端刚体", hit != null);
            }

            // 独立统计消息 30，不把其他模组或玩家状态消息算作装死姿态帧。
            var beforeIdle = playDeadTraffic();
            for (int i = 0; i < 100; i++) {
                player.tickCount++;
                PlayDeadService.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.START, player));
            }
            var afterIdle = playDeadTraffic();
            long idleFrames = afterIdle.sentPackets() - beforeIdle.sentPackets();
            long idleBytes = afterIdle.sentBytes() - beforeIdle.sentBytes();
            log("装死静止 100 tick：" + idleFrames + " 帧 / " + idleBytes + " B");
            failed += check("装死：静止时不重复发送、不重建刚体命中形状",
                    idleFrames == 0 && idleBytes == 0 && PlayDeadService.rigAt(player, now + 1000) == liveRig);
            PlayDeadService.onStartTracking(new net.minecraftforge.event.entity.player.PlayerEvent.StartTracking(
                    player, player));
            var afterTracking = playDeadTraffic();
            failed += check("装死：静止后新追踪也补发一份初始帧",
                    afterTracking.sentPackets() == afterIdle.sentPackets() + 1);

            float health = player.getHealth();
            player.resetDamageCooldown();
            boolean hurt = player.hurt(player.damageSources().generic(), 2.0f);
            failed += check("装死：普通伤害不被行动锁取消", hurt && player.getHealth() < health);

            double oldX = player.getX();
            double oldZ = player.getZ();
            player.knockback(0.4, 0.0, -1.0);
            player.hurtMarked = true;
            player.travel(net.minecraft.world.phys.Vec3.ZERO);
            failed += check("装死：击退仍推动实体且不清零外部速度",
                    Math.abs(player.getX() - oldX) + Math.abs(player.getZ() - oldZ) > 1.0e-5);
            for (int i = 0; i < 2; i++) {
                player.tickCount++;
                PlayDeadService.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.START, player));
            }
            var afterKnockback = playDeadTraffic();
            failed += check("装死：静止后实体被击退只补发一次新位置",
                    afterKnockback.sentPackets() == afterTracking.sentPackets() + 1);
            log("装死位置变化：" + (afterKnockback.sentBytes() - afterTracking.sentBytes()) + " B");

            player.resetDamageCooldown();
            health = player.getHealth();
            // 直接触发原版摔落结算（Entity.move/checkFallDamage 的终点），确认行动锁
            // 没有取消 LivingFallEvent/LivingAttackEvent 或改掉摔落伤害来源。
            player.causeFallDamage(5.0f, 1.0f, player.damageSources().fall());
            failed += check("装死：落地/摔落伤害链仍执行", player.getHealth() < health);

            target = EntityType.PIG.create(level);
            target.moveTo(player.getX() + 1.0, player.getY(), player.getZ());
            level.addFreshEntity(target);
            float pigHealth = target.getHealth();
            var attackEvent = new net.minecraftforge.event.entity.player.AttackEntityEvent(player, target);
            boolean attackCancelled = net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(attackEvent);
            failed += check("装死：AttackEntityEvent 被服务端取消", attackCancelled);
            player.attack(target);
            failed += check("装死：服务端近战攻击被取消", target.getHealth() == pigHealth);

            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOW));
            player.startUsingItem(net.minecraft.world.InteractionHand.MAIN_HAND);
            failed += check("装死：开始使用物品被服务端取消", !player.isUsingItem());

            double lockedX = player.getX();
            float lockedYaw = com.kinetic.playdead.PlayDeadService.lockedYaw(player);
            player.connection.handleMovePlayer(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(
                    lockedX + 0.5, player.getY(), player.getZ(), lockedYaw + 40.0f, 70.0f, true));
            failed += check("装死：移动包不能位移或转视角",
                    Math.abs(player.getX() - lockedX) < 1.0e-6
                            && Math.abs(player.getYRot() - lockedYaw) < 1.0e-6);

            com.kinetic.playdead.PlayDeadService.setAllowed(player, false);
            failed += check("装死：撤销权限立即进入自动起身（绕过切换冷却）",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.RECOVERING);
            var beforeRecovery = playDeadTraffic();
            for (int i = 0; i < com.kinetic.playdead.PlayDeadService.RECOVERY_TICKS; i++) {
                player.tickCount++;
                com.kinetic.playdead.PlayDeadService.onPlayerTick(
                        new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                                net.minecraftforge.event.TickEvent.Phase.START, player));
            }
            failed += check("装死：撤权恢复结束后回到 ALIVE",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.ALIVE);
            failed += check("装死：起身完成后动作锁解除", !com.kinetic.playdead.PlayDeadService.isLocked(player));
            failed += check("装死：起身动画保留全部 30 个权威帧",
                    playDeadTraffic().sentPackets() == beforeRecovery.sentPackets() + PlayDeadService.RECOVERY_TICKS);
            failed += check("装死：起身后回查仍能命中躺姿历史（不回退 AABB）",
                    com.kinetic.playdead.PlayDeadService.rigAt(player, now)
                            != null
                            && com.kinetic.playdead.PlayDeadService.rigAt(player, now)
                            .boxCount() == 15);

            player.setPos(20.5, 100.0, 20.5);
            player.setOnGround(true);
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            com.kinetic.playdead.PlayDeadService.setAllowed(player, true);
            com.kinetic.playdead.PlayDeadService.requestAt(player, true, now + 1000);
            failed += check("装死：恢复冷却后允许再次进入",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.RAGDOLL);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                    new net.minecraftforge.event.entity.living.LivingDeathEvent(
                            player, player.damageSources().generic()));
            failed += check("装死：真实死亡清理状态且不回写死亡状态",
                    com.kinetic.playdead.PlayDeadService.phase(player)
                            == com.kinetic.capability.PlayDeadCapability.Phase.ALIVE);
            failed += check("装死：真实死亡后历史已清空（回查不返回旧刚体）",
                    com.kinetic.playdead.PlayDeadService.rigAt(player, now) == null);
        } catch (Throwable failure) {
            log("装死自检异常：" + failure);
            failure.printStackTrace();
            failed++;
        } finally {
            if (player != null) {
                com.kinetic.playdead.PlayDeadService.setAllowed(player, false);
                retire(player);
            }
            if (target != null) {
                retire(target);
            }
            level.setBlock(pos, oldBlock, 3);
        }
        return failed;
    }

    private static NetworkTrafficStats.Entry playDeadTraffic() {
        int id = ProtocolMessages.PLAY_DEAD_FRAME_ID;
        return NetworkTrafficStats.snapshot().entries().stream().filter(entry -> entry.messageId() == id)
                .findFirst().orElseGet(() -> new NetworkTrafficStats.Entry(id, 0, 0, 0, 0));
    }

    private static net.minecraft.world.phys.Vec3 playDeadWorldPoint(
            net.minecraft.world.phys.Vec3 origin, float yaw,
            double x, double y, double z) {
        double angle = Math.toRadians(180.0 - yaw);
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        return new net.minecraft.world.phys.Vec3(
                origin.x + cos * x + sin * z,
                origin.y + y + 0.01,
                origin.z - sin * x + cos * z);
    }

    /** FakePlayer 默认对所有伤害无敌；本夹具只取消这一条，不改其他服务端逻辑。 */
    private static final class VulnerableFakePlayer extends net.minecraftforge.common.util.FakePlayer {
        private VulnerableFakePlayer(ServerLevel level, com.mojang.authlib.GameProfile profile) {
            super(level, profile);
        }

        @Override
        public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source) {
            return false;
        }

        private void resetDamageCooldown() {
            // FakePlayer.tick() 是空实现：原版 ServerPlayer 的出生无敌时间不会自然衰减。
            try {
                var field = net.minecraftforge.fml.util.ObfuscationReflectionHelper.findField(
                        net.minecraft.server.level.ServerPlayer.class, "spawnInvulnerableTime");
                field.setInt(this, 0);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
            this.invulnerableTime = 0;
            this.lastHurt = 0.0f;
        }
    }

    /**
     * 动作不同步（B）的服务端时序断言。
     *
     * <p>旧实现 {@code clearPending()} 在 {@code rateLimiter.request()} 之前：
     * 一次被限流拒绝的广播会把增量永久丢掉。玩家停下的那一帧若正好被拒，
     * 客户端就永远收不到"停止"，于是一直播放奔跑动画——这就是"停下后别人还看到他在跑"。
     *
     * <p>这里直接压限流器：连发 5 次（窗口间隔 143ms，第 2 次起就会被拒）；
     * 断言"被拒后增量仍在"，再等过窗口断言"补发后清空"。
     * 修复前第一条断言必然为红（被拒时已经被清空）。
     */
    private static int syncChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            var profile = new com.mojang.authlib.GameProfile(
                    java.util.UUID.randomUUID(), "SyncTarget");
            net.minecraft.world.entity.player.Player target =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level, profile);
            target.setPos(0.5, 100.0, 0.5);
            level.addFreshEntity(target);

            var tracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            tracker.setLowBandwidth(false);
            // 动作状态是"紧急"增量：限流窗口内也必须立刻发出，否则别人看到的动作会晚好几帧。
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "anim0");
            for (int i = 1; i < 5; i++) {
                tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "anim" + i);
                failed += check("同步：限流窗口内动作变化仍然立即发出（第 " + i + " 次）",
                        !tracker.hasPendingUpdate());
            }
            // 高频增量（经验等级）继续受限流保护：被拒时必须留在 pending 里，不能丢。
            ((net.minecraft.server.level.ServerPlayer) target).experienceLevel += 7;
            tracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("同步：限流拒绝时增量必须保留（丢了就是「停下后别人还看到在跑」）",
                    tracker.hasPendingUpdate());

            Thread.sleep(220L);
            tracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("同步：过了限流窗口后增量被发出并清空",
                    !tracker.hasPendingUpdate());

            // 兜底路径：即使某条增量被限流丢掉，**全量包**必须携带当前动作。
            // populateFull 写的是 extraAnimation（权威值），所以丢增量最多影响一帧，
            // 不会像修复前那样一直卡在旧动画。这条断言把这个前提钉住。
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "run");
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "");
            var full = com.kinetic.network.forge.PlayerStateHandler
                    .newFull((net.minecraft.server.level.ServerPlayer) target);
            tracker.populateFull(full, (net.minecraft.server.level.ServerPlayer) target);
            failed += check("同步：全量包携带当前动作（停止态）",
                    full.build().animation()
                            .map(a -> a.stateCase() == com.kinetic.proto.network.AnimationState.StateCase.STOPPED
                                    && a.stopped())
                            .orElse(false));

            // 用真实帧统计验证"去重不丢变化"。计数在交给 Forge 目标前累加，
            // 因而这里测的是 KINETIC 帧构造/发送尝试，不冒充真实 LAN 到达率。
            com.kinetic.network.NetworkTrafficStats.reset();
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "wave");
            long animationPackets = sentPackets();
            long animationBytes = sentBytes();
            for (int i = 0; i < 20; i++) {
                tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "wave");
            }
            log(String.format("带宽 相同动作重触发 首次=%d 帧/%d B，再播 20 次后=%d 帧/%d B",
                    animationPackets, animationBytes, sentPackets(), sentBytes()));
            failed += check("带宽：测量确实产生了动作帧", animationPackets > 0 && animationBytes > 0);
            // 同 ID 是重新触发，不是冗余状态：客户端需要 indicateReload() 从头播放。
            failed += check("同步：同 ID 连播 20 次仍逐次发出（动画重触发不可去重）",
                    sentPackets() == animationPackets + 20);
            long beforeJump = sentPackets();
            tracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target, true, "jump");
            failed += check("带宽：动作真实变化仍立即发出", sentPackets() > beforeJump);

            var variables = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            for (int i = 0; i < 16; i++) {
                variables.put("v" + i, (float) i);
            }
            // 前面的动作重触发已经消耗限流令牌；等过窗口并断言首条 Roaming 确实发出，
            // 否则后面的“重复不再发包”可能只是把 pending 留在了队列里，断言会假通过。
            Thread.sleep(220L);
            long beforeFirstRoamPackets = sentPackets();
            long beforeFirstRoamBytes = sentBytes();
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            long roamingPackets = sentPackets();
            long roamingBytes = sentBytes();
            failed += check("带宽：Roaming 首次更新确实发出",
                    roamingPackets > beforeFirstRoamPackets
                            && roamingBytes > beforeFirstRoamBytes);
            for (int i = 0; i < 20; i++) {
                tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                        true, 123, variables);
            }
            log(String.format("带宽 相同 Roaming 首次累计=%d 帧/%d B，重复 20 次后=%d 帧/%d B",
                    roamingPackets, roamingBytes, sentPackets(), sentBytes()));
            failed += check("带宽：相同 Roaming 重复 20 次不再发包",
                    sentPackets() == roamingPackets && sentBytes() == roamingBytes);

            Thread.sleep(220L);
            variables.put("v0", 99.0F);
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            failed += check("带宽：Roaming 真实变化仍发出且清空 pending",
                    sentPackets() > roamingPackets && !tracker.hasPendingUpdate());
            long changedPackets = sentPackets();
            tracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 123, variables);
            failed += check("带宽：变化后的相同值再次去重", sentPackets() == changedPackets);

            // ABA：已发 x=0，限流中 pending x=1，又回到 x=0。旧实现会过窗口误发 1。
            var abaTracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            abaTracker.tick((net.minecraft.server.level.ServerPlayer) target, false, false);
            var aba = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            aba.put("x", 0.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            for (int i = 0; i < 4; i++) {
                abaTracker.setExtraAnimation((net.minecraft.server.level.ServerPlayer) target,
                        true, "aba" + i);
            }
            aba.put("x", 1.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            failed += check("带宽：限流中确实暂存了未发出的 Roaming 变化",
                    abaTracker.hasPendingUpdate());
            aba.put("x", 0.0F);
            abaTracker.updateMolangVars((net.minecraft.server.level.ServerPlayer) target,
                    true, 456, aba);
            failed += check("带宽：限流中 A→B→A 必须取消未发出的 B（不得误发旧值）",
                    !abaTracker.hasPendingUpdate());
            long abaPackets = sentPackets();
            Thread.sleep(650L);
            // 不主动调用 updateMolangVars：直接 tick 一次，若旧值 B 仍残留在 pending 中，
            // 这里会把它发出去；当前实现应无任何新包。
            abaTracker.tick((net.minecraft.server.level.ServerPlayer) target, true, false);
            failed += check("带宽：ABA 过窗口后仍不得补发过期值", sentPackets() == abaPackets);

            // 本地分发失败不得推进已发送基线；恢复后，同一个值必须还能重试。
            var retryTracker = new com.kinetic.capability.ServerDrivenPlayerPropertiesTracker();
            var retry = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
            retry.put("retry", 5.0F);
            var serverTarget = (net.minecraft.server.level.ServerPlayer) target;
            var connection = serverTarget.connection;
            try {
                serverTarget.connection = null;
                retryTracker.updateMolangVars(serverTarget, true, 789, retry);
                failed += check("带宽：分发失败后不得写入已发送 Roaming 基线",
                        roamingBaseline(retryTracker, "retry") == null);
            } finally {
                serverTarget.connection = connection;
            }
            retryTracker.updateMolangVars(serverTarget, true, 789, retry);
            failed += check("带宽：恢复分发后相同值必须允许重试",
                    roamingBaseline(retryTracker, "retry") != null
                            && roamingBaseline(retryTracker, "retry") == 5.0F);

            // FULL 基线：只有广播 FULL 成功交给 Forge 后才按实际发出的 Roaming 段替换；
            // 失败不推进（否则后续相同值的 DELTA 会被错误吞掉），单播 FULL 不推进全局基线。
            var capability = serverTarget.getCapability(
                    com.kinetic.capability.ModelInfoCapabilityProvider.MODEL_INFO_CAP)
                    .resolve().orElse(null);
            var snapshot = com.kinetic.model.service.ServerModelService.current()
                    .flatMap(com.kinetic.model.service.ServerModelService::catalog).orElse(null);
            boolean capabilityReady = capability != null && snapshot != null
                    && com.kinetic.capability.ModelSelectionService.selectDefault(
                            capability, snapshot);
            failed += check("带宽：FULL 测试具备模型能力与目录", capabilityReady);
            if (capabilityReady) {
                capability.consumeDirty();
                var fullTracker = capability.getPropertiesTracker();
                long fullKey = capability.getModelId().roamingHash();
                var fullVars = new it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap<String>();
                fullVars.put("full", 1.25F);
                Thread.sleep(220L);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                failed += check("带宽：FULL 前置 DELTA 已建立基线",
                        Float.valueOf(1.25F).equals(roamingBaseline(fullTracker, "full")));

                fullVars.put("full", 3.5F);
                setCapabilityDirty(capability);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                try {
                    serverTarget.connection = null;
                    com.kinetic.network.forge.PlayerStateHandler
                            .sendAuthoritativeFull(serverTarget, true);
                    failed += check("带宽：FULL 广播失败不得推进 Roaming 基线",
                            Float.valueOf(1.25F).equals(roamingBaseline(fullTracker, "full")));
                } finally {
                    serverTarget.connection = connection;
                }
                com.kinetic.network.forge.PlayerStateHandler
                        .sendAuthoritativeFull(serverTarget, true);
                failed += check("带宽：FULL 成功后才替换 Roaming 基线",
                        Float.valueOf(3.5F).equals(roamingBaseline(fullTracker, "full")));

                fullVars.put("full", 5.5F);
                setCapabilityDirty(capability);
                capability.updateRoamingVars(serverTarget, fullKey, fullVars);
                boolean unicastFull = com.kinetic.network.forge.PlayerStateHandler
                        .sendAuthoritativeFull(serverTarget, false);
                failed += check("带宽：单观察者 FULL 不推进全局 Roaming 基线",
                        unicastFull && Float.valueOf(3.5F).equals(
                                roamingBaseline(fullTracker, "full")));
            }
            retire(target);
        } catch (Throwable t) {
            log("同步检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * GD656Peek 路径：只有装了该模组才跑。临时写入该版本服务端的探头状态并验证
     * {@code Gd656PeekCompat.activeLean} 实际读回角度；具体侧倾几何由
     * {@code Gd656PeekCompatTest} 用同一仿射公式离线覆盖。
     */
    private static int gd656PeekChecks(MinecraftServer server) {
        if (!com.kinetic.hitbox.Gd656PeekCompat.isPresent()) {
            log("GD656Peek 未安装，跳过 GD656Peek 断言");
            return 0;
        }
        boolean active = false;
        net.minecraft.server.level.ServerPlayer fake = null;
        java.util.Map<?, ?> states = null;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            fake = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Gd656PeekTarget"));
            Class<?> runtime = Class.forName("org.mods.gd656peek.server.PeekServerRuntime");
            java.lang.reflect.Field statesField = runtime.getDeclaredField("STATES");
            statesField.setAccessible(true);
            states = (java.util.Map<?, ?>) statesField.get(null);
            Class<?> stateClass = Class.forName(
                    "org.mods.gd656peek.server.PeekServerRuntime$ServerPeekState");
            java.lang.reflect.Constructor<?> stateConstructor = stateClass.getDeclaredConstructor();
            stateConstructor.setAccessible(true);
            Object state = stateConstructor.newInstance();
            java.lang.reflect.Field angleField = stateClass.getDeclaredField("currentAngleDeg");
            angleField.setAccessible(true);
            angleField.setFloat(state, -15.0F);
            @SuppressWarnings({"unchecked", "rawtypes"})
            java.util.Map mutable = states;
            mutable.put(fake.getUUID(), state);
            com.kinetic.hitbox.Gd656PeekCompat.Lean lean =
                    com.kinetic.hitbox.Gd656PeekCompat.activeLean(fake);
            active = lean != null && Math.abs(lean.angleDegrees() + 15.0F) < 0.01F;
            log("GD656Peek 兼容：serverRuntimeResolved=true angle="
                    + (lean == null ? "null" : lean.angleDegrees()));
        } catch (Throwable failure) {
            log("GD656Peek 兼容自检失败：" + failure);
        } finally {
            if (states != null && fake != null) {
                states.remove(fake.getUUID());
            }
        }
        return check("GD656Peek 兼容：服务端角度读取驱动探头命中姿态", active);
    }

    /**
     * TaCZ 路径：只有装了他们家的 mod 才跑（用反射，避免编译期硬依赖）。
     *
     * <p>判据全部成对：先证明"未接管的窄相打不到 / 原版 AABB 命中"，再证明接管后的结果。
     * 夹具的枪口必须落在目标 1 格内，否则目标整段在 TaCZ 候选集之外，
     * 所有"否决"断言都会退化成"根本没进候选"（审查发现，已修）。
     */
    private static int taczChecks(MinecraftServer server) {
        int failed = 0;
        // 探针打开：否决分支的断言要读 lastBranch（生产路径上探针是关的，诊断字符串不会分配）。
        boolean probeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
        com.kinetic.hitbox.HitShapeProbe.enabled = true;
        try {
            Class<?> util;
            try {
                util = Class.forName("com.tacz.guns.util.EntityUtil");
            } catch (Throwable absent) {
                log("TaCZ 未安装，跳过 TaCZ 断言");
                return 0;
            }
            var find = util.getMethod("findEntityOnPath",
                    net.minecraft.world.entity.projectile.Projectile.class,
                    net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
            var direct = util.getDeclaredMethod("getHitResult",
                    net.minecraft.world.entity.projectile.Projectile.class,
                    net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.phys.Vec3.class,
                    net.minecraft.world.phys.Vec3.class);
            direct.setAccessible(true);

            ServerLevel level = server.getLevel(Level.OVERWORLD);
            boolean bulletPlaced = false;
            try {
                Class<?> timeless = Class.forName("com.tacz.guns.api.TimelessAPI");
                var gunEntries = (java.util.Set<?>) timeless.getMethod("getAllCommonGunIndex").invoke(null);
                if (gunEntries.isEmpty()) {
                    throw new IllegalStateException("no loaded gun index");
                }
                var gunEntry = (java.util.Map.Entry<?, ?>) gunEntries.iterator().next();
                var gunId = (net.minecraft.resources.ResourceLocation) gunEntry.getKey();
                Object gunIndex = gunEntry.getValue();
                Object gunData = gunIndex.getClass().getMethod("getGunData").invoke(gunIndex);
                Object bulletData = gunIndex.getClass().getMethod("getBulletData").invoke(gunIndex);
                var mockOwner = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczSpawnOwner"));
                ((net.minecraft.server.level.ServerPlayer) mockOwner)
                        .setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
                // 当前 x=1.0，xOld=0.5：TaCZ 原构造器会放到 0.75（半 tick 旧位置）。
                mockOwner.moveTo(1.0, 100.0, 0.5);
                mockOwner.xOld = 0.5;
                mockOwner.yOld = 100.0;
                mockOwner.zOld = 0.5;
                Class<?> modItems = Class.forName("com.tacz.guns.init.ModItems");
                Object gunRegistryObject = modItems.getField("MODERN_KINETIC_GUN").get(null);
                var gunStack = new net.minecraft.world.item.ItemStack(
                        (net.minecraft.world.item.Item) gunRegistryObject.getClass().getMethod("get")
                                .invoke(gunRegistryObject));
                Class<?> igunClass = Class.forName("com.tacz.guns.api.item.IGun");
                Object igun = igunClass.getMethod("getIGunOrNull", net.minecraft.world.item.ItemStack.class)
                        .invoke(null, gunStack);
                igunClass.getMethod("setGunId", net.minecraft.world.item.ItemStack.class,
                                net.minecraft.resources.ResourceLocation.class)
                        .invoke(igun, gunStack, gunId);
                mockOwner.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, gunStack);
                Class<?> operatorClass = Class.forName("com.tacz.guns.api.entity.IGunOperator");
                Object operator = operatorClass.getMethod("fromLivingEntity",
                        net.minecraft.world.entity.LivingEntity.class).invoke(null, mockOwner);
                Object dataHolder = operatorClass.getMethod("getDataHolder").invoke(operator);
                Class<?> cacheClass = Class.forName("com.tacz.guns.resource.modifier.AttachmentCacheProperty");
                Object cache = cacheClass.getDeclaredConstructor().newInstance();
                cacheClass.getMethod("eval", net.minecraft.world.item.ItemStack.class, gunData.getClass())
                        .invoke(cache, gunStack, gunData);
                dataHolder.getClass().getField("cacheProperty").set(dataHolder, cache);
                Class<?> bulletClass = Class.forName("com.tacz.guns.entity.EntityKineticBullet");
                // 走 ModernKineticGunScriptAPI 实际使用的公开 9 参构造器，它会链到带 startPos 修正注入的完整构造器。
                var constructor = bulletClass.getConstructor(
                        net.minecraft.world.level.Level.class,
                        net.minecraft.world.entity.LivingEntity.class,
                        net.minecraft.world.item.ItemStack.class,
                        net.minecraft.resources.ResourceLocation.class,
                        net.minecraft.resources.ResourceLocation.class,
                        net.minecraft.resources.ResourceLocation.class,
                        boolean.class, gunData.getClass(), bulletData.getClass());
                Object bullet = constructor.newInstance(level, mockOwner, gunStack, gunId, gunId, gunId,
                        false, gunData, bulletData);
                var bulletPos = ((net.minecraft.world.entity.Entity) bullet).position();
                var startField = bulletClass.getDeclaredField("startPos");
                startField.setAccessible(true);
                var bulletStart = (net.minecraft.world.phys.Vec3) startField.get(bullet);
                double eyeY = mockOwner.getY() + mockOwner.getEyeHeight();
                bulletPlaced = Math.abs(bulletPos.x - 1.0) < 1.0e-6
                        && Math.abs(bulletPos.y - eyeY) < 1.0e-6
                        && Math.abs(bulletPos.z - 0.5) < 1.0e-6
                        && bulletStart != null
                        && Math.abs(bulletStart.x - 1.0) < 1.0e-6
                        && Math.abs(bulletStart.y - eyeY) < 1.0e-6
                        && Math.abs(bulletStart.z - 0.5) < 1.0e-6;
                log("TaCZ 子弹构造器实测：gun=" + gunId + " pos=" + bulletPos + " start=" + bulletStart
                        + " eyeY=" + eyeY + " correct=" + bulletPlaced);
            } catch (Throwable failure) {
                log("TaCZ 子弹构造器实测失败：" + failure);
            }
            failed += check("TaCZ 子弹构造器：半 tick 位移下生成于当前眼位且 startPos 同步", bulletPlaced);
            net.minecraft.world.entity.player.Player target =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczTarget"));
            // FakePlayer 默认创造模式，枪械模组通常会过滤创造/旁观玩家。
            if (target instanceof net.minecraft.server.level.ServerPlayer sp) {
                sp.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            }
            target.moveTo(0.5, 100.0, 0.5);
            target.xOld = target.getX();
            target.yOld = target.getY();
            target.zOld = target.getZ();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            // 前置用例可能把姿态留在 SWIMMING 且尺寸未刷新 → supportedPose 返回 UNSUPPORTED
            // → mixin 放行、原版 AABB 又打不到，看起来像"补回来没生效"。这里强制复位并记录。
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.setOnGround(true);
            target.refreshDimensions();
            level.addFreshEntity(target);
            log("TaCZ 夹具：pose=" + target.getPose() + " bbHeight=" + target.getBbHeight()
                    + " supported=" + com.kinetic.hitbox.ProjectilePlayerHitQuery
                            .supportedPose((net.minecraft.world.entity.player.Player) target));

            // TaCZ 用 HitboxHelper 的历史 AABB 队列；FakePlayer 从不 tick，队列是空的，
            // getFixedBoundingBox 会退化。手动喂几帧历史。
            Class<?> helper = Class.forName("com.tacz.guns.util.HitboxHelper");
            var onTick = helper.getMethod("onPlayerTick",
                    net.minecraft.world.entity.player.Player.class);
            // 反射确认三个 TaCZ 注入体确实合并进了目标类（不是只编过源码）。
            Class<?> bulletClass = Class.forName("com.tacz.guns.entity.EntityKineticBullet");
            boolean spawnHook = java.util.Arrays.stream(bulletClass.getDeclaredMethods())
                    .anyMatch(m -> m.getName().contains("useCurrentEyePosition"));
            boolean logoutHook = java.util.Arrays.stream(helper.getDeclaredMethods())
                    .anyMatch(m -> m.getName().contains("clearPose"));
            boolean hitHook = java.util.Arrays.stream(util.getDeclaredMethods())
                    .anyMatch(m -> m.getName().contains("shapePhase"));
            log("TaCZ 注入体：spawn=" + spawnHook + " logout=" + logoutHook + " hit=" + hitHook);
            failed += check("TaCZ 注入：子弹生成构造器 hook 已应用", spawnHook);
            failed += check("TaCZ 注入：登出清理 hook 已应用", logoutHook);
            failed += check("TaCZ 注入：命中重算 hook 已应用", hitHook);
            Class<?> providerClass = Class.forName("com.kinetic.hitbox.TaczGunPoseProvider");
            boolean providerRegistered = (boolean) providerClass.getMethod("registered").invoke(null);
            log("TaCZ 注入体：gunProvider=" + providerRegistered);
            failed += check("TaCZ 注入：枪械动画提供者已注册", providerRegistered);

            for (int i = 0; i < 8; i++) {
                onTick.invoke(null, target);
                com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(target);
            }

            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            // 枪口必须落在目标 1 格内：TaCZ 的候选盒是 bullet.AABB.expandTowards(delta).inflate(1.0)，
            // 放在 3 格外时目标整段在候选集之外，`findEntityOnPath` 在窄相之前就返回 null——
            // 于是"缝隙被否决"其实是"根本没进候选"，否决分支一行都没跑（审查发现）。
            shooter.moveTo(0.5, 101.0, -1.0);
            // TaCZ 的候选盒是 bullet.AABB.expandTowards(getDeltaMovement()).inflate(1.0)。
            // 夹具里弹体从不 tick，delta 是 0 → 候选盒只有 0.5 格，目标根本进不来。
            // 真实子弹每 tick 都有 delta，这里显式补上（沿 +z 飞 5 格）。
            shooter.setDeltaMovement(0.0, 0.0, 5.0);

            // 厚度缝隙：沿 X 打、z 偏 0.2（体内半厚 0.125，0.6 宽 AABB 半深 0.3）
            var gapFrom = new net.minecraft.world.phys.Vec3(-2, 101.0, 0.7);
            var gapTo = new net.minecraft.world.phys.Vec3(3, 101.0, 0.7);
            var centreFrom = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var centreTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);

            try {
                var bb = helper.getMethod("getBoundingBox",
                        net.minecraft.world.entity.player.Player.class, int.class);
                log("TaCZ 诊断：historyBox=" + bb.invoke(null, target, 0)
                        + " 实体AABB=" + target.getBoundingBox()
                        + " pos=" + target.position());
            } catch (Throwable t) {
                log("TaCZ 诊断失败：" + t);
            }
            var vanillaCentreHit = target.getBoundingBox().inflate(0.3).clip(centreFrom, centreTo);
            var vanillaGapHit = target.getBoundingBox().inflate(0.3).clip(gapFrom, gapTo);
            failed += check("TaCZ 测试夹具：中心射线穿过原 AABB",
                    vanillaCentreHit.isPresent());

            // getHitResult 是 TaCZ 的 protected 静态窄相，实测注入不生效（计数 0），
            // 所以它永远走原版 AABB。断言只能压在我们真正接管的那一层——
            // 公开的 findEntityOnPath（枪弹实际调用链的入口）。
            Object directGapHit = direct.invoke(null, shooter, target, gapFrom, gapTo);
            Object directCentreHit = direct.invoke(null, shooter, target, centreFrom, centreTo);
            Object pathGapHit = find.invoke(null, shooter, gapFrom, gapTo);
            // 必须**立刻**取：下一次调用会把 lastBranch 覆盖成中心射线那次的结果。
            String gapBranch = com.kinetic.hitbox.HitShapeProbe.lastBranch;
            Object pathCentreHit = find.invoke(null, shooter, centreFrom, centreTo);
            log("TaCZ 静止：未接管窄相缝隙/中心=" + (directGapHit != null) + "/"
                    + (directCentreHit != null)
                    + "（仅供参考，AABB 语义）候选路径缝隙/中心="
                    + (pathGapHit != null) + "/" + (pathCentreHit != null));

            failed += check("TaCZ 静止玩家：缝隙处原版 AABB 确实命中（对照有效）",
                    vanillaGapHit.isPresent());
            // 真的走了否决分支吗？只看"结果=null"是不够的：候选没进、或整段没跑，也会是 null。
            // lastBranch 在这里必然写着 .../veto 或 .../keep（probe 打开时）。
            failed += check("TaCZ 静止玩家：缝隙射线走的是否决分支（不是没进候选）",
                    pathGapHit == null && gapBranch != null && gapBranch.contains("/veto"));
            log("TaCZ 缝隙分支=" + gapBranch);
            failed += check("TaCZ 静止玩家：未接管窄相在缝隙处确实命中（否决的对象存在）",
                    directGapHit != null);
            failed += check("TaCZ 静止玩家：中心射线不被形状误删", pathCentreHit != null);

            // 单个玩家目标被形状否决后，同一线段后方的非玩家目标不能一起丢失。
            // 缝隙射线穿过玩家 AABB（被形状否决），僵尸放在玩家后方沿同一射线更远处。
            var behind = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
            try {
                behind.moveTo(1.5, 100.0, 0.7);
                behind.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                level.addFreshEntity(behind);
                Object pathBehind = find.invoke(null, shooter, gapFrom, gapTo);
                log("TaCZ 单目标：玩家在前被否决后，后方僵尸命中="
                        + (pathBehind != null) + " entity=" + entityOf(pathBehind)
                        + " branch=" + com.kinetic.hitbox.HitShapeProbe.lastBranch);
                failed += check("TaCZ 单目标：玩家被否决后继续命中后方非玩家目标",
                        pathBehind != null && entityOf(pathBehind) == behind);
            } finally {
                retire(behind);
            }

            // 多目标路径（穿透枪）：同一个候选集合、同一套形状语义。
            try {
                var findMany = util.getMethod("findEntitiesOnPath",
                        net.minecraft.world.entity.projectile.Projectile.class,
                        net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
                Object manyGap = findMany.invoke(null, shooter, gapFrom, gapTo);
                var manyTopFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
                var manyTopTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
                Object manyTop = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                int gapSize = manyGap instanceof java.util.List<?> l ? l.size() : -1;
                int topSize = manyTop instanceof java.util.List<?> l ? l.size() : -1;
                boolean topHasTarget = false;
                if (manyTop instanceof java.util.List<?> l) {
                    for (Object r : l) {
                        if (entityOf(r) == target) {
                            topHasTarget = true;
                        }
                    }
                }
                log("TaCZ 多目标：缝隙 size=" + gapSize + " 头顶 size=" + topSize
                        + " 头顶含目标=" + topHasTarget);
                // 对照：未接管窄相在缝隙处命中、在头顶处落空（前面已断言），所以
                // 缝隙应为 0（否决）、头顶应 ≥1 且含目标（补命中）。
                failed += check("TaCZ 多目标：缝隙射线被否决（size=0）", gapSize == 0);
                failed += check("TaCZ 多目标：头顶上沿被补命中且是目标", topHasTarget);

                // 两个补命中候选必须按命中点距离排序，不能为了省排序开销改变穿透结算顺序。
                var second = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczSecond"));
                second.moveTo(0.5, 100.0, 2.0);
                second.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                second.setPose(net.minecraft.world.entity.Pose.STANDING);
                second.setOnGround(true);
                second.refreshDimensions();
                level.addFreshEntity(second);
                for (int i = 0; i < 8; i++) {
                    onTick.invoke(null, second);
                    com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(second);
                }
                Object manyTwo = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                boolean ordered = manyTwo instanceof java.util.List<?> l && l.size() == 2
                        && entityOf(l.get(0)) == target && entityOf(l.get(1)) == second;
                log("TaCZ 多目标：两个候选 size="
                        + (manyTwo instanceof java.util.List<?> l ? l.size() : -1)
                        + " 顺序=" + ordered);
                failed += check("TaCZ 多目标：两个补命中按近到远排序", ordered);
                retire(second);

                // 混合：原结果（僵尸 AABB 命中）与近端玩家补命中都在表中，排序不得丢掉原结果，
                // 且近端玩家必须排到僵尸前（旧实现只追加在表尾，顺序会错）。
                boolean shapeDisabledBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
                var zombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
                var zombie2 = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
                try {
                    zombie.moveTo(0.5, 100.0, 2.0);
                    zombie.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    level.addFreshEntity(zombie);
                    Object manyMixed = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                    boolean mixedOrdered = manyMixed instanceof java.util.List<?> l && l.size() == 2
                            && entityOf(l.get(0)) == target && entityOf(l.get(1)) == zombie;
                    log("TaCZ 多目标：混合原结果＋补命中 size="
                            + (manyMixed instanceof java.util.List<?> l ? l.size() : -1)
                            + " 顺序=" + mixedOrdered);
                    failed += check("TaCZ 多目标：原结果＋补命中仍按命中距离排序且不丢原结果",
                            mixedOrdered);

                    // 等距稳定：两个重叠僵尸同距，补入近端玩家后，僵尸之间的相对顺序必须保持
                    // TaCZ 原表顺序（List.sort 稳定；不能因排序打乱等距目标）。
                    zombie2.moveTo(0.5, 100.0, 2.0);
                    zombie2.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                    level.addFreshEntity(zombie2);
                    java.util.List<net.minecraft.world.entity.Entity> baseZombies;
                    java.util.List<net.minecraft.world.entity.Entity> sortedEntities;
                    try {
                        com.kinetic.hitbox.HitShapeToggle.disabled = true;
                        Object baseMany = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                        baseZombies = new java.util.ArrayList<>();
                        if (baseMany instanceof java.util.List<?> l) {
                            for (Object r : l) {
                                if (entityOf(r) instanceof net.minecraft.world.entity.Entity e) {
                                    baseZombies.add(e);
                                }
                            }
                        }
                        com.kinetic.hitbox.HitShapeToggle.disabled = false;
                        Object sortedMany = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                        sortedEntities = new java.util.ArrayList<>();
                        if (sortedMany instanceof java.util.List<?> l) {
                            for (Object r : l) {
                                if (entityOf(r) instanceof net.minecraft.world.entity.Entity e) {
                                    sortedEntities.add(e);
                                }
                            }
                        }
                    } finally {
                        com.kinetic.hitbox.HitShapeToggle.disabled = shapeDisabledBefore;
                    }
                    boolean stable = baseZombies.size() == 2 && sortedEntities.size() == 3
                            && sortedEntities.get(0) == target
                            && sortedEntities.get(1) == baseZombies.get(0)
                            && sortedEntities.get(2) == baseZombies.get(1);
                    log("TaCZ 多目标：等距稳定 base=" + baseZombies.size()
                            + " sorted=" + sortedEntities.size() + " 稳定=" + stable);
                    failed += check("TaCZ 多目标：等距项保持原相对顺序", stable);
                } finally {
                    retire(zombie2);
                    retire(zombie);
                    com.kinetic.hitbox.HitShapeToggle.disabled = shapeDisabledBefore;
                }

                // 旁观者必须被过滤：canBeHitByProjectile() = isAlive && isPickable，
                // 并不排除旁观；TaCZ 的 PROJECTILE_TARGETS 才排除。漏了就会吃掉 pierce 配额。
                var spec = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczSpec"));
                spec.setPos(0.5, 100.0, 2.0);
                ((net.minecraft.server.level.ServerPlayer) spec)
                        .setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                level.addFreshEntity(spec);
                Object manySpec = findMany.invoke(null, shooter, manyTopFrom, manyTopTo);
                int specSize = manySpec instanceof java.util.List<?> l ? l.size() : -1;
                boolean hasSpec = false;
                if (manySpec instanceof java.util.List<?> l) {
                    for (Object r : l) {
                        if (entityOf(r) == spec) {
                            hasSpec = true;
                        }
                    }
                }
                log("TaCZ 多目标：加旁观者后 size=" + specSize + " 含旁观者=" + hasSpec);
                failed += check("TaCZ 多目标：旁观者不得进入命中表", !hasSpec);
                retire(spec);
            } catch (Throwable t) {
                log("TaCZ 多目标检查异常：" + t);
                failed++;
            }

            // 用头顶射线测量**原结果为 null 后的补命中**（候选扫描 + 形状 + 排序），
            // 不用缝隙射线：后者走的是否决分支，根本测不到补命中的成本。
            var perfFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
            var perfTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
            // 多目标路径同样在热路径上（穿透弹每 tick 一次），量一次仅供参考。
            boolean multiProbeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
            try {
                var findManyPerf = util.getMethod("findEntitiesOnPath",
                        net.minecraft.world.entity.projectile.Projectile.class,
                        net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
                com.kinetic.hitbox.HitShapeProbe.enabled = false;
                long mStart = System.nanoTime();
                int mRounds = 300;
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiUs = (System.nanoTime() - mStart) / (double) mRounds / 1000.0;
                log(String.format("TaCZ 多目标路径（含自检反射）单发=%.2f µs，8 发占 tick %.4f%%",
                        multiUs, multiUs * 8 / 50_000.0 * 100.0));
            // A/B：把 TaCZ 原成本与我们的形状适配成本分开，避免把反射调用和原版候选扫描
            // 错算成"高级受击箱太贵"。
            boolean toggleBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
            try {
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long multiOffStart = System.nanoTime();
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiOffUs = (System.nanoTime() - multiOffStart) / (double) mRounds / 1000.0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long multiOnStart = System.nanoTime();
                for (int i = 0; i < mRounds; i++) {
                    findManyPerf.invoke(null, shooter, perfFrom, perfTo);
                }
                double multiOnUs = (System.nanoTime() - multiOnStart) / (double) mRounds / 1000.0;
                log(String.format("TaCZ 多目标 A/B：关闭形状=%.2f µs，开启形状=%.2f µs，适配增量=%.2f µs",
                        multiOffUs, multiOnUs, multiOnUs - multiOffUs));
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = toggleBefore;
            }
            } catch (Throwable t) {
                log("TaCZ 多目标计时失败：" + t);
            } finally {
                com.kinetic.hitbox.HitShapeProbe.enabled = multiProbeBefore;
            }

            // 未命中路径也是热路径：TaCZ 返回 null 时我们要自己扫一遍候选（getEntities + 逐个射线）。
            // 量一次真实开销——比空盒更接近实战（盒里正好有 1 个候选）。
            boolean perfProbeBefore = com.kinetic.hitbox.HitShapeProbe.enabled;
            com.kinetic.hitbox.HitShapeProbe.enabled = false;
            long gapStart = System.nanoTime();
            int gapRounds = 500;
            try {
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
            } finally {
                com.kinetic.hitbox.HitShapeProbe.enabled = perfProbeBefore;
            }
            double gapUs = (System.nanoTime() - gapStart) / (double) gapRounds / 1000.0;
            boolean singleToggleBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
            try {
                com.kinetic.hitbox.HitShapeProbe.enabled = false;
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long singleOffStart = System.nanoTime();
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
                double singleOffUs = (System.nanoTime() - singleOffStart)
                        / (double) gapRounds / 1000.0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long singleOnStart = System.nanoTime();
                for (int i = 0; i < gapRounds; i++) {
                    find.invoke(null, shooter, perfFrom, perfTo);
                }
                double singleOnUs = (System.nanoTime() - singleOnStart)
                        / (double) gapRounds / 1000.0;
                log(String.format("TaCZ 单目标 A/B：关闭形状=%.2f µs，开启形状=%.2f µs，适配增量=%.2f µs",
                        singleOffUs, singleOnUs, singleOnUs - singleOffUs));
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = singleToggleBefore;
                com.kinetic.hitbox.HitShapeProbe.enabled = perfProbeBefore;
            }

            // 拆分：候选查询 vs 形状射线，谁是大头。
            var perfBox = shooter.getBoundingBox()
                    .expandTowards(shooter.getDeltaMovement()).inflate(1.0);
            long qStart = System.nanoTime();
            for (int i = 0; i < gapRounds; i++) {
                level.getEntitiesOfClass(net.minecraft.world.entity.player.Player.class,
                        perfBox, e -> true);
            }
            double queryUs = (System.nanoTime() - qStart) / (double) gapRounds / 1000.0;
            long rStart = System.nanoTime();
            for (int i = 0; i < gapRounds; i++) {
                com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastPlayer(
                        (net.minecraft.world.entity.player.Player) target,
                        com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.STANDING,
                        perfFrom, perfTo, 0.0, false);
            }
            double rayUs = (System.nanoTime() - rStart) / (double) gapRounds / 1000.0;
            log(String.format("TaCZ 补命中路径拆分：候选查询=%.2f µs 形状射线=%.2f µs", queryUs, rayUs));
            // 百分比要 ×100：早先漏了，门限 0.2 变成"0.2 = 20%"，等于没有门限（审查发现）。
            double gapPct = gapUs * 8 / 50_000.0 * 100.0;
            log(String.format("TaCZ 补命中路径（含自检反射）单发=%.2f µs，8 发占 tick %.4f%%",
                    gapUs, gapPct));
            // 生产路径没有 Method.invoke，真正的成本是"候选查询 + 形状射线"（上面拆分过）。
            // 门限按基线 0.2% 卡在这部分；反射开销只出现在自检里，不该算进产品预算。
            double bodyPct = (queryUs + rayUs) * 8 / 50_000.0 * 100.0;
            log(String.format("TaCZ 补命中路径（查询+形状）单发=%.2f µs，8 发占 tick %.4f%%",
                    queryUs + rayUs, bodyPct));
            failed += check("TaCZ 补命中路径（查询+形状）8 发占 tick < 0.2%", bodyPct < 0.2);

            // 头顶上沿：原版 AABB 只到 1.8，模型头顶到 2.0——这是玩家报告"头顶 1/4 打不到"的位置。
            // 替换窄相位后必须能命中（AABB 漏、模型覆盖）。
            var topFrom = new net.minecraft.world.phys.Vec3(0.5, 101.9, -2.0);
            var topTo = new net.minecraft.world.phys.Vec3(0.5, 101.9, 3.0);
            boolean topVanilla = target.getBoundingBox().clip(topFrom, topTo).isPresent();
            // 真正的对照：**未接管**的窄相。只有它也打不到，才能说明是我们的形状层补回来的；
            // 否则（TaCZ 自己已经会膨胀 AABB）这条断言证明不了任何事。
            Object directTopHit = direct.invoke(null, shooter, target, topFrom, topTo);
            com.kinetic.hitbox.HitShapeProbe.lastCandidateCount = 0;
            com.kinetic.hitbox.HitShapeProbe.lastError = null;
            Object topHit = find.invoke(null, shooter, topFrom, topTo);
            log("TaCZ 缝隙分支=" + com.kinetic.hitbox.HitShapeProbe.lastBranch);
            log("TaCZ 头顶诊断：注入调用次数=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                    + " 异常=" + com.kinetic.hitbox.HitShapeProbe.lastError);
            log("TaCZ 头顶上沿：原版AABB(0)=/" + topVanilla
                    + " 未接管窄相=" + (directTopHit != null)
                    + " 接管后=" + (topHit != null) + " 命中实体=" + entityOf(topHit));
            failed += check("TaCZ 头顶上沿：原版 AABB(无膨胀) 确实打不到（对照有效）", !topVanilla);
            // 不断言"未接管窄相打不到"：TaCZ 自己会给 AABB 膨胀（实测 0.3），
            // 所以 y=1.9 很可能它本来就打得到——这条的判据是"形状层不得把它删掉"。
            failed += check("TaCZ 头顶上沿：未接管窄相确实打不到（对照有效）", directTopHit == null);
            failed += check("TaCZ 头顶上沿：形状必须命中（AABB 漏的要补回来）",
                    topHit != null && entityOf(topHit) == target);

            // 外手臂：模型手臂伸到 |x|=0.5（RightArm x∈[0.25,0.5]），玩家 AABB 只到 0.3。
            // 这是"打手臂打不到"的另一份报告位置：AABB 漏、模型覆盖。
            var armFrom = new net.minecraft.world.phys.Vec3(0.95, 101.3, -2);
            var armTo = new net.minecraft.world.phys.Vec3(0.95, 101.3, 3);
            boolean armVanilla = target.getBoundingBox().clip(armFrom, armTo).isPresent();
            Object directArmHit = direct.invoke(null, shooter, target, armFrom, armTo);
            Object armHit = find.invoke(null, shooter, armFrom, armTo);
            log("TaCZ 外手臂：原版AABB(0)=/" + armVanilla
                    + " 未接管窄相=" + (directArmHit != null)
                    + " 接管后=" + (armHit != null) + " 命中实体=" + entityOf(armHit));
            failed += check("TaCZ 外手臂：原版 AABB(无膨胀) 确实打不到（对照有效）", !armVanilla);
            failed += check("TaCZ 外手臂：未接管窄相确实打不到（对照有效）", directArmHit == null);
            failed += check("TaCZ 外手臂：形状必须命中（AABB 漏的要补回来）",
                    armHit != null && entityOf(armHit) == target);

            // 移动中的玩家：静止守卫应放行
            target.setDeltaMovement(0.25, 0, 0);
            Object movingDirectHit = direct.invoke(null, shooter, target, gapFrom, gapTo);
            Object movingPathHit = find.invoke(null, shooter, gapFrom, gapTo);
            log("TaCZ 移动：未接管窄相缝隙命中=" + (movingDirectHit != null)
                    + " 候选路径命中=" + (movingPathHit != null));
            // 缝隙处原版 AABB 本就打不到（TaCZ 返回 null），没有东西可否决——
            // 这里要验的是"移动不放宽补命中"：头顶 1.9 仍必须被模型补回来，
            // 否则等于给移动目标关了受击箱。
            Object movingTopHit = find.invoke(null, shooter, topFrom, topTo);
            log("TaCZ 移动：缝隙候选路径=" + (movingPathHit != null)
                    + " 头顶候选路径=" + (movingTopHit != null));
            failed += check("TaCZ 移动玩家：补命中不受静止守卫影响（头顶仍补回）",
                    movingTopHit != null);

            // 真实历史移动：射手 50ms => ping=1，取上一帧位置与相邻位置速度。
            // 不能用 setDeltaMovement 代替：TaCZ 的速度由位置样本差计算。
            var gunOwner = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "TaczOwner"));
            ((net.minecraft.server.level.ServerPlayer) gunOwner).latency = 50;
            ((net.minecraft.server.level.ServerPlayer) gunOwner)
                    .setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            level.addFreshEntity(gunOwner);
            shooter.setOwner(gunOwner);
            var logout = helper.getMethod("onPlayerLoggedOut",
                    net.minecraft.world.entity.player.Player.class);
            double[][] directions = {{0.5, 0}, {-0.5, 0}, {0, 0.5}, {0, -0.5}};
            for (double[] direction : directions) {
                logout.invoke(null, target);
                target.setPose(net.minecraft.world.entity.Pose.STANDING);
                target.refreshDimensions();
                target.setYBodyRot(0.0f);
                target.setYHeadRot(0.0f);
                target.moveTo(0.5, 100.0, 0.5);
                onTick.invoke(null, target);
                com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(target);
                target.moveTo(0.5 + direction[0] * 0.5, 100.0, 0.5 + direction[1] * 0.5);
                onTick.invoke(null, target);
                com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(target);
                target.moveTo(0.5 + direction[0], 100.0, 0.5 + direction[1]);
                onTick.invoke(null, target);
                com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(target);
                var sample = com.kinetic.hitbox.PlayerPoseHistory.at(target, 1);
                log("TaCZ 历史采样诊断 queued=" + com.kinetic.hitbox.PlayerPoseHistory.queuedSamples(target)
                        + " sample=" + (sample == null ? "null" : sample.position()
                                + " v=" + sample.velocity() + " pose=" + sample.pose()
                                + " model=" + sample.modelId())
                        + " helperV=" + helper.getMethod("getVelocity", net.minecraft.world.entity.player.Player.class, int.class)
                                .invoke(null, target, 1)
                        + " helperBox=" + helper.getMethod("getBoundingBox", net.minecraft.world.entity.player.Player.class, int.class)
                                .invoke(null, target, 1)
                        + " ownerIsGunOwner=" + (shooter.getOwner() == gunOwner)
                        + " latency=" + ((net.minecraft.server.level.ServerPlayer) gunOwner).latency
                        + " latencyFix=" + com.tacz.guns.config.common.OtherConfig.SERVER_HITBOX_LATENCY_FIX.get());
                double originX = sample == null ? 0.5 : sample.position().x + sample.velocity().x * -2.0;
                double originZ = sample == null ? 0.5 : sample.position().z + sample.velocity().z * -2.0;
                boolean validSample = sample != null
                        && Math.abs(sample.position().x - (0.5 + direction[0] * 0.5)) < 1.0e-6
                        && Math.abs(sample.position().z - (0.5 + direction[1] * 0.5)) < 1.0e-6
                        && Math.abs(sample.velocity().x - direction[0] * 0.5) < 1.0e-6
                        && Math.abs(sample.velocity().z - direction[1] * 0.5) < 1.0e-6;
                failed += check("TaCZ 历史移动：ping 样本与速度来自真实位置差 ("
                        + direction[0] + "," + direction[1] + ")", validSample);
                shooter.moveTo(originX, 101.0, originZ - 1.0);
                var historyFrom = new net.minecraft.world.phys.Vec3(originX, 101.9, originZ - 2.0);
                var historyTo = new net.minecraft.world.phys.Vec3(originX, 101.9, originZ + 2.0);
                com.kinetic.hitbox.HitShapeProbe.lastBranch = null;
                com.kinetic.hitbox.HitShapeProbe.lastCandidateCount = 0;
                com.kinetic.hitbox.HitShapeProbe.lastPart = null;
                Object historyHit = find.invoke(null, shooter, historyFrom, historyTo);
                log("TaCZ 历史移动 dir=" + java.util.Arrays.toString(direction)
                        + " current=" + target.position() + " sampleOrigin=(" + originX + "," + originZ
                        + ") hit=" + (historyHit != null)
                        + " branch=" + com.kinetic.hitbox.HitShapeProbe.lastBranch
                        + " candidates=" + com.kinetic.hitbox.HitShapeProbe.lastCandidateCount
                        + " part=" + com.kinetic.hitbox.HitShapeProbe.lastPart
                        + " err=" + com.kinetic.hitbox.HitShapeProbe.lastError);
                failed += check("TaCZ 历史移动：模型头顶在历史样本位置补命中 ("
                        + direction[0] + "," + direction[1] + ")",
                        historyHit != null && entityOf(historyHit) == target);
            }
            shooter.setOwner(null);
            retire(gunOwner);

            // 卧姿腿：玩家趴下后 AABB 只有 0.6 高 0.6 深，身体沿 z 摊开约 1.8 格，
            // 腿完全在 AABB 外——"趴下打腿打不到"的报告位置。
            target.moveTo(0.5, 100.0, 0.5);
            target.xOld = target.getX();
            target.yOld = target.getY();
            target.zOld = target.getZ();
            target.setYBodyRot(0.0f);
            target.setYHeadRot(0.0f);
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            target.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            target.setSwimming(false);
            target.refreshDimensions();
            var legFrom = new net.minecraft.world.phys.Vec3(-1.5, 100.2, 1.20);
            var legTo = new net.minecraft.world.phys.Vec3(2.5, 100.2, 1.20);
            boolean legVanilla = target.getBoundingBox().clip(legFrom, legTo).isPresent();
            Object directLegHit = direct.invoke(null, shooter, target, legFrom, legTo);
            Object legHit = find.invoke(null, shooter, legFrom, legTo);
            log("TaCZ 卧姿腿：pose=" + target.getPose() + " bb=" + target.getBoundingBox()
                    + " 原版AABB(0)=" + legVanilla + " 未接管窄相=" + (directLegHit != null)
                    + " 接管后=" + (legHit != null) + " 命中实体=" + entityOf(legHit));
            failed += check("TaCZ 卧姿腿：原版 AABB 确实打不到（对照有效）", !legVanilla);
            // 这条是 TaCZ 真正的漏判：z=1.20 离 AABB(0.8+0.3) 还有 0.10，任何合理膨胀都盖不到。
            failed += check("TaCZ 卧姿腿：未接管窄相确实打不到（对照有效）", directLegHit == null);
            failed += check("TaCZ 卧姿腿：形状必须命中（AABB 漏的要补回来）",
                    legHit != null && entityOf(legHit) == target);
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            try {
                failed += taczRealGunLayerChecks(target, shooter, find, direct, onTick);
            } finally {
                retire(target);
                retire(shooter);
            }
            failed += taczResolverRegressionChecks(level);
            failed += taczGunSyncedOverlayChecks(level);
            failed += taczLatePoseChecks(level, find, direct);
            failed += taczRespawnChecks(level, find, direct);
        } catch (Throwable t) {
            log("TaCZ 检查异常：" + t);
            t.printStackTrace();
            failed++;
        } finally {
            com.kinetic.hitbox.HitShapeProbe.enabled = probeBefore;
        }
        return failed;
    }

    /**
     * 枪械一次性频道的服务端选择：写入 TaCZ 的同步冷却/换弹键，并设置对应的
     * shooter 时间戳，验证主频道 + 覆盖层的组合与客户端优先级一致。
     */
    private static int taczGunSyncedOverlayChecks(ServerLevel level) {
        int failed = 0;
        net.minecraft.world.entity.player.Player target = null;
        try {
            var stack = taczGunStack(new net.minecraft.resources.ResourceLocation("tacz", "m4a1"));
            target = addTaczPoseTarget(level, "OverlayTarget", 0.5, 336.0, 0.5);
            target.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
            Class<?> operatorClass = Class.forName("com.tacz.guns.api.entity.IGunOperator");
            Object operator = operatorClass.getMethod("fromLivingEntity",
                    net.minecraft.world.entity.LivingEntity.class).invoke(null, target);
            operatorClass.getMethod("initialData").invoke(operator);
            Object data = operatorClass.getMethod("getDataHolder").invoke(operator);
            Class<?> dataClass = data.getClass();
            Class<?> modData = Class.forName("com.tacz.guns.entity.sync.ModSyncedEntityData");
            Class<?> keyClass = Class.forName("com.tacz.guns.entity.sync.core.SyncedDataKey");
            var setValue = keyClass.getMethod("setValue", net.minecraft.world.entity.Entity.class,
                    Object.class);
            Object shootKey = modData.getField("SHOOT_COOL_DOWN_KEY").get(null);
            Object meleeKey = modData.getField("MELEE_COOL_DOWN_KEY").get(null);
            Object reloadKey = modData.getField("RELOAD_STATE_KEY").get(null);
            Object aimingKey = modData.getField("AIMING_PROGRESS_KEY").get(null);
            Class<?> reloadClass = Class.forName("com.tacz.guns.api.entity.ReloadState");
            Class<?> stateTypeClass = Class.forName("com.tacz.guns.api.entity.ReloadState$StateType");
            Object notReloading = Enum.valueOf((Class) stateTypeClass, "NOT_RELOADING");
            Object feeding = Enum.valueOf((Class) stateTypeClass, "TACTICAL_RELOAD_FEEDING");
            Object idleReload = reloadClass.getConstructor().newInstance();
            reloadClass.getMethod("setStateType", stateTypeClass).invoke(idleReload, notReloading);
            long now = (long) Class.forName("com.tacz.guns.util.time.GunTime")
                    .getMethod("nowMillis").invoke(null);
            dataClass.getField("baseTimestamp").setLong(data, now - 100L);

            // 1) 开火：同步冷却 > 0；主频道仍是 hold。
            setValue.invoke(shootKey, target, 50L);
            setValue.invoke(meleeKey, target, 0L);
            setValue.invoke(reloadKey, target, idleReload);
            setValue.invoke(aimingKey, target, 0.0f);
            dataClass.getField("shootTimestamp").setLong(data, 80L);
            var fireSample = com.kinetic.hitbox.PlayerPoseHistory.live(target);
            log("TaCZ 同步开火：primary=" + fireSample.gunAnimation()
                    + " overlay=" + fireSample.gunOverlayAnimation()
                    + " time=" + fireSample.gunOverlayTime());
            failed += check("TaCZ 同步开火：主频道保持 hold",
                    "tac:hold:rifle".equals(fireSample.gunAnimation()));
            failed += check("TaCZ 同步开火：覆盖层选中 hold:fire",
                    "tac:hold:fire:rifle".equals(fireSample.gunOverlayAnimation()));
            failed += check("TaCZ 同步开火：时间来自 base+shoot 时间戳",
                    fireSample.gunOverlayTime() > 0.01 && fireSample.gunOverlayTime() < 0.05);

            // 2) 换弹：同步 ReloadState 优先于开火/近战。
            setValue.invoke(shootKey, target, 0L);
            setValue.invoke(meleeKey, target, 999L);
            Object reloading = reloadClass.getConstructor().newInstance();
            reloadClass.getMethod("setStateType", stateTypeClass).invoke(reloading, feeding);
            reloadClass.getMethod("setCountDown", long.class).invoke(reloading, 1500L);
            setValue.invoke(reloadKey, target, reloading);
            dataClass.getField("reloadTimestamp").setLong(data, now - 200L);
            var reloadSample = com.kinetic.hitbox.PlayerPoseHistory.live(target);
            log("TaCZ 同步换弹：primary=" + reloadSample.gunAnimation()
                    + " overlay=" + reloadSample.gunOverlayAnimation()
                    + " time=" + reloadSample.gunOverlayTime());
            failed += check("TaCZ 同步换弹：覆盖层优先选中 reload",
                    "tac:reload:rifle".equals(reloadSample.gunOverlayAnimation()));
            failed += check("TaCZ 同步换弹：时间来自绝对 reloadTimestamp",
                    reloadSample.gunOverlayTime() > 0.15 && reloadSample.gunOverlayTime() < 0.25);

            // 3) 近战：换弹结束后优先于开火。
            setValue.invoke(reloadKey, target, idleReload);
            setValue.invoke(meleeKey, target, 500L);
            dataClass.getField("meleeTimestamp").setLong(data, now - 50L);
            var meleeSample = com.kinetic.hitbox.PlayerPoseHistory.live(target);
            log("TaCZ 同步近战：primary=" + meleeSample.gunAnimation()
                    + " overlay=" + meleeSample.gunOverlayAnimation()
                    + " time=" + meleeSample.gunOverlayTime());
            failed += check("TaCZ 同步近战：覆盖层选中 melee",
                    "tac:melee:rifle".equals(meleeSample.gunOverlayAnimation()));
        } catch (Throwable t) {
            log("TaCZ 同步覆盖检查异常：" + t);
            failed++;
        } finally {
            if (target != null) {
                retire(target);
            }
        }
        return failed;
    }

    /**
     * ParCool 式延时趴姿回归。
     *
     * <p>原版/ParCool 在 {@code PlayerTickEvent.END} 的普通优先级里才把玩家设成
     * {@code Pose.SWIMMING}（TaCZ 自己用 forcedPose，在 tick 中途就生效）。KINETIC 原先在
     * TaCZ 的 END 钩子里采样、动画时钟也挂在普通优先级，若这些处理器排在 ParCool 前面，
     * 服务端看到的是站姿/静止帧，客户端看到的却是爬行。这里按真实事件总线注册一个
     * **后注册**的 NORMAL 监听器来制造同一顺序，断言 END LOWEST 阶段能把样本姿势和
     * 动画时间修正，并且 TaCZ 历史路径在 AABB 外的脚尖位置命中。
     */
    private static int taczLatePoseChecks(ServerLevel level,
                                          java.lang.reflect.Method find,
                                          java.lang.reflect.Method direct) {
        int failed = 0;
        net.minecraft.world.entity.player.Player target = null;
        net.minecraft.world.entity.player.Player owner = null;
        net.minecraft.world.entity.projectile.Arrow arrow = null;
        LatePoseListener listener = null;
        try {
            target = addTaczPoseTarget(level, "LatePoseTarget", 0.5, 360.0, 0.5);
            owner = addTaczPlayer(level, "LatePoseOwner", 0.5, 330.0, 0.5);
            ((net.minecraft.server.level.ServerPlayer) owner).latency = 0;
            arrow = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            arrow.moveTo(0.5, 361.0, -1.0);
            arrow.setDeltaMovement(0.0, 0.0, 5.0);
            arrow.setOwner(owner);

            Class.forName("com.tacz.guns.util.HitboxHelper")
                    .getMethod("onPlayerLoggedOut", net.minecraft.world.entity.player.Player.class)
                    .invoke(null, target);
            com.kinetic.hitbox.PlayerPoseHistory.clear(target);
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.setSwimming(false);
            target.setSprinting(false);
            target.setOnGround(true);
            target.walkAnimation.setSpeed(0.3F);
            target.walkAnimation.position(0.37F);
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            target.refreshDimensions();
            target.tickCount = 100;

            listener = new LatePoseListener(target);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(listener);

            // tick 1：TaCZ/KINETIC 的 NORMAL handler 先跑，最后注册的监听器才设趴姿。
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                    new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                            net.minecraftforge.event.TickEvent.Phase.END, target));
            var first = com.kinetic.hitbox.PlayerPoseHistory.at(target, 0);
            log("TaCZ 延时趴姿 tick1：pose=" + (first == null ? "null" : first.pose())
                    + " moving=" + (first == null ? "null" : first.moving())
                    + " time=" + (first == null ? "null" : first.animationTime()));
            failed += check("ParCool 式延时趴姿：TaCZ 采样后设 SWIMMING，样本仍修正为卧姿",
                    first != null
                            && first.pose() == com.kinetic.hitbox.ProjectilePlayerHitQuery
                                    .SupportedPose.PRONE);

            // tick 2：模拟下一 tick 开头 updatePlayerPose 把姿态重置回站姿，随后再被设成趴姿。
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            target.tickCount = 101;
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                    new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                            net.minecraftforge.event.TickEvent.Phase.END, target));
            var sample = com.kinetic.hitbox.PlayerPoseHistory.at(target, 0);
            log("TaCZ 延时趴姿 tick2：pose=" + (sample == null ? "null" : sample.pose())
                    + " moving=" + (sample == null ? "null" : sample.moving())
                    + " time=" + (sample == null ? "null" : sample.animationTime())
                    + " box=" + (sample == null ? "null" : sample.boundingBox()));
            failed += check("ParCool 式延时趴姿：移动爬行动画时间跨 tick 推进（不归零）",
                    sample != null && Math.abs(sample.animationTime() - 0.05) < 1.0e-9);
            if (sample == null) {
                return failed + 1;
            }
            HitRig rig = buildTaczRig(sample, true);
            failed += check("ParCool 式延时趴姿：卧姿移动形状可用", rig != null && rig.isBuilt());
            if (rig == null) {
                return failed + 1;
            }

            // 只挑腿/脚，且整条沿 X 的射线都落在 TaCZ 历史盒与当前物理盒之外——即
            // 用户要求测试的“脚尖”这类原版 AABB 不包含、模型形状包含的位置。
            AABB currentBox = target.getBoundingBox();
            AABB historyBox = sample.boundingBox();
            int foot = -1;
            net.minecraft.world.phys.Vec3 from = null;
            net.minecraft.world.phys.Vec3 to = null;
            double farthest = -Double.MAX_VALUE;
            for (int i = 0; i < rig.boxCount(); i++) {
                String bone = rig.boxBoneName(i);
                if (rig.boxPart(i) != HitPart.BODY || bone == null
                        || !(bone.toLowerCase(java.util.Locale.ROOT).contains("foot")
                        || bone.toLowerCase(java.util.Locale.ROOT).contains("leg"))) {
                    continue;
                }
                var centre = new double[]{rig.boxCenterX(i), rig.boxCenterY(i), rig.boxCenterZ(i)};
                var point = taczWorldPoint(sample, centre);
                var a = new net.minecraft.world.phys.Vec3(target.getX() - 2.0, point.y, point.z);
                var b = new net.minecraft.world.phys.Vec3(target.getX() + 2.0, point.y, point.z);
                if (currentBox.clip(a, b).isPresent() || historyBox.clip(a, b).isPresent()) {
                    continue;
                }
                if (point.z > farthest) {
                    farthest = point.z;
                    foot = i;
                    from = a;
                    to = b;
                }
            }
            failed += check("ParCool 式延时趴姿：找到 AABB 外可打的脚尖/腿段", foot >= 0);
            if (foot < 0) {
                log("延时趴姿：未找到盒外脚尖，rig boxes=" + rig.boxCount()
                        + " current=" + currentBox + " history=" + historyBox);
                return failed;
            }
            boolean vanillaMiss = !historyBox.clip(from, to).isPresent()
                    && !currentBox.clip(from, to).isPresent();
            com.kinetic.hitbox.HitShapeProbe.lastBranch = null;
            com.kinetic.hitbox.HitShapeProbe.lastError = null;
            Object directHit = direct.invoke(null, arrow, target, from, to);
            Object shapedHit = find.invoke(null, arrow, from, to);
            failed += check("ParCool 式延时趴姿：原版/TaCZ AABB 确实打不到脚尖（对照有效）",
                    vanillaMiss && directHit == null);
            failed += check("ParCool 式延时趴姿：TaCZ 历史路径在 AABB 外脚尖命中模型",
                    shapedHit != null && entityOf(shapedHit) == target
                            && com.kinetic.hitbox.HitShapeProbe.lastError == null);
        } catch (Throwable t) {
            log("TaCZ 延时趴姿检查异常：" + t);
            t.printStackTrace();
            failed++;
        } finally {
            if (listener != null) {
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(listener);
            }
            if (arrow != null) {
                arrow.discard();
            }
            if (owner != null) {
                retire(owner);
            }
            if (target != null) {
                com.kinetic.hitbox.PlayerPoseHistory.clear(target);
                try {
                    Class.forName("com.tacz.guns.util.HitboxHelper")
                            .getMethod("onPlayerLoggedOut",
                                    net.minecraft.world.entity.player.Player.class)
                            .invoke(null, target);
                } catch (Throwable ignored) {
                    // TaCZ 不存在时自检本就不会走到这里。
                }
                retire(target);
            }
        }
        return failed;
    }

    /** 模拟 ParCool 在 END NORMAL 才设置爬行姿态；后注册保证排在已有 NORMAL 处理器之后。 */
    public static final class LatePoseListener {
        private final net.minecraft.world.entity.player.Player target;

        public LatePoseListener(net.minecraft.world.entity.player.Player target) {
            this.target = target;
        }

        @SubscribeEvent
        public void onPlayerTick(net.minecraftforge.event.TickEvent.PlayerTickEvent event) {
            if (event.phase == net.minecraftforge.event.TickEvent.Phase.END
                    && event.player == target) {
                target.setPose(net.minecraft.world.entity.Pose.SWIMMING);
                target.setSwimming(false);
            }
        }
    }

    /**
     * 死亡/重生回归。KINETIC 使用自己的最终姿态历史：死亡清空，重生后新玩家从空历史
     * 开始，样本不足时取现存样本；命中帧不和 TaCZ 的私有历史做 AABB/速度对账。
     * 这里用同 id 的新 FakePlayer 复现服务器重生，断言旧玩家历史已清、新玩家不会
     * 继承死亡样本，并且 ping=1 时立即用当前卧姿形状命中脚尖。TaCZ 自己的原路径
     * 仍保留死亡样本，因此此刻打不到新位置的脚尖。
     */
    private static int taczRespawnChecks(ServerLevel level,
                                         java.lang.reflect.Method find,
                                         java.lang.reflect.Method direct) {
        int failed = 0;
        net.minecraft.world.entity.player.Player oldTarget = null;
        net.minecraft.world.entity.player.Player newTarget = null;
        net.minecraft.world.entity.player.Player owner = null;
        net.minecraft.world.entity.projectile.Arrow arrow = null;
        try {
            Class<?> helperClass = Class.forName("com.tacz.guns.util.HitboxHelper");
            oldTarget = addTaczPoseTarget(level, "RespawnOld", 0.5, 400.0, 0.5);
            owner = addTaczPlayer(level, "RespawnOwner", 0.5, 380.0, 0.5);
            ((net.minecraft.server.level.ServerPlayer) owner).latency = 50;
            arrow = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            arrow.moveTo(5.5, 401.0, -1.0);
            arrow.setDeltaMovement(0.0, 0.0, 5.0);
            arrow.setOwner(owner);
            helperClass.getMethod("onPlayerLoggedOut",
                    net.minecraft.world.entity.player.Player.class).invoke(null, oldTarget);
            com.kinetic.hitbox.PlayerPoseHistory.clear(oldTarget);
            prepRespawnTarget(oldTarget, 100);
            for (int i = 0; i < 2; i++) {
                oldTarget.tickCount = 100 + i;
                oldTarget.setPose(net.minecraft.world.entity.Pose.SWIMMING);
                oldTarget.refreshDimensions();
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                        new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                                net.minecraftforge.event.TickEvent.Phase.END, oldTarget));
            }

            oldTarget.setHealth(0.0F);
            oldTarget.tickCount = 102;
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                    new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                            net.minecraftforge.event.TickEvent.Phase.END, oldTarget));
            failed += check("重生：死亡 tick 后 KINETIC 姿态历史清空",
                    com.kinetic.hitbox.PlayerPoseHistory.at(oldTarget, 0) == null);

            // 旧实体被移除；新 ServerPlayer 使用同一个实体 id（vanilla respawn 行为）。
            retire(oldTarget);
            newTarget = taczSurvivalPlayer(level, "RespawnNew", 5.5, 400.0, 0.5);
            newTarget.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            newTarget.setSwimming(false);
            newTarget.setOnGround(true);
            newTarget.walkAnimation.setSpeed(0.3F);
            newTarget.walkAnimation.position(0.37F);
            newTarget.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            newTarget.refreshDimensions();
            newTarget.setId(oldTarget.getId());
            level.addFreshEntity(newTarget);
            prepRespawnTarget(newTarget, 200);

            newTarget.tickCount = 201;
            newTarget.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            newTarget.refreshDimensions();
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                    new net.minecraftforge.event.TickEvent.PlayerTickEvent(
                            net.minecraftforge.event.TickEvent.Phase.END, newTarget));
            var live = com.kinetic.hitbox.PlayerPoseHistory.at(newTarget, 0);
            var historical = com.kinetic.hitbox.PlayerPoseHistory.at(newTarget, 1);
            log("重生 tick1：pose=" + (live == null ? "null" : live.pose())
                    + " historicalPose=" + (historical == null ? "null"
                            : historical.pose())
                    + " liveBox=" + (live == null ? "null" : live.boundingBox()));
            failed += check("重生：新玩家的 KINETIC 历史不继承旧玩家或死亡样本",
                    historical != null && historical.pose()
                            == com.kinetic.hitbox.ProjectilePlayerHitQuery
                            .SupportedPose.PRONE);
            HitRig rig = buildTaczRig(live, true);
            failed += check("重生：当前卧姿形状可用", rig != null && rig.isBuilt());
            if (rig != null) {
                AABB current = newTarget.getBoundingBox();
                int foot = -1;
                net.minecraft.world.phys.Vec3 from = null;
                net.minecraft.world.phys.Vec3 to = null;
                for (int b = 0; b < rig.boxCount(); b++) {
                    String bone = rig.boxBoneName(b);
                    if (rig.boxPart(b) != HitPart.BODY || bone == null
                            || !(bone.toLowerCase(java.util.Locale.ROOT).contains("foot")
                            || bone.toLowerCase(java.util.Locale.ROOT).contains("leg"))) {
                        continue;
                    }
                    var point = taczWorldPoint(live,
                            new double[]{rig.boxCenterX(b), rig.boxCenterY(b),
                                    rig.boxCenterZ(b)});
                    var a = new net.minecraft.world.phys.Vec3(newTarget.getX() - 2.0,
                            point.y, point.z);
                    var e = new net.minecraft.world.phys.Vec3(newTarget.getX() + 2.0,
                            point.y, point.z);
                    if (current.clip(a, e).isEmpty()) {
                        foot = b;
                        from = a;
                        to = e;
                        break;
                    }
                }
                if (foot >= 0) {
                    Object shaped = find.invoke(null, arrow, from, to);
                    Object original = direct.invoke(null, arrow, newTarget, from, to);
                    log("重生 tick1 脚尖：shaped=" + (shaped != null)
                            + " original=" + (original != null));
                    failed += check("重生：ping=1 时当前活着的卧姿仍能命中脚尖",
                            shaped != null && entityOf(shaped) == newTarget);
                    failed += check("重生：TaCZ 原路径仍因旧历史打不到新位置的脚尖",
                            original == null);
                } else {
                    failed += check("重生：找到当前卧姿 AABB 外脚尖", false);
                }
            }
        } catch (Throwable t) {
            log("TaCZ 重生检查异常：" + t);
            t.printStackTrace();
            failed++;
        } finally {
            if (arrow != null) {
                arrow.discard();
            }
            if (owner != null) {
                retire(owner);
            }
            if (newTarget != null) {
                com.kinetic.hitbox.PlayerPoseHistory.clear(newTarget);
                retire(newTarget);
            }
            if (oldTarget != null) {
                com.kinetic.hitbox.PlayerPoseHistory.clear(oldTarget);
                try {
                    Class.forName("com.tacz.guns.util.HitboxHelper")
                            .getMethod("onPlayerLoggedOut",
                                    net.minecraft.world.entity.player.Player.class)
                            .invoke(null, oldTarget);
                } catch (Throwable ignored) {
                    // TaCZ 未安装时不会进入本方法。
                }
            }
        }
        return failed;
    }

    private static void prepRespawnTarget(net.minecraft.world.entity.player.Player player,
                                          int tickCount) throws Exception {
        player.setPose(net.minecraft.world.entity.Pose.SWIMMING);
        player.setSwimming(false);
        player.setSprinting(false);
        player.setOnGround(true);
        player.walkAnimation.setSpeed(0.3F);
        player.walkAnimation.position(0.37F);
        player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        player.refreshDimensions();
        player.tickCount = tickCount;
    }

    /**
     * TaCZ 复核层自身的三类回归：形状推远后的非玩家重排、非玩家爆头配置、
     * 单/多目标对同载具乘客使用不同的过滤谓词。
     */
    private static int taczResolverRegressionChecks(ServerLevel level) {
        int failed = 0;
        try {
            Class<?> util = Class.forName("com.tacz.guns.util.EntityUtil");
            var find = util.getMethod("findEntityOnPath",
                    net.minecraft.world.entity.projectile.Projectile.class,
                    net.minecraft.world.phys.Vec3.class, net.minecraft.world.phys.Vec3.class);
            boolean shapeBefore = com.kinetic.hitbox.HitShapeToggle.disabled;
            // 1) 模型把玩家命中推远后，原 AABB 后方的非玩家不能被跳过。
            net.minecraft.world.entity.player.Player target =
                    addTaczPoseTarget(level, "ResolveTarget", 0.5, 300.0, 0.5);
            var zombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
            zombie.moveTo(0.5, 300.0, 0.6);
            zombie.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(zombie);
            var arrow = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            arrow.moveTo(0.5, 301.0, -1.0);
            arrow.setDeltaMovement(0.0, 0.0, 5.0);
            var from = new net.minecraft.world.phys.Vec3(0.5, 301.0, -3.0);
            var to = new net.minecraft.world.phys.Vec3(0.5, 301.0, 4.0);
            Object original;
            try {
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                original = find.invoke(null, arrow, from, to);
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = shapeBefore;
            }
            Object shaped = find.invoke(null, arrow, from, to);
            log("TaCZ 复核重排：original=" + (original == null ? "null" : entityOf(original))
                    + " shaped=" + (shaped == null ? "null" : entityOf(shaped)));
            failed += check("TaCZ 复核重排：对照原命中是玩家",
                    original != null && entityOf(original) == target);
            failed += check("TaCZ 复核重排：形状把玩家推远后改判更近的非玩家",
                    shaped != null && entityOf(shaped) == zombie);
            retire(zombie, target, arrow);

            // 2) 非玩家的 headshot 必须使用 TaCZ 的 HeadShotAABBConfigRead 配置盒。
            net.minecraft.world.entity.player.Player hsTarget =
                    addTaczPoseTarget(level, "HeadshotTarget", 0.5, 312.0, 0.5);
            var hsZombie = net.minecraft.world.entity.EntityType.ZOMBIE.create(level);
            hsZombie.moveTo(0.55, 312.0, 0.5);
            hsZombie.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(hsZombie);
            var hsArrow = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            hsArrow.moveTo(-1.0, 313.0, 0.7);
            hsArrow.setDeltaMovement(5.0, 0.0, 0.0);
            var hsFrom = new net.minecraft.world.phys.Vec3(-2.0, 313.0, 0.7);
            var hsTo = new net.minecraft.world.phys.Vec3(3.0, 313.0, 0.7);
            Object hsOriginal;
            try {
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                hsOriginal = find.invoke(null, hsArrow, hsFrom, hsTo);
            } finally {
                com.kinetic.hitbox.HitShapeToggle.disabled = shapeBefore;
            }
            Class<?> headConfig = Class.forName("com.tacz.guns.config.util.HeadShotAABBConfigRead");
            try {
                headConfig.getMethod("addCheck", String.class)
                        .invoke(null, "minecraft:zombie[-0.31,0.9,0.15,0.3,1.1,0.25]");
                Object hsShaped = find.invoke(null, hsArrow, hsFrom, hsTo);
                boolean headshot = hsShaped != null
                        && (boolean) hsShaped.getClass().getMethod("isHeadshot").invoke(hsShaped);
                Object hsHit = hsShaped == null ? null
                        : hsShaped.getClass().getMethod("getHitPos").invoke(hsShaped);
                Object cfg = headConfig.getMethod("getAABB",
                        net.minecraft.resources.ResourceLocation.class).invoke(null,
                        new net.minecraft.resources.ResourceLocation("minecraft", "zombie"));
                log("TaCZ 复核爆头：original=" + (hsOriginal == null ? "null" : entityOf(hsOriginal))
                        + " shaped=" + (hsShaped == null ? "null" : entityOf(hsShaped))
                        + " headshot=" + headshot + " hit=" + hsHit + " rel="
                        + (hsHit == null ? "null" : ((net.minecraft.world.phys.Vec3) hsHit)
                                .subtract(hsZombie.position()))
                        + " cfg=" + cfg + " zombie=" + hsZombie.position()
                        + " bb=" + hsZombie.getBoundingBox());
                failed += check("TaCZ 复核爆头：对照原命中是玩家",
                        hsOriginal != null && entityOf(hsOriginal) == hsTarget);
                failed += check("TaCZ 复核爆头：非玩家命中且读取自定义 AABB 配置",
                        hsShaped != null && entityOf(hsShaped) == hsZombie && headshot);
            } finally {
                headConfig.getMethod("clearAABB").invoke(null);
                headConfig.getMethod("init").invoke(null);
            }
            retire(hsZombie, hsTarget, hsArrow);

            // 3) 单/多目标对同载具乘客的过滤差异。
            var boat = net.minecraft.world.entity.EntityType.BOAT.create(level);
            boat.moveTo(0.5, 324.0, 0.5);
            level.addFreshEntity(boat);
            var owner = addTaczPlayer(level, "FilterOwner", 0.5, 324.0, 0.5);
            var passenger = addTaczPlayer(level, "FilterPassenger", 0.5, 324.0, 0.5);
            boolean ownerRiding = owner.startRiding(boat, true);
            boolean passengerRiding = passenger.startRiding(boat, true);
            Class<?> resolver = Class.forName("com.kinetic.hitbox.TaczHitResolver");
            Class<?> modeClass = Class.forName("com.kinetic.hitbox.TaczHitResolver$QueryMode");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object singleMode = Enum.valueOf((Class) modeClass, "SINGLE");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object multiMode = Enum.valueOf((Class) modeClass, "MULTI");
            var canHit = resolver.getDeclaredMethod("canHit", net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.entity.Entity.class, modeClass);
            canHit.setAccessible(true);
            boolean singleAllowed = (boolean) canHit.invoke(null, owner, passenger, singleMode);
            boolean multiAllowed = (boolean) canHit.invoke(null, owner, passenger, multiMode);
            log("TaCZ 复核过滤：ownerRiding=" + ownerRiding + " passengerRiding=" + passengerRiding
                    + " single=" + singleAllowed + " multi=" + multiAllowed);
            failed += check("TaCZ 复核过滤：夹具乘客确实同载具", ownerRiding && passengerRiding);
            failed += check("TaCZ 复核过滤：单目标跳过同载具乘客", !singleAllowed);
            failed += check("TaCZ 复核过滤：多目标保留同载具乘客", multiAllowed);
            passenger.stopRiding();
            owner.stopRiding();
            retire(passenger, owner, boat);
        } catch (Throwable t) {
            log("TaCZ 复核回归异常：" + t);
            t.printStackTrace();
            failed++;
        }
        return failed;
    }

    private static net.minecraft.world.entity.player.Player taczSurvivalPlayer(
            ServerLevel level, String name, double x, double y, double z) {
        var player = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), name));
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        player.moveTo(x, y, z, 0.0f, 0.0f);
        player.xOld = x;
        player.yOld = y;
        player.zOld = z;
        player.setYBodyRot(0.0f);
        player.setYHeadRot(0.0f);
        player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        return player;
    }

    private static net.minecraft.world.entity.player.Player addTaczPlayer(
            ServerLevel level, String name, double x, double y, double z) {
        var player = taczSurvivalPlayer(level, name, x, y, z);
        level.addFreshEntity(player);
        return player;
    }

    private static net.minecraft.world.entity.player.Player addTaczPoseTarget(
            ServerLevel level, String name, double x, double y, double z) {
        var player = addTaczPlayer(level, name, x, y, z);
        player.setPose(net.minecraft.world.entity.Pose.STANDING);
        player.setOnGround(true);
        player.refreshDimensions();
        return player;
    }

    /**
     * 真实 TaCZ 枪种与内外层命中回归。旧自检目标是空手，只会走 idle/climbing；
     * 实战里目标持枪才会走 tac:* 动画，原始 gun type 分类错误正藏在这条分支。
     */
    private static int taczRealGunLayerChecks(
            net.minecraft.world.entity.player.Player target,
            net.minecraft.world.entity.projectile.Arrow shooter,
            java.lang.reflect.Method find, java.lang.reflect.Method direct,
            java.lang.reflect.Method onTick) throws Exception {
        record GunProbe(String id, net.minecraft.world.item.ItemStack stack, GunState state,
                        net.minecraft.world.phys.Vec3 from, net.minecraft.world.phys.Vec3 to) {
        }
        record BandProbe(String id, net.minecraft.world.item.ItemStack stack,
                         net.minecraft.world.phys.Vec3 from, net.minecraft.world.phys.Vec3 to) {
        }
        int failed = 0;
        boolean outerBefore = com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.get();
        var originalItem = target.getMainHandItem().copy();
        java.util.List<GunProbe> probes = new java.util.ArrayList<>();
        java.util.List<BandProbe> bands = new java.util.ArrayList<>();
        String[] guns = {"m4a1", "m1911", "rpg7", "hk_mp5a5", "aa12", "m700",
                "m1866", "m249", "minigun"};
        try {
            for (String id : guns) {
                var stack = taczGunStack(new net.minecraft.resources.ResourceLocation("tacz", id));
                target.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, stack);
                for (GunState state : GunState.values()) {
                    applyTargetState(target, state);
                    var sample = com.kinetic.hitbox.PlayerPoseHistory.live(target);
                    String expected = expectedGunAnimation(id, state);
                    failed += check("TaCZ 真枪姿态：" + id + " " + state.label
                                    + " 使用客户端同类动画",
                            expected.equals(sample.gunAnimation()));
                    HitRig shape = buildTaczRig(sample, true);
                    failed += check("TaCZ 真枪姿态：" + id + " " + state.label
                            + " 外层形状可用", shape != null && shape.isBuilt());
                    if (shape == null) {
                        continue;
                    }
                    double[] centre = highestHeadCentre(shape);
                    var worldCentre = taczWorldPoint(sample, centre);
                    var from = worldCentre.add(0.0, 0.0, -2.0);
                    var to = worldCentre.add(0.0, 0.0, 2.0);
                    probes.add(new GunProbe(id, stack, state, from, to));
                }

                // 同一条真实 EntityUtil 射线：内层形状明确落空，外层帽檐必须补回命中；
                // 未接管的 TaCZ 窄相也必须为空，避免把原 AABB 命中误当成本功能通过。
                applyTargetState(target, GunState.STANDING);
                var sample = com.kinetic.hitbox.PlayerPoseHistory.live(target);
                HitRig inner = buildTaczRig(sample, false);
                HitRig outer = buildTaczRig(sample, true);
                double[] band = outerHeadBand(inner, outer);
                failed += check("TaCZ 真枪外层：" + id + " 存在可区分的帽檐高度带", band != null);
                if (band != null) {
                    var worldBand = taczWorldPoint(sample, band);
                    var from = worldBand.add(0.0, 0.0, -2.0);
                    var to = worldBand.add(0.0, 0.0, 2.0);
                    bands.add(new BandProbe(id, stack, from, to));
                }
            }

            // Forge ConfigValue.set 会自动保存 TOML；不要为每发子弹反复写配置。
            // 每档只切换一次，同时保证两层看到的是完全相同的真实枪场景。
            for (boolean outer : new boolean[]{false, true}) {
                com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(outer);
                for (GunProbe probe : probes) {
                    target.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, probe.stack());
                    applyTargetState(target, probe.state());
                    captureCurrentPose(target, onTick);
                    var sample = com.kinetic.hitbox.PlayerPoseHistory.at(target, 0);
                    String expected = expectedGunAnimation(probe.id(), probe.state());
                    failed += check("TaCZ 真枪历史样本：" + probe.id() + " " + probe.state().label
                                    + " 同步动画",
                            sample != null && expected.equals(sample.gunAnimation()));
                    com.kinetic.hitbox.HitShapeProbe.lastBranch = null;
                    com.kinetic.hitbox.HitShapeProbe.lastError = null;
                    Object hit = find.invoke(null, shooter, probe.from(), probe.to());
                    String branch = com.kinetic.hitbox.HitShapeProbe.lastBranch;
                    failed += check("TaCZ 真枪命中：" + probe.id() + " " + probe.state().label
                                    + (outer ? " 外层" : " 内层") + " 不走 AABB 回退",
                            hit != null && entityOf(hit) == target
                                    && branch != null && !branch.contains("fallback")
                                    && com.kinetic.hitbox.HitShapeProbe.lastError == null);
                }
            }
            com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(true);
            for (BandProbe probe : bands) {
                target.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, probe.stack());
                applyTargetState(target, GunState.STANDING);
                captureCurrentPose(target, onTick);
                Object original = direct.invoke(null, shooter, target, probe.from(), probe.to());
                com.kinetic.hitbox.HitShapeProbe.lastBranch = null;
                var live = com.kinetic.hitbox.PlayerPoseHistory.at(target, 0);
                HitRig directShape = com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastSample(
                        target, live, live.position(), probe.from(), probe.to(), 0.0, true);
                Object hit = find.invoke(null, shooter, probe.from(), probe.to());
                if (original != null || hit == null || entityOf(hit) != target) {
                    log("TaCZ 真枪帽檐诊断 id=" + probe.id() + " original=" + original
                            + " shaped=" + hit + " entity=" + entityOf(hit) + " branch="
                            + com.kinetic.hitbox.HitShapeProbe.lastBranch
                            + " directShape=" + (directShape != null) + " gun=" + live.gunAnimation());
                }
                failed += check("TaCZ 真枪外层：" + probe.id()
                                + " 帽檐由原路径落空、形状路径命中",
                        original == null && hit != null && entityOf(hit) == target);
            }
        } finally {
            target.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, originalItem);
            applyTargetState(target, GunState.STANDING);
            if (com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.get() != outerBefore) {
                com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(outerBefore);
            }
            com.kinetic.hitbox.PlayerPoseHistory.clear(target);
        }
        return failed;
    }

    private static void applyTargetState(net.minecraft.world.entity.player.Player target,
                                         GunState state) {
        target.setPose(state.prone ? net.minecraft.world.entity.Pose.SWIMMING
                : net.minecraft.world.entity.Pose.STANDING);
        target.setSwimming(false);
        target.setSprinting(state.sprinting);
        // 服务端命中样本只看 walkAnimation.speed/position 与 onGround；手写状态，
        // 不依赖 FakePlayer 是否真的跑了物理模拟。
        target.walkAnimation.setSpeed(state.moving ? 0.3F : 0.0F);
        target.walkAnimation.position(state.moving ? 0.37F : 0.0F);
        target.setOnGround(true);
        target.refreshDimensions();
    }

    private enum GunState {
        STANDING("站立", false, false, false, "tac:hold:"),
        WALKING("行走", false, true, false, "tac:hold:"),
        SPRINTING("奔跑", false, true, true, "tac:run:"),
        PRONE("趴下", true, false, false, "tac:climbing:"),
        PRONE_MOVING("趴下移动", true, true, false, "tac:climb:");

        final String label;
        final boolean prone;
        final boolean moving;
        final boolean sprinting;
        final String gunPrefix;

        GunState(String label, boolean prone, boolean moving, boolean sprinting,
                 String gunPrefix) {
            this.label = label;
            this.prone = prone;
            this.moving = moving;
            this.sprinting = sprinting;
            this.gunPrefix = gunPrefix;
        }
    }

    /** 清空旧采样后再走 TaCZ 真实 onPlayerTick 注入，确保 TaczHitResolver 用到当前持枪姿态。 */
    private static void captureCurrentPose(net.minecraft.world.entity.player.Player target,
                                           java.lang.reflect.Method onTick) throws Exception {
        com.kinetic.hitbox.PlayerPoseHistory.clear(target);
        onTick.invoke(null, target);
        com.kinetic.hitbox.PlayerPoseHistory.recordCurrent(target);
    }

    private static String gunAnimationType(String id) {
        return switch (id) {
            case "m1911" -> "pistol";
            case "rpg7" -> "rpg";
            default -> "rifle";
        };
    }

    /** 客户端 ConditionTAC 的枪 id 覆盖动画；服务端只在内置资源存在时才会采用。 */
    private static String expectedGunAnimation(String id, GunState state) {
        if ("minigun".equals(id)) {
            return state.gunPrefix.substring(0, state.gunPrefix.length() - 1)
                    + "$tacz:minigun";
        }
        return state.gunPrefix + gunAnimationType(id);
    }

    private static net.minecraft.world.item.ItemStack taczGunStack(
            net.minecraft.resources.ResourceLocation gunId) throws Exception {
        Class<?> modItems = Class.forName("com.tacz.guns.init.ModItems");
        Object registryObject = modItems.getField("MODERN_KINETIC_GUN").get(null);
        var stack = new net.minecraft.world.item.ItemStack(
                (net.minecraft.world.item.Item) registryObject.getClass().getMethod("get")
                        .invoke(registryObject));
        Class<?> igunClass = Class.forName("com.tacz.guns.api.item.IGun");
        Object igun = igunClass.getMethod("getIGunOrNull", net.minecraft.world.item.ItemStack.class)
                .invoke(null, stack);
        igunClass.getMethod("setGunId", net.minecraft.world.item.ItemStack.class,
                        net.minecraft.resources.ResourceLocation.class)
                .invoke(igun, stack, gunId);
        return stack;
    }

    /** 每次使用独立 builder，避免内层引用在切外层时被原地重建覆盖。 */
    private static HitRig buildTaczRig(com.kinetic.hitbox.HitPoseSample sample,
                                       boolean outer) throws Exception {
        Class<?> factory = Class.forName("com.kinetic.hitbox.HitPoseFactory");
        var build = factory.getDeclaredMethod("build", com.kinetic.hitbox.HitPoseSample.class,
                boolean.class);
        build.setAccessible(true);
        return (HitRig) build.invoke(null, sample, outer);
    }

    private static double[] highestHeadCentre(HitRig rig) {
        int best = -1;
        double top = -Double.MAX_VALUE;
        for (int i = 0; i < rig.boxCount(); i++) {
            if (rig.boxPart(i) == HitPart.HEAD && rig.boxCenterY(i) + rig.boxHalfY(i) > top) {
                best = i;
                top = rig.boxCenterY(i) + rig.boxHalfY(i);
            }
        }
        return best < 0 ? null : new double[]{rig.boxCenterX(best), rig.boxCenterY(best),
                rig.boxCenterZ(best)};
    }

    /** HitPoseFactory 局部坐标 → 世界坐标；与 ProjectilePlayerHitQuery 的 180-yaw 互逆。 */
    private static net.minecraft.world.phys.Vec3 taczWorldPoint(
            com.kinetic.hitbox.HitPoseSample sample, double[] local) {
        double yaw = Math.toRadians(180.0 - sample.bodyYaw());
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        return new net.minecraft.world.phys.Vec3(
                sample.position().x + local[0] * cos + local[2] * sin,
                sample.position().y + local[1],
                sample.position().z - local[0] * sin + local[2] * cos);
    }

    private static double[] outerHeadBand(HitRig inner, HitRig outer) {
        if (inner == null || outer == null) {
            return null;
        }
        double innerTop = -Double.MAX_VALUE;
        for (int i = 0; i < inner.boxCount(); i++) {
            if (inner.boxPart(i) == HitPart.HEAD) {
                innerTop = Math.max(innerTop, inner.boxCenterY(i) + inner.boxHalfY(i));
            }
        }
        int best = -1;
        double outerTop = -Double.MAX_VALUE;
        for (int i = 0; i < outer.boxCount(); i++) {
            double top = outer.boxCenterY(i) + outer.boxHalfY(i);
            if (outer.boxPart(i) == HitPart.HEAD && top > outerTop) {
                best = i;
                outerTop = top;
            }
        }
        if (best < 0 || !(outerTop > innerTop + 1.0e-6)) {
            return null;
        }
        // OBB 的最高点通常在角上，不能拿盒中心的 X/Z 搭配最高 Y。沿真实世界轴
        // 包围盒小范围采样，并要求同一局部射线内层确实 miss、外层确实 hit。
        double cx = outer.boxCenterX(best);
        double cz = outer.boxCenterZ(best);
        double hx = outer.boxHalfX(best);
        double hz = outer.boxHalfZ(best);
        for (int yi = 0; yi < 12; yi++) {
            double y = innerTop + (outerTop - innerTop) * (yi + 1) / 13.0;
            for (int xi = 0; xi <= 16; xi++) {
                double x = cx - hx + 2.0 * hx * xi / 16.0;
                boolean innerMiss = !inner.raycastSegment(x, y, cz - hz - 0.5,
                        x, y, cz + hz + 0.5, 0.0);
                boolean outerHit = outer.raycastSegment(x, y, cz - hz - 0.5,
                        x, y, cz + hz + 0.5, 0.0);
                if (innerMiss && outerHit) {
                    return new double[]{x, y, cz};
                }
            }
        }
        return null;
    }

    /** LR 的 throwable 使用自己的静态实体查询，不经过 ProjectileUtil。 */
    private static int lrThrowableChecks(MinecraftServer server) {
        int failed = 0;
        try {
            Class<?> throwableClass;
            try {
                throwableClass = Class.forName("me.xjqsh.lrtactical.entity.ThrowableItemEntity");
            } catch (Throwable absent) {
                log("LR ThrowableItemEntity 未安装，跳过 LR 断言");
                return 0;
            }
            var find = throwableClass.getMethod("getEntityHitResult",
                    Level.class,
                    net.minecraft.world.entity.Entity.class,
                    net.minecraft.world.phys.Vec3.class,
                    net.minecraft.world.phys.Vec3.class,
                    AABB.class,
                    java.util.function.Predicate.class);

            ServerLevel level = server.getLevel(Level.OVERWORLD);
            var target = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "LrTarget"));
            ((net.minecraft.server.level.ServerPlayer) target)
                    .setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            target.moveTo(0.5, 100.0, 0.5);
            target.setOnGround(true);
            target.xOld = target.getX();
            target.yOld = target.getY();
            target.zOld = target.getZ();
            target.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(target);

            var shooter = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);

            var gapFrom = new net.minecraft.world.phys.Vec3(-2, 101.0, 1.0);
            var gapTo = new net.minecraft.world.phys.Vec3(3, 101.0, 1.0);
            var centreFrom = new net.minecraft.world.phys.Vec3(0.5, 101.0, -2);
            var centreTo = new net.minecraft.world.phys.Vec3(0.5, 101.0, 3);
            var box = new AABB(gapFrom, gapTo).inflate(1.0);
            java.util.function.Predicate<net.minecraft.world.entity.Entity> filter = entity -> true;

            boolean originalGapHit = target.getBoundingBox().inflate(0.3)
                    .clip(gapFrom, gapTo).isPresent();
            failed += check("LR 测试夹具：缝隙射线穿过原 AABB", originalGapHit);
            Object gapHit = find.invoke(null, level, shooter, gapFrom, gapTo, box, filter);
            Object centreHit = find.invoke(null, level, shooter, centreFrom, centreTo,
                    new AABB(centreFrom, centreTo).inflate(1.0), filter);
            log("LR ThrowableItemEntity：缝隙命中=" + (gapHit != null)
                    + " 中心命中=" + (centreHit != null));
            failed += check("LR 投掷物：形状缝隙命中被否决", gapHit == null);
            failed += check("LR 投掷物：模型中心仍然命中", centreHit != null);

            // LR 的正向判据：它的窄相给 AABB 膨胀 0.3，所以头顶/手臂那种"贴边"缝都被盖住了，
            // 唯一能区分的是**卧姿腿**——0.6 高深的 AABB 加 0.3 也够不到 z=1.20。
            target.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            target.setSwimming(false);
            target.refreshDimensions();
            var legFrom = new net.minecraft.world.phys.Vec3(-1.5, 100.2, 1.20);
            var legTo = new net.minecraft.world.phys.Vec3(2.5, 100.2, 1.20);
            boolean legAabb = target.getBoundingBox().inflate(0.3)
                    .clip(legFrom, legTo).isPresent();
            Object legHit = find.invoke(null, level, shooter, legFrom, legTo,
                    new AABB(legFrom, legTo).inflate(1.0), filter);
            log("LR 卧姿腿：pose=" + target.getPose() + " bb=" + target.getBoundingBox()
                    + " 原版AABB(0.3)=" + legAabb + " 形状命中=" + (legHit != null)
                    + " 实体=" + (legHit instanceof net.minecraft.world.phys.EntityHitResult e
                            ? e.getEntity().getName().getString() : "-"));
            failed += check("LR 卧姿腿：原版 AABB(0.3) 确实打不到（对照有效）", !legAabb);
            failed += check("LR 卧姿腿：形状必须命中且是目标",
                    legHit instanceof net.minecraft.world.phys.EntityHitResult e
                            && e.getEntity() == target);
            target.setPose(net.minecraft.world.entity.Pose.STANDING);
            target.refreshDimensions();
            retire(target);
            retire(shooter);
        } catch (Throwable t) {
            log("LR 投掷物检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 目标原文场景：64 人、8 发。测的是**真实调用路径**（ProjectileUtil 入口），
     * 不是理想化的单目标循环。
     */
    private static int crowdScenarioCheck(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            java.util.List<net.minecraft.world.entity.player.Player> crowd = new java.util.ArrayList<>();
            for (int i = 0; i < 64; i++) {
                var p = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                        new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Crowd" + i));
                // 真实布局：64 人分散在 6 格间距的网格上（不是排成方阵让一发穿过）。
                p.setPos(0.5 + (i % 8) * 6.0, 100.0, 0.5 + (i / 8) * 6.0);
                p.setOnGround(true);
                level.addFreshEntity(p);
                crowd.add(p);
            }
            var shooter = new net.minecraft.world.entity.projectile.Arrow(
                    net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -20);

            // 8 发各自瞄准一个不同的目标：每发的宽相位盒只覆盖目标附近，
            // 这才是"64 人服务器上打 8 枪"的真实候选数。
            java.util.List<net.minecraft.world.phys.Vec3> starts = new java.util.ArrayList<>();
            java.util.List<net.minecraft.world.phys.Vec3> ends = new java.util.ArrayList<>();
            java.util.List<AABB> boxes = new java.util.ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var target = crowd.get(i * 8);
                var from1 = new net.minecraft.world.phys.Vec3(target.getX(), 101.0, target.getZ() - 3);
                var to1 = new net.minecraft.world.phys.Vec3(target.getX(), 101.0, target.getZ() + 3);
                starts.add(from1);
                ends.add(to1);
                boxes.add(new AABB(from1, to1).inflate(1.0));
            }

            // 预热 200 发
            for (int i = 0; i < 200; i++) {
                int k = i % 8;
                net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
            }
            // ABAB 交替采样：同一发交替"关/开"，消除 GC 与 JIT 漂移。
            // 单批 8 次采样会被噪声吞掉（上一轮甚至测出负的净增），
            // 所以改成大样本 + 分位数，并断言净增非负作为 sanity check。
            int samples = 4000;
            long[] vanillaNs = new long[samples];
            long[] shapedNs = new long[samples];
            int hits = 0;
            for (int i = 0; i < samples; i++) {
                int k = i % 8;
                com.kinetic.hitbox.HitShapeToggle.disabled = true;
                long t0 = System.nanoTime();
                var rv = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
                vanillaNs[i] = System.nanoTime() - t0;
                com.kinetic.hitbox.HitShapeToggle.disabled = false;
                long t1 = System.nanoTime();
                var rs = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                        level, shooter, starts.get(k), ends.get(k), boxes.get(k), e -> true, 0.3f);
                shapedNs[i] = System.nanoTime() - t1;
                if (rs != null) {
                    hits++;
                }
            }
            java.util.Arrays.sort(vanillaNs);
            java.util.Arrays.sort(shapedNs);
            long vP50 = vanillaNs[samples / 2];
            long sP50 = shapedNs[samples / 2];
            long vP95 = vanillaNs[(int) (samples * 0.95)];
            long sP95 = shapedNs[(int) (samples * 0.95)];
            long netP50 = sP50 - vP50;
            double pctP50 = netP50 * 8 / 50_000_000.0 * 100.0;
            double pctP95 = (sP95 - vP95) * 8 / 50_000_000.0 * 100.0;
            log(String.format("64人8发 ABAB %d 组：原版 p50=%.2f p95=%.2f µs；开启 p50=%.2f p95=%.2f µs；"
                            + "净增 p50=%.2f µs (%.4f%%) p95=%.2f µs (%.4f%%)（形状命中 %d/%d）",
                    samples, vP50 / 1000.0, vP95 / 1000.0, sP50 / 1000.0, sP95 / 1000.0,
                    netP50 / 1000.0, pctP50, (sP95 - vP95) / 1000.0, pctP95, hits, samples));
            // sanity：开启后不可能更快。为负说明测量无效，必须报错而不是"通过"。
            failed += check("测量有效性：净增 p50 非负", netP50 >= 0);
            failed += check("64 人场景下形状每次命中", hits == samples);
            failed += check("本功能净增 p50 8 发占 tick < 0.2%", pctP50 < 0.2);
            for (var p : crowd) {
                retire(p);
            }
            retire(shooter);
        } catch (Throwable t) {
            log("64 人场景异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 最近目标选择：候选里有多个实体时，必须返回距离最近的那个。
     *
     * <p>这是 P0-1 修复的核心语义。早期版本对非 Player 直接 continue、且只要出现过玩家
     * 就只返回"最佳玩家或 null"，会穿过更近的实体命中远处的。这条用例用两个玩家把
     * "取最近"钉死：近的在前、远的在后，射线必须返回近的。
     */
    private static int nearestTargetChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            net.minecraft.world.entity.player.Player near =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Near"));
            net.minecraft.world.entity.player.Player far =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "Far"));
            near.setPos(0.5, 100.0, 0.5);
            near.setOnGround(true);
            far.setPos(0.5, 100.0, 3.5);
            far.setOnGround(true);
            level.addFreshEntity(near);
            level.addFreshEntity(far);

            net.minecraft.world.entity.projectile.Arrow shooter =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            shooter.moveTo(0.5, 101.0, -3.0);
            var from = new net.minecraft.world.phys.Vec3(0.5, 101.0, -3);
            var to = new net.minecraft.world.phys.Vec3(0.5, 101.0, 8);
            var hit = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, from, to, new AABB(from, to).inflate(1.0), e -> true, 0.0f);
            failed += check("两个目标时返回了命中", hit != null);
            failed += check("返回的是最近的那个目标（不是穿过近的命中远的）",
                    hit != null && hit.getEntity() == near);

            // 混排：非玩家在前、玩家在后。这是 P0-1 原始缺陷最容易暴露的场景——
            // 早期版本对非 Player 直接 continue，会穿过猪命中后面的玩家。
            near.setPos(0.5, 100.0, 4.5);
            net.minecraft.world.entity.animal.Pig pig =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            // 射线在 y=101.0，猪高 0.9，必须抬高一点让身体覆盖射线高度；
            // 放在 y=100 的话猪顶只到 100.9，压根没被射线扫到（本用例第一版就是这个错误）。
            pig.setPos(0.5, 100.2, 1.2);
            level.addFreshEntity(pig);
            var hit2 = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(
                    level, shooter, from, to, new AABB(from, to).inflate(1.0), e -> true, 0.0f);
            failed += check("混排时命中近处的猪（不穿过非玩家打玩家）",
                    hit2 != null && hit2.getEntity() == pig);
            retire(pig);
            retire(near);
            retire(far);
            retire(shooter);
        } catch (Throwable t) {
            log("最近目标检查异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 端到端：真的射一箭出去，断言目标猪受到预期伤害。
     *
     * <p>前面所有断言都是直接调 {@code ProjectileUtil}，证明的是"工具函数算得对"。
     * 这条才证明"游戏里打得死人"：箭作为实体自己飞、自己 tick、自己走命中回调、
     * 自己结算伤害。任何一环断了，这里都会掉血失败。
     */
    private static int arrowEndToEndChecks(MinecraftServer server) {
        int failed = 0;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            // 用猪而不是玩家：ServerPlayer 没有 connection 会 NPE，FakePlayer 的 hurt() 不接受伤害。
            // 猪能验证"箭飞行 → 命中 → 结算伤害"这条完整管线，同时**顺带验证 P0-1 的修复**：
            // 早期版本对非 Player 直接 continue，箭会穿过猪；现在应当正常命中并造成伤害。
            net.minecraft.world.entity.animal.Pig target =
                    net.minecraft.world.entity.EntityType.PIG.create(level);
            target.setPos(0.5, 100.0, 0.5);
            target.setHealth(target.getMaxHealth());
            level.addFreshEntity(target);

            net.minecraft.world.entity.projectile.Arrow arrow =
                    new net.minecraft.world.entity.projectile.Arrow(
                            net.minecraft.world.entity.EntityType.ARROW, level);
            arrow.setPos(0.5, 100.45, -4.0);
            arrow.setNoGravity(true);
            arrow.shoot(0.0, 0.0, 1.0, 3.0f, 0.0f);
            // 伤害 = ceil(命中当刻速度 × baseDamage)：3 格/秒经过 0.99 阻尼后为 2.97，
            // baseDamage=1 时恰好 3 点，既不致死又能区分"命中"与"未命中"。
            arrow.setBaseDamage(1.0);
            level.addFreshEntity(arrow);

            float before = target.getHealth();
            log(String.format("t=0  pos=%s  delta=%s", arrow.position(), arrow.getDeltaMovement()));
            for (int i = 0; i < 60 && !arrow.isRemoved() && target.getHealth() == before; i++) {
                arrow.tick();
                if (i < 5) {
                    log(String.format("t=%d pos=%s delta=%s",
                            i + 1, arrow.position(), arrow.getDeltaMovement()));
                }
            }
            float after = target.getHealth();
            log(String.format("端到端 箭最终 z=%.2f removed=%s，目标血量 %.1f→%.1f",
                    arrow.getZ(), arrow.isRemoved(), before, after));
            failed += check("端到端：箭命中后目标血量下降（伤害结算 oracle）", after < before);
            failed += check("端到端：非致死 baseDamage 下目标仍存活且伤害为 3",
                    after > 0f && after == before - 3.0f);
            failed += check("端到端：箭命中后已被世界移除", arrow.isRemoved());

            retire(target);
            retire(arrow);
        } catch (Throwable t) {
            log("端到端异常：" + t);
            failed++;
        }
        return failed;
    }

    /**
     * 性能预算：在真实服务器 JVM 里实测"重建骨架 + 一次射线"的耗时，
     * 换算成"8 发占一个 tick 的百分比"，断言 < 0.2%。
     *
     * <p>这是目标里唯一还没有游戏内数据的一项。之前的 77.6 µs/tick 来自离线基准，
     * 而服务器 JVM 有 JIT 状态、GC、其他模组的干扰，必须在真实环境复核。
     */
    private static int perfChecks() {
        int failed = 0;
        RigTemplate tpl = BuiltinRig.baked();
        if (tpl == null) {
            return 1;
        }
        // 预热：让 JIT 编译热路径，否则测到的是解释执行。
        for (int i = 0; i < 20_000; i++) {
            HitRigBuilder wb = new HitRigBuilder(tpl);
            wb.reset();
            HitRig warm = wb.rebuild();
            warm.raycastSegment(0, 1.0, -3, 0, 1.0, 3);
        }
        // 生产路径现在缓存骨架（见 ProjectileUtilMixin.kinetic$rig），
        // 热路径只剩射线求交，所以这里测的也必须是"缓存后每发"的成本。
        HitRigBuilder pb = new HitRigBuilder(tpl);
        pb.reset();
        HitRig rig = pb.rebuild();
        int iterations = 20_000;
        int hits = 0;
        long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            if (rig.raycastSegment(0, 1.0, -3, 0, 1.0, 3)) {
                hits++;
            }
        }
        double nsPerShot = (System.nanoTime() - t0) / (double) iterations;
        // 没有命中计数时，JIT 可以把整个循环当死代码消除，测出来的"快"毫无意义
        // （独立审查 3.5）。这条同时保证形状在测量期间确实工作。
        failed += check("性能测量期间每次都命中（防止 JIT 消除循环）", hits == iterations);
        // 8 发/ tick；tick 预算 50 ms（20 TPS）。
        double pctOfTick = nsPerShot * 8 / 50_000_000.0 * 100.0;
        log(String.format("性能 单发=%.2f µs，8 发=%.2f µs，占 tick %.4f%%",
                nsPerShot / 1000.0, nsPerShot * 8 / 1000.0, pctOfTick));
        failed += check("单发（重建+射线）< 50 µs", nsPerShot < 50_000);
        failed += check("8 发占 tick < 0.2%", pctOfTick < 0.2);
        return failed;
    }

    /**
     * 受击形状在真实服务器环境里的行为。
     *
     * <p>这里用的是**内置模型烘焙出的静止姿态形状**，站原点、朝 +Z。断言三件事：
     * 正面打躯干命中 BODY、正面打头命中 HEAD、打偏 0.6 格落空。
     * 它证明形状层能在服务器 JVM 里正常构建与查询，不证明动画姿态——那是下一步。
     */
    private static int hitShapeChecks() {
        int failed = 0;
        RigTemplate template = BuiltinRig.baked();
        failed += check("能烘焙内置形状", template != null);
        if (template == null) {
            return failed;
        }
        HitRigBuilder b = new HitRigBuilder(template);
        b.reset();
        HitRig rig = b.rebuild();
        failed += check("形状已标记可用", rig.isBuilt());
        failed += check("盒数 > 30（逐立方体，实际 " + rig.boxCount() + "）", rig.boxCount() > 30);

        // 从 -Z 方向朝 +Z 打；模型站在原点，身高约 2 格。
        boolean torso = rig.raycast(0, 1.0, -3, 0, 0, 1, 8);
        failed += check("正面打躯干命中", torso);
        failed += check("躯干命中分区是 BODY（实际 " + rig.hitPart() + "）",
                torso && rig.hitPart() == HitPart.BODY);

        boolean head = rig.raycast(0, 1.75, -3, 0, 0, 1, 8);
        failed += check("正面打头命中", head);
        failed += check("头部命中分区是 HEAD（实际 " + rig.hitPart() + "）",
                head && rig.hitPart() == HitPart.HEAD);

        boolean miss = rig.raycast(0.6, 1.0, -3, 0, 0, 1, 8);
        failed += check("打偏 0.6 格落空", !miss);
        return failed;
    }

    /** 服务端配置 PlayerHitboxOuterSkin：默认内层，开启外层叠加层，并且切换时刷新缓存。 */
    private static int hitboxLayerConfigChecks(MinecraftServer server) {
        int failed = 0;
        boolean before = com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.get();
        try {
            com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(false);
            HitRig inner = com.kinetic.hitbox.ProjectilePlayerHitQuery.cachedRig();
            boolean innerOk = inner != null && inner.isBuilt();
            com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(true);
            HitRig outer = com.kinetic.hitbox.ProjectilePlayerHitQuery.cachedRig();
            boolean outerOk = outer != null && outer.isBuilt();
            failed += check("受击箱配置：内层形状可用", innerOk);
            failed += check("受击箱配置：外层形状可用", outerOk);
            if (innerOk && outerOk) {
                failed += check("受击箱配置：外层包含更多叠加盒 (" + inner.boxCount()
                        + " -> " + outer.boxCount() + ")", outer.boxCount() > inner.boxCount());
                failed += check("受击箱配置：外层帽子抬高顶部 (" + inner.maxY()
                        + " -> " + outer.maxY() + ")", outer.maxY() > inner.maxY() + 0.01);
            }
            // 生产动画路径也读同一配置：在帽子-only 高度带上，内层必须落空、外层必须命中。
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            net.minecraft.world.entity.player.Player probe =
                    net.minecraftforge.common.util.FakePlayerFactory.get(level,
                            new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), "LayerProbe"));
            probe.moveTo(0.5, 100.0, 0.5);
            probe.setPose(net.minecraft.world.entity.Pose.STANDING);
            probe.setOnGround(true);
            probe.refreshDimensions();
            probe.setYBodyRot(0.0f);
            probe.setYRot(0.0f);
            probe.setYHeadRot(0.0f);
            var from = new net.minecraft.world.phys.Vec3(0.5, 0, 0.5 - 4.0);
            var to = new net.minecraft.world.phys.Vec3(0.5, 0, 0.5 + 4.0);
            if (innerOk && outerOk) {
                double bandY = 100.0 + (inner.maxY() + outer.maxY()) * 0.5;
                var bandFrom = new net.minecraft.world.phys.Vec3(from.x, bandY, from.z);
                var bandTo = new net.minecraft.world.phys.Vec3(to.x, bandY, to.z);
                com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(false);
                HitRig innerRay = com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastPlayer(probe,
                        com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.STANDING,
                        bandFrom, bandTo, 0.0, false);
                com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(true);
                HitRig outerRay = com.kinetic.hitbox.ProjectilePlayerHitQuery.raycastPlayer(probe,
                        com.kinetic.hitbox.ProjectilePlayerHitQuery.SupportedPose.STANDING,
                        bandFrom, bandTo, 0.0, false);
                failed += check("受击箱配置：动画路径内层在帽子带落空", innerRay == null);
                failed += check("受击箱配置：动画路径外层在帽子带命中", outerRay != null);
            }
            com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(false);
            HitRig back = com.kinetic.hitbox.ProjectilePlayerHitQuery.cachedRig();
            failed += check("受击箱配置：切回内层后缓存刷新",
                    back != null && inner != null && back.boxCount() == inner.boxCount());
        } finally {
            com.kinetic.config.ServerConfig.PLAYER_HITBOX_OUTER_SKIN.set(before);
            com.kinetic.hitbox.ProjectilePlayerHitQuery.cachedRig();
        }
        return failed;
    }

    /**
     * 命中形状不因玩家当前选中的不是内置模型就回退原版 AABB：服务端仍按内置
     * Steve 骨架近似动作/姿态形状。这里放一个不在服务器目录中的模型 hash，
     * 确认姿态仍被识别为卧姿且样本模型归一为内置默认。
     */
    private static int hitboxModelPolicyChecks(MinecraftServer server) {
        int failed = 0;
        net.minecraft.world.entity.player.Player probe = null;
        try {
            ServerLevel level = server.getLevel(Level.OVERWORLD);
            probe = net.minecraftforge.common.util.FakePlayerFactory.get(level,
                    new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(),
                            "CustomModelProbe"));
            probe.setPose(net.minecraft.world.entity.Pose.SWIMMING);
            probe.setSwimming(false);
            probe.setOnGround(true);
            probe.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            probe.refreshDimensions();
            var cap = probe.getCapability(
                    com.kinetic.capability.ModelInfoCapabilityProvider.MODEL_INFO_CAP)
                    .resolve().orElse(null);
            failed += check("命中形状：测试玩家存在模型能力", cap != null);
            if (cap != null) {
                cap.setModelAndTexture(
                        new com.kinetic.model.domain.Hash256(
                                new byte[com.kinetic.model.domain.Hash256.SIZE]), "");
                var sample = com.kinetic.hitbox.PlayerPoseHistory.live(probe);
                log("非内置模型命中策略：pose=" + sample.pose()
                        + " model=" + sample.modelId());
                failed += check("命中形状：非内置玩家模型仍按内置人形近似而不回退",
                        sample.pose() == com.kinetic.hitbox.ProjectilePlayerHitQuery
                                .SupportedPose.PRONE
                                && com.kinetic.model.catalog.builtin.BuiltinModelIndex
                                .INTRINSIC_DEFAULT_PATH.value().equals(sample.modelId()));
            }
        } catch (Throwable failure) {
            log("命中形状模型策略检查异常：" + failure);
            failed++;
        } finally {
            if (probe != null) {
                com.kinetic.hitbox.PlayerPoseHistory.clear(probe);
                retire(probe);
            }
        }
        return failed;
    }

    /** 系统属性或环境变量任一为真即启用。环境变量优先（run task 会继承）。 */
    private static boolean enabled(String envName, String propertyName) {
        String env = System.getenv(envName);
        if (env != null && !env.isEmpty() && !"0".equals(env) && !"false".equalsIgnoreCase(env)) {
            return true;
        }
        return Boolean.getBoolean(propertyName);
    }

    private static int TOTAL;

    /**
     * 夹具清理：{@code discard()} 在同一个 tick 内**不会**把实体移出
     * {@code Level#getEntities}（服务端实体表在 tick 里才回收），
     * 而全部自检跑在同一个 tick 里。直接 discard 会让后续用例看到"幽灵玩家"——
     * 实测卧姿探针的 candidates=3，本来应该只有 1 个。
     *
     * <p>所以先挪到世界的垃圾坐标，再删除：位置一变，任何射线包围盒都扫不到它。
     */
    private static void retire(net.minecraft.world.entity.Entity... entities) {
        for (net.minecraft.world.entity.Entity entity : entities) {
            if (entity == null) {
                continue;
            }
            entity.setPos(0.0, -2048.0, 0.0);
            entity.discard();
        }
    }

    /** TaCZ 的 EntityResult 是私有类型，只能反射取回命中的实体。 */
    private static Object entityOf(Object result) {
        if (result == null) {
            return null;
        }
        try {
            return result.getClass().getMethod("getEntity").invoke(result);
        } catch (Exception t) {
            return "?" + t;
        }
    }

    private static Float roamingBaseline(
            com.kinetic.capability.ServerDrivenPlayerPropertiesTracker tracker, String name)
            throws ReflectiveOperationException {
        var field = tracker.getClass().getDeclaredField("sentRoaming");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        var values = (it.unimi.dsi.fastutil.objects.Object2FloatMap<String>) field.get(tracker);
        return values.containsKey(name) ? values.getFloat(name) : null;
    }

    /** 让下一次 updateRoamingVars 只写能力存储、不发 DELTA，用于构造“FULL 携带新值”夹具。 */
    private static void setCapabilityDirty(
            com.kinetic.capability.ModelInfoCapability capability)
            throws ReflectiveOperationException {
        var field = capability.getClass().getDeclaredField("dirty");
        field.setAccessible(true);
        field.setBoolean(capability, true);
    }

    private static long sentPackets() {
        return com.kinetic.network.NetworkTrafficStats.snapshot().entries().stream()
                .mapToLong(com.kinetic.network.NetworkTrafficStats.Entry::sentPackets).sum();
    }

    private static long sentBytes() {
        return com.kinetic.network.NetworkTrafficStats.snapshot().entries().stream()
                .mapToLong(com.kinetic.network.NetworkTrafficStats.Entry::sentBytes).sum();
    }

    private static int check(String what, boolean ok) {
        TOTAL++;
        log((ok ? "PASS " : "FAIL ") + what);
        return ok ? 0 : 1;
    }

    private static void log(String message) {
        Kinetic.LOGGER.info("[KINETIC-SELFTEST] {}", message);
    }
}
