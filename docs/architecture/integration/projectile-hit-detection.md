# 投射物玩家命中形状

## 范围与入口

`ProjectileUtilMixin` 在 Minecraft `ProjectileUtil.getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)` 内包装每个候选实体的 `AABB.clip`。该入口不按投射物实体种类分支，因此经此入口查询的原版投射物，以及复用该入口的模组投射物，共用同一处理。包装只替换受支持玩家的窄相，不接管调用方候选循环，也允许同一方法上的其他模组注入继续工作。

这是直接实体命中路径，不是通用物理替换。候选收集以调用方传入的 sweep `box` 和 `filter` 为基础；为了让越出实体 AABB 的内置模型形状仍可命中，粗筛盒再膨胀 `MODEL_SEARCH_MARGIN=0.75` 格，盒外只保留正在探头的 GD656Peek 玩家或有受支持模型形状的玩家。非玩家候选以及姿态不支持的玩家候选仍对调用方已经膨胀的 AABB 执行原版 `clip`，且盒外候选收回原搜索盒；通过支持门禁的玩家才进入逐立方体形状窄相。形状查询异常时仅当前玩家候选退回其原 AABB clip，候选排序和方法其余流程继续由原调用方完成。

TaCZ 不使用 `ProjectileUtil`，而是有自己的 `EntityUtil.getHitResult` 路径；该可选适配与版本边界单独记录在 [TaCZ 命中架构](tacz-hit-detection.md)。LesRaisins Tactical `0.4.4` 也使用自己的投掷物实体查询，版本边界与验证见[LR 投掷物命中架构](lr-throwable-hit-detection.md)。其他绕过 `ProjectileUtil` 的模组投射物仍须逐条确认命中 API 并另行接入。

## 一次查询

```text
调用方 sweep box + filter
  → level.getEntities(shooter, box, filter)
  → 非玩家 / 不支持的玩家姿态：原版 inflated AABB clip
  → 支持的玩家姿态：按服务端状态求值内置人形动画几何
  → 世界线段转为玩家局部空间
  → HitRig bounds 早退，再做逐立方体求交
  → 命中交点变回世界坐标，并保留在 EntityHitResult
  → 其他候选按原调用方逻辑统一取最近
```

支持姿态现在包括五类，分类顺序与客户端主频道注册顺序一致：

- **站立**：`Pose.STANDING`、`onGround`、高度约 1.8；且不是乘客、冲刺游泳、激流旋转、睡眠/死亡、创造飞行。
- **蹲伏**：`Pose.CROUCHING`、`onGround`、高度约 1.5；渲染时由原版 `PlayerRenderer.getRenderOffset` 下移 `-0.125`，命中形状同步。
- **卧姿**：服务端 `Pose.SWIMMING`、非 `isSwimming` 且当前和最近 40 tick 都没有高速水平位移。后一条用来把 ParCool/其他滑铲的尾部与真正匍匐分开，宁回退 AABB 也不套错形状。
- **鞘翅**：`Pose.FALL_FLYING` 且 `isFallFlying`（创造飞行另有 `fly` 优先级，仍回退）。
- **爬梯**：`onClimbable`（梯子、藤蔓等）；慢速 `Pose.SWIMMING` 的爬行/攀爬仍在它之前，真实游泳和激流也在它之前。

其他姿态（空中/跳跃、真实游泳、创造飞行、激流三叉戟、骑乘、睡眠、死亡、`Pose.FALL_FLYING` 但无鞘翅标志、仅鞘翅标志但姿态不匹配、未知 `Pose`）明确判为不支持并沿用原版 AABB。内置骨架支持 `misc/2_steve` 与 `misc/1_alex`；玩家当前选中的是非内置模型时，命中形状仍按内置默认 Steve（`misc/2_steve`）近似，不因模型识别差异退回原版 AABB（模型 ID 来自玩家模型能力与服务器模型目录；这仅是命中形状近似，不改变模型渲染）。

姿态与枪械叠加由 `HitPoseFactory` 从内置 `main.animation.json` / `tac.animation.json` 服务端求值：

