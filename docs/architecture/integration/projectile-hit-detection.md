# 投射物玩家命中形状

## 范围与入口

`ProjectileUtilMixin` 在 Minecraft `ProjectileUtil.getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)` 内包装每个候选实体的 `AABB.clip`。该入口不按投射物实体种类分支，因此经此入口查询的原版投射物，以及复用该入口的模组投射物，共用同一处理。包装只替换受支持玩家的窄相，不接管调用方候选循环，也允许同一方法上的其他模组注入继续工作。

这是直接实体命中路径，不是通用物理替换。候选收集仍由调用方传入的 sweep `box` 和 `filter` 决定。非玩家候选、姿态不支持的玩家候选以及非内置玩家模型候选仍对调用方已经膨胀的 AABB 执行原版 `clip`；通过支持门禁的玩家才进入逐立方体形状窄相。形状查询异常时仅当前玩家候选退回其原 AABB clip，候选排序和方法其余流程继续由原调用方完成。

TaCZ 不使用 `ProjectileUtil`，而是有自己的 `EntityUtil.getHitResult` 路径；该可选适配与版本边界单独记录在 [TaCZ 命中架构](tacz-hit-detection.md)。LesRaisins Tactical `0.4.4` 也使用自己的投掷物实体查询，版本边界与验证见[LR 投掷物命中架构](lr-throwable-hit-detection.md)。其他绕过 `ProjectileUtil` 的模组投射物仍须逐条确认命中 API 并另行接入。

## 一次查询

```text
调用方 sweep box + filter
  → level.getEntities(shooter, box, filter)
  → 非玩家 / 不支持的玩家姿态或模型：原版 inflated AABB clip
  → 支持的玩家姿态：按服务端模型与状态求值内置动画几何
  → 世界线段转为玩家局部空间
  → HitRig bounds 早退，再做逐立方体求交
  → 命中交点变回世界坐标，并保留在 EntityHitResult
  → 其他候选按原调用方逻辑统一取最近
```

支持姿态现在包括三类：

- **站立**：`Pose.STANDING`、`onGround`、高度约 1.8；且不是乘客、冲刺游泳、鞘翅、爬梯、激流旋转或创造飞行。
- **蹲伏**：`Pose.CROUCHING`、`onGround`、高度约 1.5；渲染时由原版 `PlayerRenderer.getRenderOffset` 下移 `-0.125`，命中形状同步。
- **卧姿**：服务端 `Pose.SWIMMING`、非 `isSwimming`、非鞘翅且当前和最近 40 tick 都没有高速水平位移。后一条用来把 ParCool/其他滑铲的尾部与真正匍匐分开，宁回退 AABB 也不套错形状。

其他姿态（空中/跳跃、爬梯、真实游泳、创造飞行、激流三叉戟、鞘翅、骑乘、睡眠、死亡和其他 `Pose`）明确判为不支持并沿用原版 AABB。支持模型仅为内置 `misc/2_steve` 与 `misc/1_alex`，模型 ID 来自玩家模型能力与服务器模型目录；未知模型直接判为不支持，不套用中性 Steve。

姿态与枪械叠加由 `HitPoseFactory` 从内置 `main.animation.json` / `tac.animation.json` 服务端求值：

- 主频道：站立按移动/疾跑选 `idle`/`walk`/`run`；蹲伏选 `sneaking`/`sneak`；卧姿静止选 `climbing`，移动选 `climb`（不再固定 `climbing`）。
- 时间轴：`PlayerHitPoseClock` 在每个服务端玩家 tick 记录主频道状态起点，样本按 `(tickCount − start)/20` 秒求值，不再拿累计步幅 `walkAnimation.position()` 当动画相位。客户端 2 tick 过渡和网络延迟仍未复刻，详见下文限制。
- 枪械：`TaczGunPoseProvider` 先按主枪械频道选 hold/aim/run/climb，再按 TaCZ 的同步状态叠加开火/换弹/近战一次性频道；一次性动画按 PLAY_ONCE 夹到末帧。此逻辑只在 TaCZ 存在时注册，公共命中层不依赖 TaCZ 类型。
- 头部：动画层结束后再按客户端 `CustomHumanoidEntity.codeAnimation` 的顺序，把实体 `headPitch`/`netHeadYaw` 加到 `Head` 的最终旋转上；此前只把它们喂给 Molang，导致不引用 `kinetic.head_yaw` 的动画头部不转。
- 可见原点：渲染链在姿态之后有 `translate(0, 0.01, 0)`；蹲伏的 `-0.125` 则在渲染前直接作用于世界 Y。GD656Peek 整体侧倾时只有 `+0.01` 位于侧倾矩阵内，两者不能合并成一个世界 Y 偏移。

