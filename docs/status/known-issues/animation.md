# 动画已知问题

本页只记录当前实现可证实的动画缺口。正常职责和数据流见[动画架构](../../architecture/animation/README.md)。

## TaCZ player projectile hit detection

- TaCZ 命中链已在本地 `1.2.0-hotfix` 服务器自检中确认三个注入体应用：`TaczBulletSpawnMixin` 把子弹实体与 `startPos` 从半 tick 旧位置改到服务端当前眼位，修复移动射击从身体侧后方出弹；`TaczHitboxHistoryMixin` 在 `HitboxHelper.onPlayerTick` 末尾只快照 TaCZ 的 AABB/位置，`PlayerHitPoseClock` 在 END LOWEST 于 ParCool 等普通 END 处理器之后补全姿态样本；`TaczEntityUtilMixin` 在 `findEntityOnPath` / `findEntitiesOnPath` 末尾用同一历史样本重算玩家模型命中。完整机制、候选余量和回退条件见 [TaCZ 命中架构](../../architecture/integration/tacz-hit-detection.md) 与 [BC.tacz-player-bullet-model-hitbox](../../product-decisions/decisions/visual-gameplay-boundary.md#bctacz-player-bullet-model-hitbox)。
- 当前服务端自检为 `TOTAL=448 FAIL=0`（无 TaCZ 为 `TOTAL=100 FAIL=0`；GD656Peek/LR 本次未复跑），覆盖静止缝隙否决、中心命中、蹲姿形状、鞘翅/爬梯分类与 vanilla AABB 外模型命中、多目标排序、真实位置差历史样本四向补命中、卧姿腿/头脚分区、三个 handler 的运行期反射存在性、枪械动画提供者注册、真实 TaCZ 子弹构造器在当前眼位生成且同步 `startPos`、九把真实枪械在站/走/跑/卧五种状态与内外层下的枪型归一/按枪 id 覆盖动画/真实 `EntityUtil` 命中、服务端 `PlayerHitboxOuterSkin` 切换与缓存刷新、开火/换弹/近战一次性覆盖的时间/优先级，在真实 `EVENT_BUS` 顺序下模拟 ParCool 的 END 延时趴姿（样本保持卧姿、移动爬行动画时间跨 tick 推进、TaCZ 历史路径在 AABB 外脚尖命中）、非内置模型近似，以及 KINETIC 自己的姿态历史在死亡时清空、重生/`PlayerEvent.Clone` 后从空历史重建并在 ping=1 时用当前卧姿命中（TaCZ 旧路径仍因旧历史打不到新位置）。无 TaCZ 时不构造命中历史样本，只维护通用命中使用的动画时钟；不支持的姿态历史样本跳过枪械/模型/鞘翅求值。自检使用 FakePlayer 与直接调用 `EntityUtil`，未走真实客户端开枪、命中回调和伤害结算；没有启动 Minecraft 客户端。
- 服务端命中形状使用内置 `misc/2_steve` 与 `misc/1_alex` 的 `main.animation.json` / `tac.animation.json`；玩家当前选中的是非内置模型时仍用内置默认 Steve 近似姿态形状，不因模型识别退回原版 AABB。支持站姿（onGround）、蹲姿、卧姿（非真实游泳、当前及最近 40 tick 未高速移动）、鞘翅（`Pose.FALL_FLYING` 且 `isFallFlying`）和爬梯（`onClimbable`，按客户端同档顺序让位给游泳/爬行/激流等）。主频道时钟由 `PlayerHitPoseClock` 在 END LOWEST 按服务端 `tickCount` 与最终状态镜像（含爬梯三态与鞘翅）；TaCZ 枪械主频道（hold/aim/run/climb/climbing）与开火/换弹/近战一次性频道分别求值后叠加，覆盖层用 TaCZ 服务端时间戳并按 PLAY_ONCE 夹帧。空中/跳跃、真实游泳、骑乘、激流/创造飞行、睡眠与其他姿态以及基础形状/基础动画求值失败仍回退原版 AABB；按枪 id 动画缺失仍回退到枪型选择，主/覆盖枪械动画缺失只跳过该层。
- **剩余验证缺口**：服务端动画时钟没有复制客户端 GeckoLib 的约 2 tick 首尾过渡混合、本地起手提前量和网络延迟；追踪 10 tick 的离线断言只证明它按状态起点推进，不等于真实客户端逐帧同步。若其他模组在 END LOWEST 之后才写姿态，仍可能漏过本 tick 采样。`elytra_fly` 的 `kinetic.elytra_rot_z` 与二阶 `鞘翅yaw`/`鞘翅pitch` 弹簧不是服务端可直接读取的状态：`PlayerElytraPoseTracker` 用 60 FPS/每 tick 3 帧等效一阶滤波、固定 50ms 二阶步长和当前速度/头部朝向近似，客户端 FPS、首帧弹簧初态与逐帧过渡不能精确匹配；爬梯根骨/四肢循环与 `FACING` 朝向覆盖只有离线和专用服务器断言。开火/换弹/近战一次性覆盖的主/覆盖层选择和时间戳路径只有专用服务器自检，真实客户端逐枪视觉、伤害数值、不同枪械数据包、非 TaCZ 枪械与多模组组合仍未实机验收。动画是服务端按内置资源求值的几何，不读取客户端 GPU 骨骼或上传 hitbox。
- 单目标路径在 TaCZ 原玩家命中被模型否决或被模型推远后，会按 TaCZ 同样的候选盒、过滤与固定 AABB 窄相继续寻找同一线段后方的非玩家目标（D-07 及本轮重排已修）；候选余量按 `2 + min(16, 0.8 × ping)` 扩展，超过 `96` 个候选整发回退；非玩家爆头已使用 `HeadShotAABBConfigRead` 配置盒（无配置才眼高 ±0.25），玩家 headshot 用模型 `HitPart.HEAD`。形状求交前先按 KINETIC 姿态样本自己的 AABB 做起点守卫；姿态历史由 KINETIC 自己在每个服务端 tick 的 END LOWEST 采样，死亡/旁观/登出/Clone 清空，不再和 TaCZ 的私有 AABB/速度历史对账。

## 载具与披风

- 乘客的 `onGround()` 不是权威值（骑上去时位置被抬高，之后腿部逻辑不再跑），而它直接决定跳跃/滞空动画。
  服务端自检实测：骑猪后 `onGround=false`、两 tick 后 `airTicks=2`、`insideArc=true`，即"坐着不动也播跳跃弧线、
  之后一直播 fall"，载具一快还会是 `sprint_jump`。现按"载具活着 = 接地"处理（`MovementAnimationState.isRiding`），
  并在 `AnimationRegister` 的 `jump` / `sprint_jump` / `walking_jump` / `fall` 上加同样守卫；
  `MovementRidingTest` 与三条服务端断言锁住这条时序。**双端观感仍未实机确认。**
- 披风已由 `CustomPlayerCapeLayer` 覆盖：贴图走 `AbstractClientPlayer#getCloakTextureLocation()`（原版与
  Quick Skin 共用这条方法），摆动按原版 `CapeLayer` 公式（`CapeSwing`），位置在模型 `cape` 骨骼
  `[0,24,2]` + 原版 `cloak` 部件偏移。
- 第一版跑漏了**空间换算**：原版模型 y 向下、自定义模型 y 向上，缺 `scale(1,-1,1)` 时披风底朝上、
  摆动方向也反（实机报障）。x/z 不需要翻（两个模型的 RightLeg 都在模型 `x=+1.9`、都落到世界 `-1.9`）；
  镜像会反转面朝向，所以渲染类型用不裁剪的 `entityCutoutNoCull`。几何复核见
  `analysis/cape_geometry_check.py`（三面板对照图）与 `analysis/cape_test_texture.png`（不对称测试披风）。
  **仍未实机看过的部分**：最终像素位置、与躯干俯仰的关系（这里随 `UpperBody`，原版不随）、
  Quick Skin 动画披风的帧序列。

## 求值与语义

- `isMoving` 当前有逻辑错误，会影响依赖该字段的 `CodedAnimationController`。
- 头部 yaw / pitch 输入已经计算，但 coded head-bone 应用仍被禁用；第一人称手臂也使用独立且未完成的动画运行时，未共享完整 controller 进度。
- 骨骼基准 snapshot 错误地以 `children_hidden` 初始化 `cubes_hidden`，两个可见性通道可能互相污染。
- Controller 的旋转混合仍保留不完整的历史行为；当前 Schema 的 `State` 已没有 `blend_via_shortest_path` 字段（field 7 空置），reader 一律按 `false` 处理，因此该行为无法由模型表达。
- 骨骼绝对轴心由 `kinetic.bone_pivot_abs` 提供，返回当前 `BoneView` 携带的模型空间 pivot 分量（模型像素单位，不叠加父级动画变换）；旧名称 `kinetic.bone_absolute_pivot` 已注册为同一函数。
- Sound keyframe 与 controller-state sound effect 都能进入同一 `SoundInstanceManager`：无冒号名称解析当前 render target 的模型声音，有冒号名称继续播放 Minecraft `SoundEvent`。模型声音的内容与播放主链已有局部自动化覆盖，但真实 Forge world 的 once-only 触发、音量、OpenAL adoption、设备容量和停止时序仍未验收；`kinetic.play_sound` 使用相同路由。

## 求值频率与逐帧缓存

- 动画求值频率阶梯只有离线与结构判断，没有游戏内 A/B：新旧默认在不同刷新率下的观感差异、"60 Hz 是否足够"都没有实机测量。
- 可见实体仍每个渲染帧执行 `ModelState::Extract`；隐藏远端玩家的预调度延迟（非消费式 `RateLimiter.due` 探测）跳过未到期的 worker 与 Extract，实际绘制时由同步路径立即补一次求值且不重放错过的 tick。该机制省下的是 controller / Molang / 物理 / 前后处理与隐藏态 Extract，没有游戏内 A/B 数据证明实际收益；隐藏态 `mainRenderData` 最多滞后一个采样间隔，只读消费者（例如真实相机绑定）不能假设它逐帧新鲜。
- 远端位置平滑（`RemoteMotion`）只在 1–2 tick 短停顿后对渲染平移追加最多 0.0625 格的补偿，传送/长停顿/速度未知/空中/骑乘/睡眠/死亡/鞘翅均重置；真实网络延迟、观感和是否会在高速移动时产生可见拖影仍未实机验收。
- 跳跃弧线在第 12 个滞空 tick 交给 `fall`，落地仍由主控制器的 2 tick 起始过渡接回 `walk` / `run`；没有独立的落地缓冲片段，所以从很高的地方落地时"吸收"只靠这 2 tick 混合，未做逐帧落地压缩。
- 跳跃弧线以"起跳瞬间等于步态某帧"为前提，但 `walk` / `run` 的首帧相位与玩家实际起步相位无关；接缝的最坏情况因此是步态其他相位与起跳帧之差，实测约 9°（行走）与 20°（疾跑），由 2 tick 过渡吸收。
- 头部朝向刻意不纳入求值门禁：`CustomHumanoidEntity.codeAnimation` 每渲染帧重写 locator 旋转，因此高频转头不会被降频影响，但也没有独立的实机验证。
- Curios 的装备查询（`hasAnyItemEquipped*`）在渲染线程直接查询实时装备；动画 worker 查询只读
  提交前捕获的不可变 `CuriosSnapshot`（`CustomEntity.beginAsyncUpdate` 在 `ThreadTools.submit`
  前调用 `CuriosCompat.captureSnapshot`），缺少当帧快照的非渲染线程调用仍失败关闭为 false。
  `CuriosApi` 返回的 `ItemStackHandler` 仍只在渲染线程访问；worker 路径目前只有源码护栏和快照
  匹配单测，真实 worker + Curios 装备组合尚未实机验收。
- 远端徒步玩家的 `kinetic.xxa/yya/zza` 仍来自服务端 `ServerPlayer` 轴值，而 MC 1.20.1 只在骑乘时发送 `ServerboundPlayerInputPacket`，徒步轴值可保持 0；`CtrlBinding.run` 已改用 `MovementFacts`，并新增由逐 tick 位移与视图偏航推算的 `kinetic.move_forward` / `kinetic.move_strafe`（旧 `input_vertical` / `input_horizontal` 同源）。旧 `xxa/yya/zza` 保留但已知不可靠；新变量只给出方向分量、不还原真实输入幅度或跳跃/潜行状态。
- 皮肤变体的失效驱动没有游戏内验证；反射订阅 Quick Skin 的 `InternalEventBus` 依赖对方公开字节码、但文档标为 internal 的 API，没有稳定性承诺，API 变动时静默降级为"每玩家判定一次"。当前只在"未安装 Quick Skin"分支执行过该反射路径。
- 逐帧缓存的分配减少量（capability 查询约 46k 次/秒、locator scratch 约 34.5k 次/秒）来自改动测量，不是游戏内端到端性能验收；被拒绝的配置读取与皮肤解析缓存另有实测成本说明，见[实体与帧状态](../../architecture/animation/entity-and-frame-state.md#逐帧缓存与分配)。

## Context、线程与生命周期

- 异步求值没有不可变输入快照，会直接读取 live `Entity`、`level`、`Minecraft` 输入和可选模组 API；同次求值可能混入不同时间点数据，也可能违反外部 API 的线程限制。
- Forge world 中 controller、instruction、defer、config 与多 `RenderContext` 的实际 once-only 行为尚未端到端验证。`AnimatableEntity.executeMolangExp` 只把任务排入 `AnimationProcessor` 的待执行队列，队列的排空时机与同一次逻辑推进内的执行次数没有实机证据，也没有对应自动化覆盖。
- Canonical pose 可以跨兼容 pass 复用，但当前逐次 draw metadata 可能随输出一起复用；例如同帧 shadow pass 可能观察到上一 `RenderContext`。
- 同一 render target 内热替换会保留动画状态并依赖烘焙兼容；兼容性门禁和第一人称独立运行时尚缺完整闭环。
- `AnimationProcessor` 原地修改共享 snapshot 与 attribute，没有事务 staging 或模型 revision 二次校验。控制器级已经有故障隔离：`controller.process` 抛出的 `RuntimeException` 会被捕获，只跳过该控制器这一帧（其余控制器继续跑，它的姿势冻结在上一帧），日志按 1200 tick 限流；`Error` 仍然继续冒泡。因此单个谓词的 bug 不会再让整帧渲染崩掉——但被跳过的那一帧仍然是部分更新：同一帧里更早的控制器写进 snapshot 的值不会回滚。

## Molang 与同步

- 模型内 Molang 已回到本地解释器直接执行 source：加载与绑定会解析 execution-bearing 字段，求值在渲染路径上逐次进行。现在有一个动态 `query.life_time` binding 的解析/求值语义测试及 opt-in 微基准；本机合成样例约 24 ns / 32 B 每次 evaluate、2.3 μs / 1.1 KB 每次 parse。它不代表真实模型函数、完整 `MolangContext` 或 controller 总成本；表达式复杂度上限、生产热路径分布与 tick/render 影响仍未测量，Minecraft/Forge world 层也没有端到端验证。
- Roaming 的 full 与 delta 已由玩家状态报告路径携带并在消费端按协议验证；模型键已从 32-bit 扩为 `Hash256` 前 8 字节的 64-bit `fixed64 model_key`（协议 `0.5.0-unstable`），旧短键碰撞问题已消除。FULL 以 reset/replace 删除快照缺省项，DELTA 仅 merge、没有单变量 tombstone；按产品裁决单变量删除不支持，只能整命名空间重置。`LocalRoamingStruct` 的 64 名称上限与报告链过滤已修（D-21）；真实客户端/双端收敛仍未实机验证。
- `kinetic.sync` 只携带有限 F32 参数并把参数个数限制为 16，没有目标 identity、独立频率限制，按设计也没有 sequence、ACK、重放或持久化。实体缺失、generation/model 不一致或会话变化时事件会丢失，真实双端 relay/disconnect 路径尚未验证。

## 联动与验证

- 匍匐打药/换弹/持雷/投掷/挥砍已有多视角逐帧渲染与 65 帧几何检查，覆盖接地、刀尖、头侧倾、支撑臂和持雷→投掷接缝；TaCZ 本地换弹事件、gunId 失效与一次性投掷重放有自动化守护。真实客户端中的 rifle/pistol 战术与空仓换弹、三种手雷、非消耗创造投掷、连续两次投掷、副手互斥及联机高延迟仍未实机验收；离线结果不能替代这些组合。
- ParCool 翻滚的 `AllBody.position` 已从最低 -16（整格）收到 -5/-3，允许小幅度贴地/穿地但不再把大半身体压进地面；`ParCoolRollGroundingTest` 只锁资产范围，真实翻滚的观感仍需实机确认。
- 侧躺换弹的 `MAllBody` 侧滚已从 70° 降到 45°、横向位移 0.96→0.65，用于缓解“侧身过多、枪抬太高”；`ProneSidePoseTest` 锁的是资产数值，不是最终视觉验收。
- GD656Peek `0.1.1` 的探头在 KINETIC 自定义玩家渲染下统一为整体侧倾：原版 `PlayerModel` 的 PlayerAnimator 上半身侧弯无法驱动 KINETIC 骨架，因此 `Gd656PeekRenderCompat` 在它会跳过 legacy 变换时补上同一整体变换，服务端命中形状也按整体侧倾求值。这保证画面与命中形状一致，但不复刻 torso/头部/两臂分别旋转的细节；关闭 KINETIC 玩家渲染的混合组合未覆盖。另见 [GD656Peek 探头姿态](../../architecture/integration/gd656peek.md)。
- 主线仍直接接线部分战斗、移动、载具和装备 adapter，大量目标未迁入；既有接线也未按统一输入边界完成线程审计与实机验收，不能视为正式支持。
- Java/corpus 测试已覆盖 animation/controller 的 Proto 映射与字段顺序、`Program` envelope 的 oneof tag 与 source 往返、ModelData 的双 Proto codec 互操作、内置目录索引、模型导入与 raw parse、Roaming 变量存储，以及模型声音 retention/playback/handoff 的局部边界。`MolangEvaluationBenchmarkTest` 现在覆盖一个动态 query binding，并提供 opt-in 的固定表达式 parse/evaluate 微基准；仍缺少 coded / Bedrock / hybrid controller 在真实 entity 上运行、controller config、`kinetic.sync`、多人远端 `Entity`、模型热切换、同帧多 `RenderContext`、声音 once-only/音量/host adoption、第一人称共享和长期 reference convergence 的 Minecraft 端到端测试。完整测试计数见[当前支持状态](../support-and-verification.md)。表达式解释器的广泛语义仍未覆盖。
- `BoneAttribute` 与 `BakedModel` preorder、可见性、locator 的跨语言契约缺少独立 golden 验证；布局重复定义仍有漂移风险。

模组恢复边界见[模组动画联动](../../future/mod-animation-integration.md)，渲染侧的 extract、locator 与重入缺口见[渲染已知问题](rendering.md)。