- 主频道：站立按移动/疾跑选 `idle`/`walk`/`run`；蹲伏选 `sneaking`/`sneak`；卧姿静止选 `climbing`，移动选 `climb`；鞘翅选循环 `elytra_fly`；爬梯按垂直速度符号选 `ladder_up`/`ladder_stillness`/`ladder_down`。鞘翅、爬梯和移动动画都按动画时钟推进，不再被 walk 速度门禁冻结。
- 时间轴：`PlayerHitPoseClock` 在每个服务端玩家 tick 的 **END LOWEST**（ParCool 等普通优先级 END 处理器之后）记录主频道状态起点，样本按 `(tickCount − start)/20` 秒求值，不再拿累计步幅 `walkAnimation.position()` 当动画相位。ParCool 爬行在 END 才写 `Pose.SWIMMING`，放在 LOWEST 可避免状态键被 tick 中途的站姿每 tick 重置、移动卧姿停在首帧。键包含卧姿移动、爬梯上/停/下和鞘翅；客户端 2 tick 过渡和网络延迟仍未复刻，详见下文限制。
- 鞘翅变量：`elytra_fly` 的 `kinetic.elytra_rot_z` 与 `second_order('鞘翅yaw'/'鞘翅pitch', ...)` 在服务端由 `PlayerElytraPoseTracker` 按服务端速度、蹲伏、头部/身体朝向重建；逐渲染帧一阶平滑与二阶弹簧在服务端 tick 上按 60 FPS/3 帧等效与 50ms 步长近似，随 `HitPoseSample` 与 TaCZ 历史样本保存。客户端 FPS、首帧弹簧初态和混合相位不能由服务端精确还原。
- 爬梯中根骨循环位移和四肢摆臂来自内置 `ladder_*` 动画；梯子 `FACING` 的相反方向会作为渲染朝向覆盖，动画变量仍用玩家 `bodyYaw`/`headYaw`，两者分别执行。
- 枪械：`TaczGunPoseProvider` 先按主枪械频道选 hold/aim/run/climb，再按 TaCZ 的同步状态叠加开火/换弹/近战一次性频道；一次性动画按 PLAY_ONCE 夹到末帧。此逻辑只在 TaCZ 存在时注册，公共命中层不依赖 TaCZ 类型。
- 头部：动画层结束后再按客户端 `CustomHumanoidEntity.codeAnimation` 的顺序，把实体 `headPitch`/`netHeadYaw` 加到 `Head` 的最终旋转上；此前只把它们喂给 Molang，导致不引用 `kinetic.head_yaw` 的动画头部不转。
- 可见原点：渲染链在姿态之后有 `translate(0, 0.01, 0)`；蹲伏的 `-0.125` 则在渲染前直接作用于世界 Y。GD656Peek 整体侧倾时只有 `+0.01` 位于侧倾矩阵内，两者不能合并成一个世界 Y 偏移。

朝向依据服务端 `yBodyRot`，转换使用渲染约定 `180 - renderYaw`；普通姿态 `renderYaw = bodyYaw`，爬梯时复刻 `GeoReplacedEntityRenderer.setupRotations`：若 `getLastClimbablePos()` 的方块有 `HorizontalDirectionalBlock.FACING`，`renderYaw = opposite.get2DDataValue() * 90`，否则保持 `bodyYaw`。GD656Peek 的侧倾矩阵仍用原 `bodyYaw`，动画的头部/身体变量也仍用 `bodyYaw`。`HitPoseFactory` 按玩家、样本 tick 与包含姿态/模型/枪动画/动画时间/头部的签名缓存几何。基础动画或基础资源求值失败时，该候选回退到它自己的原版膨胀 AABB；枪械主/覆盖动画是可选叠加层，缺失时只跳过该层并保留基础姿态。不再有“资源失败套旧静态 `2_steve` 形状”的回退，`ProneTransform` 只保留给诊断/旧测试，不进入生产回退。玩家受击箱默认只取内层皮肤基础立方体；服务端配置 `PlayerHitboxOuterSkin=true` 后在内层基础上并入 Hat / Jacket / 袖子 / 裤腿以及 `UpBody` 外套副本，作为尺寸扩展。内层盒始终保留，内层命中仍有效，不是只允许命中外层。两种层各自缓存烘焙模板，切换会使动画形状缓存按层重建；手部的 `inflate` 不是外层叠加层，仍属于内层。

玩家物理 AABB 不再作为逐骨骼形状的窄相粗筛。站姿模型头顶、匍匐模型头脚、鞘翅与爬梯模型都可超出该 AABB（鞘翅极端弹簧态最远约 1.4 格）；直接用它提前拒绝会把可见模型上的射线丢掉。形状自身的局部 bounds 已在 `HitRig.raycastSegment` 内先筛射线，再进入逐盒求交，因此远离形状的候选不必逐盒测试。`inflate` 仍传给形状求交，`HitRig` 按每个盒的半尺寸扩张，并沿用开区间入射点语义。形状入口另外先检查世界起点是否在**本条候选的原版 AABB** 内（通用 `ProjectileUtil` 用传入的 `inflatedBounds`，LR 用 `0.3` 膨胀盒，TaCZ 用 KINETIC 当前/历史姿态样本自己的 AABB）；起点在 AABB 内一律判空，避免从实体 AABB 缝隙出发的多 tick 射线反复命中。该守卫不改变 AABB 外的候选范围。粗筛额外 `0.75` 格只为支持模型形状的玩家保留越界候选，非玩家与不支持姿态仍按原盒。

