# GD656Peek 探头姿态与玩家受击形状

> 适用构件：GD656Peek `0.1.1-1.20.1-forge`（Modrinth 版本 ID `ZtM0fbQy`，SHA-1 `8c3f2ff6ee8ceedcec1901bb6b3ac51b6730fbe1`），Minecraft `1.20.1` Forge `47.4.3`。这是可选联动，缺失、版本不含以下类/方法或读取失败时不改变任何命中路径；不把它的内部类当稳定 API。
>
> 产品边界见 [BC.tacz-player-bullet-model-hitbox](../../product-decisions/decisions/visual-gameplay-boundary.md#bctacz-player-bullet-model-hitbox)、[BC.projectile-player-model-hitbox](../../product-decisions/decisions/visual-gameplay-boundary.md#bcprojectile-player-model-hitbox) 与 [BC.lr-throwable-player-model-hitbox](../../product-decisions/decisions/visual-gameplay-boundary.md#bclr-throwable-player-model-hitbox)。

## 为什么需要适配

该版本的探头由客户端输入和服务端运行态共同完成：客户端发送目标角度/方向，`PeekServerRuntime` 保存插值中的 `currentAngleDeg` 与 `currentOffset`；玩家实体还会被客户端向侧方移动。模型侧有两种路径：

1. **legacy 整体侧倾**：没有可用的 PlayerAnimator 接管时，`PeekHandler` 在 `RenderPlayerEvent.Pre`（默认优先级）给 `PoseStack` 施加
   `Ry(-bodyYaw) · Rz(angle) · T(0.15 × angle / 15, 0, 0) · Ry(bodyYaw)`，绕玩家脚底原点滚动全身。`getRenderAngleForPlayer` 读取带 partialTick 插值的角度。
2. **PlayerAnimator 上半身侧弯**：`betterPeekModelEnabled` 默认 `true`。检测到 PlayerAnimator 时，`PlayerAnimatorBridge.shouldSuppressLegacyTransform` 为真，GD656Peek 跳过 legacy 变换，改为注册 `gd656peek:better_peek_pose` 动画，修改 `torso` / `head` / 两臂的旋转和平移。

KINETIC 用 GeckoLib 风格的自定义玩家渲染替换 `PlayerRenderer`；它不消费原版 `PlayerModel` 上的 PlayerAnimator 骨骼变换。因此只装 `PlayerAnimator` 的情况下，GD656Peek 会认为动画已接管而跳过 legacy 侧倾，但 KINETIC 画面中的自定义模型不会侧倾。

另外，GD656Peek `0.1.1` 自带一个 TaCZ 兼容 Mixin：在 `EntityUtil.getHitResult` 的 `HEAD` 直接返回由 `PeekHitboxGeometry` 计算的“下半身 AABB + 上半身 OBB”，并绕过 TaCZ 原本在该方法内部的伤害忽略/友伤判断。KINETIC 原本已在 `findEntityOnPath` / `findEntitiesOnPath` 的 `TAIL` 用逐骨骼历史形状重算；如果不处理，该重算会把 GD656Peek 的命中当成原结果并用未侧倾形状否决，出现“画面里人物探出去了，子弹仍按直立模型判”。

## KINETIC 接入

### 服务端读取

`com.kinetic.hitbox.Gd656PeekCompat` 只反射读取：

- `org.mods.gd656peek.server.PeekServerRuntime.getCurrentAngle(ServerPlayer)`；
- `org.mods.gd656peek.server.PeekServerRuntime.getCurrentOffset(ServerPlayer)`。

同一 tick 对同一玩家缓存读取结果。角度绝对值 `<= 0.05°` 时视为未侧倾；不使用客户端上传的骨骼，也不要求 GD656Peek 的 TaCZ 辅助类存在。`ServerPlayer` 之外、缺少模组或反射失败时返回 `null`。

### 命中形状

当前实现采用 GD656Peek 的 **legacy 整体侧倾仿射**作为统一姿态：

- `ProjectilePlayerHitQuery` 的公共求交在把世界射线转入玩家局部空间前，先用 `Gd656PeekCompat.inverseLean` 施加该仿射的逆；逐骨骼 `HitRig`、TaCZ 历史样本和 LR 共用同一个入口。`Gd656PeekCompat.forwardLeanVector` 把模型渲染端在侧倾之后施加的 `translate(0, 0.01, 0)` 转成世界向量；蹲伏的 `-0.125` 位于侧倾之前，直接作用于世界 Y，两者不能合并。
- 姿态不受支持（骑乘、真实游泳、空中、睡眠等）仍沿用原版膨胀 AABB；若目标正在探头，`clipVanilla` 先逆变换射线再裁剪同一个 AABB，并把交点比例投影回原世界线段。它不把该 AABB 升级成模型形状，也不改变候选谓词。蹲伏、站姿、卧姿、鞘翅和爬梯与上述相同按模型几何求交，并带各自姿态的渲染偏移/朝向。
- 候选收集：检测到 GD656Peek 时先横向扩大 `1.5` 格，随后统一再加 `0.75` 格模型外伸余量；`HitShapeToggle.disabled`（形状层关闭）时直接走原查询，不增加搜索范围。扩大后的结果由 `ProjectilePlayerHitQuery.preserveSearchCandidate` / `Gd656PeekCompat.preserveCandidate` 收回：原搜索盒内的候选照旧保留，盒外只允许正在探头的玩家或有受支持模型形状的玩家。非玩家、未探头且无受支持形状玩家以及候选顺序仍按调用方原来的范围；窄相仍逐候选判断。`ProjectileUtilMixin` 在 `Level.getEntities` 调用点做这一层，LR 的 `findEntityHitResult` 在自身枚举处做同样处理。
- TaCZ：`TaczHitResolver` 在复核前丢弃 GD656Peek 原 Mixin 绕过 TaCZ 过滤后留下的玩家结果（伤害忽略名单、友伤规则），然后以同一服务端角度构造逐骨骼形状。多目标候选数超过 `96` 的整发回退路径也先做这层过滤，不会让绕过结果随原数组漏回调用方。GD656Peek 自带的粗上半身 OBB 不参与 KINETIC 的最终形状；它只在 KINETIC 缺失或不支持该目标时继续生效。

### 客户端可见姿态

KINETIC 的 `ReplacePlayerRenderEvent` 注册在 `EventPriority.LOWEST`，保证 GD656Peek 的默认优先级监听先运行：

- 若 GD656Peek 已施加 legacy 变换（无 PlayerAnimator，或 `betterPeekModelEnabled=false`），KINETIC 不重复施加；
- 若 GD656Peek 因 PlayerAnimator 分支跳过 legacy（`PlayerAnimatorBridge.shouldSuppressLegacyTransform` 为真）而 KINETIC 即将接管该玩家的自定义模型渲染，`Gd656PeekRenderCompat` 补上同一条 `PoseStack` 变换，再取消事件并调用自定义 renderer。

这样在 KINETIC 渲染的玩家上，可见姿态统一为 GD656Peek 的 legacy 整体侧倾；服务端命中形状使用同一仿射。GD656Peek 的 PlayerAnimator 上半身侧弯没有被复刻，属于该联动的明确取舍：KINETIC 的自定义骨架不能消费原版人形模型的 PlayerAnimator 动画，强行采用上半身侧弯会出现“画面整体侧倾、命中形状只折腰”的错位。若客户端关闭 KINETIC 玩家渲染而退回原版 `PlayerRenderer`，GD656Peek 会恢复自己的原生路径；这时 KINETIC 服务端仍采用整体侧倾，属于未覆盖的混合渲染组合。

## 版本与运行边界

- 没有编译期依赖、没有 Jar-in-Jar，也没有为 GD656Peek 新增服务端网络包；只读取它已经同步到服务端的状态。
- 需要 GD656Peek 同时存在于服务端与客户端。仅客户端安装时，服务端没有 `PeekServerRuntime` 状态，KINETIC 不会猜测或使用客户端键位。
- 服务端命中使用当前 tick 的角度（与 GD656Peek 自己的 `TaczPeekHitboxHelper` 一致），不保存角度历史。TaCZ 的 ping 历史仍只用于位置/速度/既有 `HitPoseSample`；高延迟下快速开关探头可能仍有子 tick 误差。
- 使用内置 `2_steve` / `1_alex` 的受支持站姿/蹲姿/卧姿/鞘翅/爬梯形状，以及不支持姿态的原版 AABB 代理；非内置玩家模型用内置默认 Steve 近似，不单独回退；坐骑、真实游泳等仍按各自原路径。
- 未启动 Minecraft 客户端；可见姿态的补丁只做代码审查和矩阵/命中单元测试，尚需真实客户端/GPU 逐帧验收。

## 验证

`Gd656PeekCompatTest`（不启动 Minecraft）：

- 用 JOML `Matrix4f` 按 `PoseStack` 的 `rotateY/rotateZ/translate/rotateY` 顺序构造参考矩阵，验证 `forwardLean` 在多个 yaw 和 ±15°/±30° 下逐点一致；
- 验证正逆变换在脚底与头部坐标往返；
- 用 `HitPoseFactory` 的真实 `2_steve` 站立形状验证四个 yaw、左右 30° 的头部在侧倾后仍可命中 `HEAD`，且同一射线在 yaw 0 的直立形状上落空。

专用服务器自检仅在检测到 `PeekServerRuntime` 类时追加一条服务端运行态检查：临时构造该版本的 `ServerPeekState` 并将 `currentAngleDeg` 设为 `-15°`，由 `Gd656PeekCompat.activeLean` 实际读回并断言角度；这覆盖 getter 解析和按玩家取状态两层，而不只是类名存在。没有该模组时跳过，不改变无 TaCZ/无 GD656Peek 的基线。当前 TaCZ 基线为 `TOTAL=448`；GD656Peek 本次未复跑（历史记录不能替代当前基线），无 TaCZ 基线为 `TOTAL=100`；安装 GD656Peek 的临时验证记录见 [验证台账](../../status/verification-ledger.md)。本轮新增的 `Gd656PeekCompat.forwardLeanVector` 由 `ProjectilePlayerHitQueryTest` 验证了侧倾下 `+0.01` 与蹲伏 `-0.125` 的顺序。

## 装死目标

装死期间 GD656Peek 的侧倾矩阵被忽略，`PLAY_DEAD` 形状直接使用服务端布娃娃刚体 OBB；不能把探头侧移叠加到布娃娃命中盒上。详见[ragdoll](ragdoll.md#玩家装死服务端权威独立于死亡)。
