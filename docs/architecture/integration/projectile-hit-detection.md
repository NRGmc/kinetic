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

支持姿态为站立（高度约 1.8、`Pose.STANDING`、非骑乘/游泳/鞘翅），以及服务端 `Pose.SWIMMING`、非真实游泳且非鞘翅飞行时识别出的卧姿；潜行 `CROUCHING` 及其他姿态不支持。支持模型为内置 `misc/2_steve` 与 `misc/1_alex`，模型 ID 来自玩家模型能力与服务器模型目录；其他模型直接判为不支持，不套用中性 Steve。姿态与枪械叠加由 `HitPoseFactory` 从内置 `main.animation.json` / `tac.animation.json` 服务端求值：站立按移动与疾跑选 `idle` / `walk` / `run`，卧姿用 `climbing`（其 Root 已包含放平变换，不再额外套 `ProneTransform`），并叠加持枪/瞄准/疾跑/卧姿枪械动画；头部转动和俯仰作用于主模型与叠加动画。朝向依据服务端 `yBodyRot`，转换使用渲染约定 `180 - yBodyRot`。`HitPoseFactory` 按玩家、样本 tick 与姿态签名缓存几何；几何资源求值失败时，通用入口退回旧静态 `2_steve` 形状；旧静态回退路径才使用 `ProneTransform`，未知模型不会回退。玩家受击箱默认只取内层皮肤基础立方体；服务端配置 `PlayerHitboxOuterSkin=true` 后在内层基础上并入 Hat / Jacket / 袖子 / 裤腿以及 `UpBody` 外套副本，作为尺寸扩展。内层盒始终保留，内层命中仍有效，不是只允许命中外层。两种层各自缓存烘焙模板，切换会使动画形状缓存和旧静态回退缓存按层重建；手部的 `inflate` 不是外层叠加层，仍属于内层。

玩家物理 AABB 不再作为逐骨骼形状的窄相粗筛。站姿模型头顶及匍匐模型头脚都可能超出该 AABB；直接用它提前拒绝会把可见模型上的射线丢掉。形状自身的局部 bounds 已在 `HitRig.raycastSegment` 内先筛射线，再进入逐盒求交，因此远离形状的候选不必逐盒测试。`inflate` 仍传给形状求交，`HitRig` 按每个盒的半尺寸扩张，并沿用开区间入射点语义。

玩家姿态不受支持时，该候选沿用原版 AABB 窄相并继续参与统一的最近目标比较。形状查询异常时，当前候选沿用已膨胀的原版 AABB clip。玩家形状命中点仍返回实际线段交点。非玩家命中与候选谓词继续采用原有职责。

## GD656Peek 探头姿态

安装 GD656Peek `0.1.1` 时，服务端 `PeekServerRuntime` 的探头角度会让玩家整体侧倾；该状态由 `Gd656PeekCompat` 只读反射取得，缺失模组时不参与。候选收集仍由调用方 `getEntityHitResult` 的搜索盒决定，但 `ProjectileUtilMixin` 在 `Level.getEntities` 调用点先用横向扩大 `1.5` 格的盒查询，再把结果收回到原搜索盒：只有正在探头、且上半身会移出原 AABB 的玩家获得额外候选机会；非玩家和未探头玩家的候选范围与顺序不变。窄相先把世界射线逆变换到未侧倾的玩家空间，再使用既有逐骨骼 `HitRig`；姿态不支持（蹲伏、骑乘、未知模型）时对原版膨胀 AABB 做同一逆变换并保留原 AABB 判据。完整契约、客户端渲染兜底与限制见 [GD656Peek 探头姿态](gd656peek.md)。

## 验收证据

服务端 `ServerSelfTest.edgeGapChecks` 覆盖实体箱内但模型外的缝隙、`inflate`、正中命中、不同朝向、头顶超出物理 AABB、最近候选和姿态回退。`proneChecks` 断言卧姿头端命中 `HEAD`、脚端命中 `BODY`，并独立确认目标确实进入候选集且射线不与物理 AABB 相交。`crowdScenarioCheck` 在 64 个目标、8 条射线下测量实际 `ProjectileUtil` 调用路径。`HitPoseFactoryTest` 覆盖站姿/卧姿、头部转动、胸段侧弯、四向身体朝向、步态相位、旧顶/手臂/卧姿腿夹具、未知模型拒绝、内层/外层皮肤边界切换以及 TaCZ 枪型归一/按枪 id 覆盖动画；当前专用服务器自检为 `TOTAL=404 FAIL=0`，其中包含这些通用路径以及 TaCZ 专项段。几何和变换细节见[玩家受击箱实验计划](../../future/hit-shape.md)，当前运行结果见[支持状态](../../status/support-and-verification.md)。