朝向依据服务端 `yBodyRot`，转换使用渲染约定 `180 - yBodyRot`。`HitPoseFactory` 按玩家、样本 tick 与包含姿态/模型/枪动画/动画时间/头部的签名缓存几何。动画或资源求值失败时，该候选回退到它自己的原版膨胀 AABB；不再有“资源失败套旧静态 `2_steve` 形状”的回退，`ProneTransform` 只保留给诊断/旧测试，不进入生产回退。玩家受击箱默认只取内层皮肤基础立方体；服务端配置 `PlayerHitboxOuterSkin=true` 后在内层基础上并入 Hat / Jacket / 袖子 / 裤腿以及 `UpBody` 外套副本，作为尺寸扩展。内层盒始终保留，内层命中仍有效，不是只允许命中外层。两种层各自缓存烘焙模板，切换会使动画形状缓存按层重建；手部的 `inflate` 不是外层叠加层，仍属于内层。

玩家物理 AABB 不再作为逐骨骼形状的窄相粗筛。站姿模型头顶及匍匐模型头脚都可能超出该 AABB；直接用它提前拒绝会把可见模型上的射线丢掉。形状自身的局部 bounds 已在 `HitRig.raycastSegment` 内先筛射线，再进入逐盒求交，因此远离形状的候选不必逐盒测试。`inflate` 仍传给形状求交，`HitRig` 按每个盒的半尺寸扩张，并沿用开区间入射点语义。形状入口另外先检查世界起点是否在**本条候选的原版 AABB** 内（通用 `ProjectileUtil` 用传入的 `inflatedBounds`，LR 用 `0.3` 膨胀盒，TaCZ 用当前/历史的固定 AABB）；起点在 AABB 内一律判空，避免从实体 AABB 缝隙出发的多 tick 射线反复命中。该守卫不改变 AABB 外的候选范围。

玩家姿态不受支持时，该候选沿用原版 AABB 窄相并继续参与统一的最近目标比较。形状查询异常时，当前候选沿用已膨胀的原版 AABB clip。玩家形状命中点仍返回实际线段交点。非玩家命中与候选谓词继续采用原有职责。并发上，通用 mixin 的每查询状态与形状查询 scratch 已改为线程隔离，形状缓存容器线程安全；同一玩家同一侧的 builder/rig 仍按主线程串行复用，异步读取不受支持。

## GD656Peek 探头姿态

安装 GD656Peek `0.1.1` 时，服务端 `PeekServerRuntime` 的探头角度会让玩家整体侧倾；该状态由 `Gd656PeekCompat` 只读反射取得，缺失模组时不参与。候选收集仍由调用方 `getEntityHitResult` 的搜索盒决定，但 `ProjectileUtilMixin` 在 `Level.getEntities` 调用点先用横向扩大 `1.5` 格的盒查询，再把结果收回到原搜索盒：只有正在探头、且上半身会移出原 AABB 的玩家获得额外候选机会；非玩家和未探头玩家的候选范围与顺序不变。窄相先把世界射线逆变换到未侧倾的玩家空间，再使用既有逐骨骼 `HitRig`；姿态不支持（骑乘、真实游泳、鞘翅、空中、未知模型等）时对原版膨胀 AABB 做同一逆变换并保留原 AABB 判据。完整契约、客户端渲染兜底与限制见 [GD656Peek 探头姿态](gd656peek.md)。

## 验收证据

服务端 `ServerSelfTest.edgeGapChecks` 覆盖实体箱内但模型外的缝隙、`inflate`、正中命中、不同朝向、头顶超出物理 AABB、最近候选、蹲伏模型命中和 `PlayerHitPoseClock` 三 tick 推进。`proneChecks` 断言卧姿头端命中 `HEAD`、脚端命中 `BODY`，并独立确认目标确实进入候选集且射线不与物理 AABB 相交。`crowdScenarioCheck` 在 64 个目标、8 条射线下测量实际 `ProjectileUtil` 调用路径。`HitPoseFactoryTest` / `ProjectilePlayerHitQueryTest` 覆盖站姿/蹲伏/卧姿、头部最终旋转、胸段侧弯、四向身体朝向、移动卧姿和动画时间、守卫盒、渲染偏移、内层/外层皮肤边界切换、未知模型拒绝、PLAY_ONCE 夹帧以及 TaCZ 枪械频道选择；当前无 TaCZ 专用服务器自检为 `TOTAL=86 FAIL=0`，TaCZ 专用自检为 `TOTAL=423 FAIL=0`。几何和变换细节见[玩家受击箱实验计划](../../future/hit-shape.md)，当前运行结果见[支持状态](../../status/support-and-verification.md)。