玩家姿态不受支持时，该候选沿用原版 AABB 窄相并继续参与统一的最近目标比较。形状查询异常时，当前候选沿用已膨胀的原版 AABB clip。玩家形状命中点仍返回实际线段交点。非玩家命中与候选谓词继续采用原有职责。并发上，通用 mixin 的每查询状态与形状查询 scratch 已改为线程隔离，形状缓存容器线程安全；同一玩家同一侧的 builder/rig 仍按主线程串行复用，异步读取不受支持。

## GD656Peek 探头姿态

安装 GD656Peek `0.1.1` 时，服务端 `PeekServerRuntime` 的探头角度会让玩家整体侧倾；该状态由 `Gd656PeekCompat` 只读反射取得，缺失模组时不参与。候选收集以调用方 `getEntityHitResult` 的搜索盒为基础：`ProjectileUtilMixin` 在 `Level.getEntities` 调用点先按 GD 横向扩大 `1.5` 格，再统一加 `0.75` 格模型余量，随后把结果收回到原搜索盒。只有正在探头、且上半身会移出原 AABB 的玩家，或具有受支持模型形状的玩家获得额外候选机会；非玩家和不支持姿态的候选范围与顺序不变。窄相先把世界射线逆变换到未侧倾的玩家空间，再使用既有逐骨骼 `HitRig`；姿态不支持（骑乘、真实游泳、鞘翅、空中等）时对原版膨胀 AABB 做同一逆变换并保留原 AABB 判据。完整契约、客户端渲染兜底与限制见 [GD656Peek 探头姿态](gd656peek.md)。

## 验收证据

服务端 `ServerSelfTest.edgeGapChecks` 覆盖实体箱内但模型外的缝隙、`inflate`、正中命中、不同朝向、头顶超出物理 AABB、最近候选、蹲伏模型命中和 `PlayerHitPoseClock` 三 tick 推进。`proneChecks` 断言卧姿头端命中 `HEAD`、脚端命中 `BODY`，并独立确认目标确实进入候选集且射线不与物理 AABB 相交。`taczLatePoseChecks` 用真实事件顺序模拟 ParCool 在 END 普通优先级才设趴姿，验证 LOWEST 样本修正、移动卧姿动画时间推进以及 TaCZ 历史路径在 AABB 外脚尖命中。`crowdScenarioCheck` 在 64 个目标、8 条射线下测量实际 `ProjectileUtil` 调用路径。`edgeGapChecks` 还验证鞘翅与爬梯模型在 vanilla AABB 外命中、梯子 `FACING` 覆盖 `renderYaw` 而保留 `bodyYaw`；`HitPoseFactoryTest` / `ProjectilePlayerHitQueryTest` / `PlayerElytraPoseTrackerTest` 覆盖站姿/蹲伏/卧姿/鞘翅/爬梯、头部最终旋转、胸段侧弯、四向身体朝向、移动卧姿、鞘翅翼角/弹簧/循环时间、爬梯三态/循环、renderYaw 与 bodyYaw 分离、守卫盒、渲染偏移、内层/外层皮肤边界切换、可选枪械层缺失时基础姿态仍可用、PLAY_ONCE 夹帧以及 TaCZ 枪械频道选择；服务器自检另覆盖非内置模型近似，以及 KINETIC 自己的姿态历史在死亡时清空、重生/Clone 后从空历史重建并在 ping=1 时用当前卧姿命中。本轮（2027-01-01）无 TaCZ 专用服务器自检为 `TOTAL=100 FAIL=0`，TaCZ 专用自检为 `TOTAL=448 FAIL=0`，定向 hitbox 单元测试通过（未复跑布娃娃等无关测试）。几何和变换细节见[玩家受击箱实验计划](../../future/hit-shape.md)，当前运行结果见[支持状态](../../status/support-and-verification.md)。

## 装死（PLAY_DEAD）

装死玩家仍 `isAlive()`，由服务端 `PlayDeadCapability` 阶段（`RAGDOLL`/`RECOVERING`）分类为 `PLAY_DEAD`。命中形状不再由动画求值，而是 `PlayDeadService` 广播的 15 个服务端 Jolt 刚体直接写出的 OBB（`RagdollHitRig`；头刚体 HEAD，其余 BODY）。实时查询、TaCZ 延迟历史、LR 与通用 `ProjectileUtil` 共用同一查询层；静止后 `rigAt` 保留最后一份权威快照，不回退 AABB。GD656Peek 侧倾在装死期间被忽略，TaCZ 枪械动画不叠加；模型范围仍只有内置 Steve/Alex。候选搜索 `MODEL_SEARCH_MARGIN` 从 0.75 提升到 1.5 格以覆盖躺姿越界。产品边界见[play-dead 决策](../../product-decisions/decisions/play-dead.md)。
