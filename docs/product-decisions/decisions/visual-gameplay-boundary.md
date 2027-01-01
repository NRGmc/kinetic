# visual-gameplay-boundary

- Requirement: [REQ.render-model-consistently](../requirements/req-render-model-consistently.md#reqrender-model-consistently)
- Select: 模型体型、碰撞与非视觉玩法边界
- Needs:
  - 涉及外部模组状态与呈现: [BC.integration-does-not-redefine-gameplay](mod-integration.md#bcintegration-does-not-redefine-gameplay)
  - 高风险侵入与例外: [BC.intrusion-exception-is-specific](integration-risk.md#bcintrusion-exception-is-specific)
  - 确定授权范围: [CON.visual-only-scope](../shared.md#convisual-only-scope)
- Landing:
  - [concept](../../concepts/rendering.md#设计目标)
  - [architecture](../../architecture/integration/projectile-hit-detection.md)
  - [architecture](../../architecture/integration/tacz-hit-detection.md)
  - [architecture](../../architecture/integration/lr-throwable-hit-detection.md)
  - [future](../../future/hit-shape.md)
  - [status](../../status/support-and-verification.md)
  - [status](../../status/known-issues/animation.md#tacz-player-projectile-hit-detection)

## DD.rendering-only-replacement

- Constraints: [CON.visual-only-scope](../shared.md#convisual-only-scope)
- Claim: 默认情况下，模型与动画系统的替换以视觉表现为目标，不以外观输入重新定义玩法规则。仅允许本包明确记录的玩家投射物直接命中形状例外、TaCZ 专项契约和 LR 投掷物专项契约；这些例外不得推导为通用模型物理、近战、范围攻击或其他玩法规则。
- Rationale: 系统替换以更丰富的模型效果为价值，并已接受依赖旧系统的相关内容会被破坏；这种兼容代价不能进一步成为按模型体型、动作或外观改变任意碰撞与战斗规则的理由。玩家直接投射物命中是有限的窄相例外，使投射物命中位置与玩家可见模型轮廓相符；它可能取消模型缝隙内原 AABB 的玩家命中，也可能接受实体箱外但模型轮廓内的命中，因此仅限玩家实体命中窄相，保留物理碰撞箱、候选过滤、非玩家目标和其他攻击路径。服务端只使用其可验证的模型几何和可信游戏状态重建姿态，并在任何输入、几何、姿态或运算不完整时保留对应投射物路径的原命中逻辑。该例外不把客户端绘制结果或不完整区域提升为战斗事实。

### BC.visual-size-does-not-change-physics

- Claim: 除 [BC.projectile-player-model-hitbox](#bcprojectile-player-model-hitbox)、独立的 [TaCZ 专项契约](#bctacz-player-bullet-model-hitbox) 和 [LR 投掷物专项契约](#bclr-throwable-player-model-hitbox) 明确限定的玩家投射物直接命中窄相外，模型即使视觉上大于或小于实体，碰撞箱仍遵循原版逻辑，攻击距离、跳跃高度、武器伤害等非视觉玩法参数不因模型或动画改变。

### BC.projectile-player-model-hitbox

- Claim: 使用 Minecraft `ProjectileUtil.getEntityHitResult` 实体命中路径的原版与模组投射物，在直接查询玩家目标时对支持的服务端姿态执行窄相求交，适用范围不按投射物种类区分。候选收集与过滤（在调用方搜索盒上仅为模型外伸增加有界余量，盒外只放行正在探头的 GD656Peek 玩家或有受支持姿态的玩家；非玩家、不支持姿态仍收回原搜索盒）、投射物物理、方块命中、非玩家目标以及伤害和范围效果继续遵循各自原路径，此例外限于玩家直接命中窄相。当前支持姿态为站姿（`onGround`）、蹲姿、卧姿（非真实游泳、当前及最近 40 tick 未高速移动）、鞘翅（`Pose.FALL_FLYING` 且 `isFallFlying`）和爬梯（`onClimbable`）；空中、骑乘、真实游泳、激流/创造飞行、睡眠及其他姿态不受支持。姿态不受支持或形状求值异常时，该玩家候选使用原版 inflated AABB clip，其他候选继续参与宿主最近目标比较；形状求交前先在候选自己的原版 AABB 上执行起点守卫。玩家命中形状默认使用内置模型的内层皮肤基础几何；玩家当前选中的模型不是内置模型时，仍使用内置默认人形骨架近似其动作/姿态，不因模型识别差异整体回退原版 AABB（不改变模型渲染，也不扩大产品支持的模型范围）；服务端配置 `PlayerHitboxOuterSkin=true` 时在内层基础上并入帽子、外套、袖子和裤腿外层叠加层，作为受击箱尺寸扩展（内层盒始终保留，内层命中仍有效，不要求先命中外层）。该选择只影响玩家命中窄相。外部姿态模组（如 GD656Peek 的探头角度/侧移）的服务端运行态可作为姿态输入参与同一形状求值，仍不得读取客户端骨骼；调用其他命中 API 的模组投射物须有明确的专项适配契约。

### BC.lr-throwable-player-model-hitbox

- Claim: LesRaisins Tactical `0.4.4`（Minecraft `1.20.1` Forge）的 `ThrowableItemEntity` 及其子类，对玩家的直接实体命中使用逐立方体模型形状窄相。LR 原有候选收集、谓词、方块优先、非玩家 AABB、每盒 `0.3` 格膨胀、弹道与爆炸/范围效果保持原职责。玩家形状沿用服务端配置 `PlayerHitboxOuterSkin`（默认内层皮肤；开启后在内层基础上并入外层叠加层，作为尺寸扩展而不是只认外层命中）。姿态范围与通用契约一致（站姿、蹲姿、非真实游泳/非高速滑铲卧姿、鞘翅和爬梯）；非内置玩家模型用内置默认人形近似，姿态不受支持、基础形状查询失败或基础动画求值失败时，该玩家候选使用其原版 `inflate(0.3)` AABB，整次查询的其余候选仍按 LR 原逻辑；本契约不改变爆炸范围伤害、近战、其他版本或其他命中 API。

### BC.tacz-player-bullet-model-hitbox

- Claim: TaCZ 子弹对玩家的命中使用独立于 `ProjectileUtil` 的 TaCZ 专项适配，并受 TaCZ 的延迟命中、伤害与分区契约限制；玩家形状使用 KINETIC 自己的服务端最终姿态历史，不读取或核对 TaCZ 的私有 AABB/速度历史。候选玩家仍由同一发子弹的扫掠区域收集，允许按射手延迟追加有界历史余量（总膨胀 `2 + min(16, 0.8 × ping)` 格，候选最多 `96` 个；超出则整发回退原结果），仅用于补回延迟期间移动出原 AABB 粗筛的玩家；候选过滤镜像 TaCZ 的 `isPickable`、旁观者、射手/同载具、伤害忽略名单与友伤配置。原版玩家物理 bounding box、移动与阻挡逻辑保持不变；姿态或模型选择不得依赖客户端上传的骨骼矩阵或 hitbox。当前支持的玩家姿态与通用契约一致（站姿、蹲姿、非真实游泳/非高速滑铲卧姿、鞘翅和爬梯），其他姿态回退 TaCZ 原 AABB；枪械动画按客户端主枪械频道与开火/换弹/近战一次性频道两层分别在服务端求值。玩家命中形状默认使用内置模型的内层皮肤基础几何；非内置模型用内置默认人形近似其动作/姿态（不扩大模型产品范围）；服务端配置 `PlayerHitboxOuterSkin=true` 时在内层基础上并入帽子、外套、袖子和裤腿外层叠加层，作为受击箱尺寸扩展（内层盒始终保留，内层命中仍有效，不要求先命中外层）。姿态不受支持、缺少基础区域、数据或变换缺失/越界/非有限、基础动画求值失败时，整组 OBB 不可用并沿用 TaCZ 原 AABB 命中路径；模型不是内置模型不单独触发回退，枪械主/覆盖动画是可选的叠加层，缺失时只跳过该层。KINETIC 姿态历史在死亡、旁观、登出与重生克隆时清空，重生后从当前姿态重建；延迟历史样本缺失或当前历史姿态不支持而当前玩家姿态受支持时，使用当前服务端姿态的模型形状兜底。不因历史样本与 TaCZ 私有 AABB/速度历史不一致而整发回退为原版 AABB。服务端持有的外部探头姿态（如 GD656Peek）可以按同一服务端角度驱动这些玩家形状；缺少该模组或其运行态时回退现有路径。此例外不适用于 TaCZ 非玩家目标、近战或爆炸范围处理、其他实体或通用物理；headshot 只由同一历史时刻实际命中的头部 OBB 区域决定。玩家保留整体血量，头部与身体分区沿用 TaCZ 既有伤害流程与倍率；手臂按受支持模型的实际粗细计入身体分区，手持物品不计入受击形状，侧面按身体轮廓判定且不追加额外的轮廓补偿几何。
