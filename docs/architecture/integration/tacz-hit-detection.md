# TaCZ 玩家弹道命中链

> 本页记录当前依赖版本中 TaCZ 的服务器命中链，以及 KINETIC 在服务端姿态、候选和子弹起点上的接入。TaCZ 使用独立的 `EntityUtil` / `HitboxHelper`，不经过通用 [ProjectileUtil 玩家命中形状](projectile-hit-detection.md)。产品边界见 [BC.tacz-player-bullet-model-hitbox](../../product-decisions/decisions/visual-gameplay-boundary.md#bctacz-player-bullet-model-hitbox)。

## 依赖版本

构建固定使用官方发行 **1.2.0-hotfix**（Modrinth 版本 ID `4yAbMXbz`，Minecraft 1.20.1 Forge；对应 CurseForge 文件 `9623132`），构建坐标 `maven.modrinth:timeless-and-classics-zero:1.2.0-hotfix`（SHA-1 `32af2ec6ca6d30678e29fa8e632c35123a2971ac`）。`EntityKineticBullet`、`EntityUtil`、`HitboxHelper` 和 `TacHitResult` 是 TaCZ 内部实现，不是稳定 API；适配结论只对这个构件负责。

## TaCZ 原调用链

`EntityKineticBullet.onBulletTick()` 先用方块检测裁剪本 tick 的子弹线段，再按穿透和爆炸标记选择单目标 `EntityUtil.findEntityOnPath` 或多目标 `findEntitiesOnPath`。两条查询都以子弹当前 AABB `expandTowards(deltaMovement).inflate(1.0)` 收集候选，候选谓词要求实体可拾取且非旁观者；`getHitResult` 再排除伤害忽略名单、按配置排除队伍友伤，并用 `HitboxHelper.getFixedBoundingBox` 的 AABB 与线段求交。非玩家目标的爆头继续由 TaCZ 的头部 AABB 配置或眼高 ±0.25 格判定。

开启延迟补偿时，TaCZ 在服务端玩家 tick `END` 记录历史 AABB 与速度：位置队列只保留最近两项，速度由队首与队尾位置差计算；历史箱和速度队列按 `ServerHitboxLatencyMaxSaveMs` 保留（默认 20 tick）。射手和目标均为 `ServerPlayer` 时，TaCZ 按 `floor(latencyMs × 20 / 1000 + 0.5)` 取历史下标并夹到现存范围。徒步服务器玩家的 AABB 在当前非蹲伏条件下向上扩 `1/16` 格，再沿所选位移扩张，最后整体平移 `(ServerHitboxOffset − 5) × displacement`（默认系数 `−2`）；骑乘及其他目标有单独分支。

## KINETIC 接入

### 子弹起点

`TaczBulletSpawnMixin` 注入 `EntityKineticBullet` 的完整构造器（`@At("TAIL")`、`require = 0`）。TaCZ 原构造器把实体放在 `xOld + (x − xOld) / 2`、`yOld + (y − yOld) / 2 + eyeHeight`、`zOld + (z − zOld) / 2` 的半 tick 旧位置；移动中射击会因此从身体侧后方出弹，往右走时看起来是从左侧发出。Mixin 将实体位置和私有 `startPos` 都改为 `TaczBulletSpawn.currentEyePosition(shooter)`（当前坐标 + 当前眼高）。TaCZ 的两个公开构造器都链到该完整构造器，方向仍由 TaCZ 原有的 `shootFromRotation` 按服务端当前 `yRot`/`xRot` 计算。

### 玩家姿态历史

`TaczHitboxHistoryMixin` 不再注入 TaCZ 的 `HitboxHelper.onPlayerTick`；它只在 TaCZ 可选适配加载时注册枪械动画提供者、按 `SAVE_TICK` 冻结 KINETIC 历史容量，并在 `onPlayerLoggedOut` 清理 KINETIC 历史。KINETIC 的姿态历史完全独立：TaCZ 适配提供者存在时，`PlayerHitPoseClock` 才在 **END LOWEST**（ParCool 等模组写完 `Pose` 之后）调用 `PlayerPoseHistory.recordCurrent`，用最终服务端状态生成样本；无 TaCZ 时只维护通用命中所需的动画时钟，不构造历史样本。每 tick 只做一次姿态分类（不再先 `observe` 再采样），历史样本在一个构造调用内完成速度计算，不支持的姿态跳过枪械、模型目录与鞘翅求值但保留时钟推进；位置、AABB、速度为 KINETIC 自己该 tick 的最终值（速度取相邻 KINETIC 样本的位置差，首个样本为 0）。它不保存或核对 TaCZ 的 AABB/速度历史，也不再为 TaCZ 的历史长度补 `UNSUPPORTED` 占位。动画时钟键使用整数编码，不再每 tick 拼接字符串。死亡、旁观、登出和 `PlayerEvent.Clone` 都清空历史；服务端重生复用实体 id 时，新玩家从空历史开始，从当前姿态重建。每个样本是服务端可验证的 `HitPoseSample`：tick、位置、速度、身体朝向、渲染朝向（爬梯时由梯子 `FACING` 覆盖）、头部相对朝向、俯仰、姿态、模型 ID、主枪械动画、主频道动画时间、移动/疾跑/潜行标志、一次性枪械覆盖动画与时间、该 tick 的 AABB，以及鞘翅样本的服务端重建翼角/二阶弹簧值。历史样本只由服务端玩家 tick 状态生成，不上传客户端骨骼或 hitbox；`PlayerPoseHistory` 的 map 使用弱引用键和同步包装，样本按键所在服务端线程写入。

### 命中重算

`TaczEntityUtilMixin` 以 `@Pseudo` / `require = 0` 接入 `EntityUtil.findEntityOnPath` 和 `findEntitiesOnPath` 的 `TAIL`，交由 `TaczHitResolver`：

- **样本帧**：目标与射手都是 `ServerPlayer` 且延迟修正开启时，按与 TaCZ 相同的 ping 数字取 KINETIC 自己的姿态样本；不读取 TaCZ 的私有 AABB/速度历史，也不做六边界对账，更不因为对不上就整发退回原版 AABB。历史样本可用就使用它，形状原点施加与 TaCZ 相同的 `(ServerHitboxOffset − 5) × velocity` 平移；历史样本缺失或姿态不支持但当前玩家姿态受支持时，用当前服务端样本兜底（不叠历史速度位移，用当前 AABB 守卫）；延迟修正关闭或非双 `ServerPlayer` 时使用当前样本并保持 TaCZ 的位移补偿，守卫改用该样本自己的 AABB。目标骑乘时仍不接管。
- **候选**：只查玩家候选，粗筛盒为子弹 AABB `expandTowards(deltaMovement)` 再膨胀 `2 + min(16, 0.8 × ping)` 格；超过 `96` 个候选时整发放弃接管。候选过滤镜像当前 TaCZ 字节码：`isPickable`、非旁观者、排除射手；单目标跳过 `isPassengerOfSameVehicle`，多目标只跳过 `owner.getVehicle()` 本身并额外要求 `isAlive`（与 `findEntitiesOnPath` 的结果条件一致），`EntityUtil.isBulletDamageIgnored` 与 `IGNORE_TEAM_FRIENDLY_FIRE` 队伍规则保持相同。
- **求值**：用 `HitPoseFactory` 按同一历史样本生成逐立方体 `HitRig`，同一发内按玩家缓存；`raycastSample` 的命中点换算回世界坐标，命中分区决定 `EntityResult` 的 headshot 布尔值。形状求交先按该样本自己的 AABB 做世界起点守卫（历史样本和当前兜底相同）；起点在该守卫盒内时与原版 `clip` 一样判空。基础骨架/基础动画求值失败（rig 不可用）和“rig 正常但射线没打到”严格区分：前者回退 TaCZ 原结果，后者才删去该玩家的 AABB 命中。
- **单目标**：原结果是玩家时用同一模型样本复核。模型未命中（或被过滤掉）后，按 TaCZ 同样的候选盒、过滤与固定 AABB 窄相补查同一线段后方的非玩家目标；模型命中仍有效但其命中点被推远到原 AABB 之外时，也补查非玩家并统一按距离选最近者（不能越过原 AABB 后方的真实目标继续命中玩家）。原结果不存在时按模型命中最近者补入。原样本不可用时优先保留原结果，除非另一名玩家的可用模型命中更近；候选超预算或任意异常保留原结果。
- **多目标**：复制原表，逐项重算玩家并删掉模型未命中项，补入候选中的模型存活命中，保留非玩家项，再按命中距离对结果稳定排序；没有变化时返回原表，避免半改状态。候选预算超限时仍先按多目标过滤丢弃 GD656Peek 绕过的玩家结果，再回退原表。
- **开关**：`HitShapeToggle.disabled` 为真时两个注入点直接放行；诊断字符串只在 `HitShapeProbe.enabled` 时写入，异常按一次告警并保留 TaCZ 结果。

### 服务端姿态求值

`HitPoseFactory` 用内置玩家骨架构建形状；模型 ID 来自玩家模型能力与服务器模型目录的 `ModelSelectionService.displayId` 结果。玩家当前选中的是非内置模型时，命中形状仍按内置默认 Steve（`misc/2_steve`）近似，不再在 `supportedPose` 中判为 `UNSUPPORTED` 而退回 TaCZ 原 AABB；这是命中形状近似，不改变模型渲染，也不扩大产品支持的模型范围。动画和几何从模组内置资源读取，不依赖客户端当前渲染帧：

- **支持姿态**：站姿（`Pose.STANDING`、`onGround`、高度约 1.8）；蹲姿（`Pose.CROUCHING`、`onGround`、高度约 1.5）；卧姿（`Pose.SWIMMING`、非 `isSwimming`、非乘客，且当前与最近 40 tick 都未检测到高速水平位移）；鞘翅（`Pose.FALL_FLYING` 且 `isFallFlying`）；爬梯（`onClimbable`，但慢速爬行/攀爬、真实游泳、激流和睡眠等按客户端同档顺序优先）。宁可投回 AABB 也不把滑铲或优先级不匹配的姿态误判成匍匐/鞘翅/爬梯。空中/跳跃、真实游泳、创造飞行、激流旋转、睡眠、死亡与其余姿态均判为不支持。
- **基础动画**：站立静止 `idle`、行走 `walk`、疾跑 `run`；蹲伏静止 `sneaking`、移动 `sneak`；卧姿静止 `climbing`、移动 `climb`；鞘翅循环 `elytra_fly`；爬梯按垂直速度选 `ladder_up`/`ladder_stillness`/`ladder_down`（垂直速度沿用客户端 `20 × (y − yo)` 的 float 符号）。卧姿几何已包含动画 Root 的放平变换，不再额外套用旧静态 `ProneTransform`。
- **时间轴**：`PlayerHitPoseClock` 在每个服务端玩家 tick 的 **END LOWEST** 记录主频道状态键，键含卧姿移动、爬梯上/停/下与鞘翅，变化时重置起始 tick；求值时用 `(tickCount − start)/20` 秒。放在 LOWEST 是因为 ParCool 等模组会在 END 普通优先级才写 `Pose.SWIMMING`；若时钟先读，移动爬行的状态键会每 tick 被 tick 中途的站姿重置、动画时间恒为 0，卧姿模型停在首帧而客户端继续播放。旧实现把 `walkAnimation.position()`（累计步幅）直接当作动画秒数，跑/走/爬的固定时长动画会与实际画面错相；该值只保留给旧测试。该时钟不复制客户端 2 tick 过渡混合与网络延迟。
- **鞘翅变量与爬梯朝向**：`elytra_fly` 使用的 `kinetic.elytra_rot_z` 和 `second_order('鞘翅yaw'/'鞘翅pitch', ...)` 由 `PlayerElytraPoseTracker` 按服务端状态重建并随样本保存。它把客户端逐渲染帧的一阶翼角滤波等效为每 tick 3 帧（假定 60 FPS），二阶弹簧使用客户端 `frequency=1, coefficient=0.8, response=0` 的固定 50ms 步长；FPS、首帧弹簧初态与过渡相位不能精确复制。爬梯时渲染朝向由 `getLastClimbablePos` 方块 `FACING` 的反方向覆盖，动画变量与 GD 侧倾仍用 `bodyYaw`。
- **枪械叠加**：`TaczGunPoseProvider` 先按客户端主枪械频道选 `tac:hold:` / `tac:aim:` / `tac:run:` / `tac:climbing:` / `tac:climb:`（鞘翅/爬梯没有对应 `tac:*` 主覆盖时仍按客户端 hold 控制器在模型之上叠持枪姿势），再用 TaCZ 的服务端同步值选一次性覆盖频道：换弹 `tac:reload:`（优先）、近战 `tac:melee:`、开火按姿态/瞄准选 `tac:hold:fire:` / `tac:aim:fire:` / `tac:climbing:fire:`。主频道和覆盖频道分别求值并叠加，与客户端“hold 控制器 + fire 控制器”一致；主频道移动时复用主时钟，覆盖频道按自己的 TaCZ 时间戳推进。开火时间使用 `baseTimestamp + shootTimestamp`（TaCZ 的相对时间戳），换弹/近战使用 `reloadTimestamp`/`meleeTimestamp` 绝对毫秒；覆盖频道按 PLAY_ONCE 夹到末帧。该提供者只在 TaCZ 存在时由 TaCZ mixin 注册，公共命中层不依赖 TaCZ 类型。主/覆盖动画按名查资源，缺失时只跳过该层，基础姿态仍参与求值。
- **枪型/覆盖名**：`pistol` 保留、`rpg` 保留，其余 `rifle`/`smg`/`shotgun`/`sniper`/`dmr`/`mg`/未知类型统一为 `rifle`；按具体枪 id 的覆盖动画（如 `tac:hold$tacz:minigun`）只在当前目标模型/当前层的 `tac.animation.json` 存在这个名字时采用。
- **头部**：服务端 `yBodyRot` 作为身体朝向，`yHeadRot − yBodyRot` 夹到 ±85° 后作为 `kinetic.head_yaw`，`-xRot` 作为 `kinetic.head_pitch`；主模型和枪械叠加都使用同一头部输入。所有动画层结束后，再像客户端 `CustomHumanoidEntity.codeAnimation` 一样把 `headPitch`/`netHeadYaw` 增量加到 `Head` 的最终旋转，避免只有引用 `kinetic.head_yaw` 的动画才转头。
- **可见原点与偏移**：所有形状在渲染 `translate(0, 0.01, 0)` 后求值；蹲姿另加 `-0.125` 世界 Y。GD656Peek 侧倾时蹲伏偏移在侧倾外，模型 `+0.01` 在侧倾内，顺序按实际矩阵实现。
- **缓存**：`HitPoseFactory.rigFor` 按玩家、样本 tick 和包含姿态/模型/身体与渲染朝向/枪动画/动画时间/覆盖动画时间/头部输入/爬梯垂直方向/鞘翅重建值的签名缓存几何。动画资源首次求值时为关键帧通道建立时间索引；后续二分定位，只求值当前样本用到的端点。线性插值和动态表达式仍按每个样本计算。骨骼名称在模板烘焙时索引，每个通道不再重复扫描骨骼。玩家历史采样沿用上文所述的独立服务端路径，不新增网络包。

### GD656Peek 探头

GD656Peek `0.1.1` 自己也有 TaCZ 兼容 Mixin：在 `EntityUtil.getHitResult` 的 `HEAD` 返回 `PeekHitboxGeometry` 的下半身 AABB + 上半身 OBB。它在 KINETIC 的 `findEntityOnPath` / `findEntitiesOnPath` `TAIL` 复核之前运行，因此必须单独处理，否则 KINETIC 会把该结果当作普通 TaCZ 命中再用直立形状否决。当前接入见 [GD656Peek 探头姿态](gd656peek.md)：KINETIC 读取 `PeekServerRuntime.getCurrentAngle`，用与服务端客户端 legacy 渲染相同的整体侧倾仿射求交；GD656Peek 绕开 TaCZ 过滤得到的玩家原结果会在复核前按 `canHit` 丢弃，多目标候选数超过 `96` 的整发回退路径也同样先剔除。保留 KINETIC 的逐骨骼形状，不采用 GD656Peek 的粗上下半身盒作为最终形状。

## 回退与限制

- **仅服务端状态**：形状是服务端按内置资产和玩家状态求值的近似动画几何，不是客户端 GPU 骨骼回读；客户端上传的骨骼矩阵或 hitbox 从不作为权威输入。真实客户端中每个枪械数据包/动画的视觉对应关系尚未实机逐帧验收。
- **支持范围**：玩家目标且姿态为站姿、蹲姿、（非游泳、当前及最近 40 tick 未高速移动的）卧姿、鞘翅或爬梯；模型为内置 `2_steve`/`1_alex`，非内置模型改用内置默认 Steve 近似，不再单独回退。TaCZ 枪种按上述规则归一，未知枪种不会单独触发不可用；没有枪械索引时只按基础动画求值，按枪 id 的覆盖动画仅在资源存在时采用。开火/换弹/近战已有一次性覆盖频道，不再用 hold/aim/climbing 冒充。空中、真实游泳、创造飞行、骑乘、睡眠、其他姿态以及基础形状/基础动画求值失败仍沿用 TaCZ 原 AABB；枪械主/覆盖动画是可选叠加层，缺失时只跳过该层。
- **皮肤层配置**：`serverconfig` 的 `PlayerHitboxOuterSkin`（默认 `false`）选择内层皮肤形状；设为 `true` 时在内层基础上并入 Hat、Jacket、袖子、裤腿和 `UpBody` 外套副本，作为尺寸扩展（内层盒始终保留，内层命中仍有效，不要求先命中外层）。两种层分别缓存并随配置切换重建，手部的 `inflate` 不视为外层叠加层。
- **单目标非玩家后继**：若 TaCZ 单目标原命中是玩家且模型复核未命中，或被模型推远到原 AABB 之后，本层补查同一线段后方最近的非玩家；非玩家沿用 TaCZ 的固定 AABB 与当前 `HeadShotAABBConfigRead`/眼高 ±0.25 爆头规则。原样本不可用时优先保留原结果，除非另一名玩家的可用模型命中更近。
- **候选余量**：为补回延迟期间移出 TaCZ 原粗筛的玩家，候选盒比 TaCZ 的 `inflate(1.0)` 多一个有界历史余量；非玩家目标仍使用 TaCZ 原 AABB，不因该余量获得模型形状。候选超过 `96` 个或余量超上限时保持保守回退。
- **过滤器**：`AmmoConfig` 的伤害忽略和友伤配置按 TaCZ `EntityUtil` 当前字节码镜像；单目标跳过 `isPassengerOfSameVehicle(owner)`，多目标只跳过 `owner.getVehicle()` 本体并保留其他同载具乘客，分别由 `QueryMode.SINGLE` / `MULTI` 驱动。`TaczHitResolver` 的单/多目标回归已直接断言这两个谓词，载具行为不再统一。
- **分区**：玩家 headshot 由模型命中区域的 `HitPart.HEAD` 决定，不复刻 TaCZ 玩家头部配置；非玩家目标沿用 TaCZ 的 `HeadShotAABBConfigRead` 配置盒（无配置才回退眼高 ±0.25），并在服务端自检中验证了自定义配置命中会改变 `EntityResult.isHeadshot()`。
- **时间轴与网络**：`PlayerHitPoseClock` 在 END LOWEST 使用服务端 `tickCount` 与最终状态切换，覆盖 ParCool 等普通优先级 END 姿态；但不复制客户端 GeckoLib 的 2 tick 过渡混合、客户端本地一帧提前量或网络延迟，若其他模组在 LOWEST 之后才改姿态仍不可见。开火/换弹/近战用 TaCZ 服务端时间戳，远端客户端显示该动作的起始时刻仍可能不同。鞘翅的翼角/弹簧还依赖客户端渲染帧率、首帧弹簧初态与独立渲染层更新时序；服务端只在 tick 上近似，不能承诺逐帧一致。必须在真实客户端逐帧画面中确认，当前只有离线与专用服务器几何断言。
- **异常与并发**：任一候选的样本、资产、几何求值或 `EntityResult` 构造抛出异常时，整个相位丢弃并保留 TaCZ 原结果；不会提交半改列表。每查询状态、形状 scratch 和缓存容器已线程隔离/加锁，但同一玩家同一侧的 `HitPoseFactory` builder/rig 仍按游戏线程串行复用，异步读取不在支持范围。
- **不改变**：玩家物理 AABB、移动/阻挡、TaCZ 方块命中、爆炸范围伤害、近战、弹道速度和伤害数值。KINETIC 不改变 TaCZ 的候选谓词之外的过滤结果；候选补充仅限玩家模型形状。

## 自检与证据

`KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1` 的 Forge 专用服务器自检（TaCZ `1.2.0-hotfix`）当前为 `TOTAL=448 FAIL=0`（其中含非内置模型近似 2 项与重生回归 5 项；重生回归验证死亡后 KINETIC 历史清空、新玩家不继承死亡样本、ping=1 下当前卧姿命中脚尖，以及 TaCZ 旧路径打不到新位置）。其中 TaCZ 段包括：

- 四个运行期反射断言：`TaczBulletSpawnMixin`、`TaczHitboxHistoryMixin`、`TaczEntityUtilMixin` 的 handler 已合并到目标类，且枪械动画提供者已注册。
- 真实持枪姿态：用真实 TaCZ 枪械索引与 `IGun` 枪弹栈覆盖 `m4a1`、`m1911`、`rpg7`、`hk_mp5a5`、`aa12`、`m700`、`m1866`、`m249`、`minigun` 九把枪，分别在站立、行走、奔跑、趴下、趴下移动下检查 `PlayerPoseHistory.live` 枪械动画、内/外层形状构建与真实 `EntityUtil.findEntityOnPath` 命中；断言命中不走 AABB 回退、外层帽檐带只在外层命中、历史样本保持同一动画。`smg`/`shotgun`/`sniper`/`dmr`/`mg` 必须归一为 `rifle`；`minigun` 必须选中 `tac:*$tacz:minigun` 覆盖动画而不是通用步枪姿势。
- 真实 TaCZ 子弹构造器：取已加载枪械索引（自检中为 `tacz:qr_24`），设置 `xOld=0.5`、当前位置 `x=1.0`，调用 `ModernKineticGunScriptAPI` 使用的公开 9 参构造器；断言实体位置与私有 `startPos` 都是当前眼位 `(1.0, 101.62, 0.5)`，而不是 TaCZ 原半 tick 位置 `0.75`。
- 单目标/多目标静止缝隙否决、中心命中、候选补充、稳定排序、旁观者排除；单目标在形状把玩家命中推远后改判更近的非玩家，非玩家命中读取自定义 `HeadShotAABBConfigRead` 并返回 `isHeadshot=true`，以及单/多目标对同载具乘客的不同过滤谓词。
- 服务端一次性枪械覆盖：写入 TaCZ 同步冷却/换弹状态与 shooter 时间戳，断言主频道仍为 `tac:hold:rifle` 时，开火选择 `tac:hold:fire:rifle` 且时间为 0.02s，换弹优先选 `tac:reload:rifle` 且时间为 0.202s，换弹结束后近战选 `tac:melee:rifle`；主频道/覆盖层不互相冒充。
- 通用边缘路径新增蹲姿中心命中、蹲姿命中点来自模型后缘、`PlayerHitPoseClock` 进入移动/推进 10 tick/停下三段计时断言。
- 鞘翅/爬梯：分类为 `ELYTRA`/`LADDER`，模型在 vanilla AABB 外命中（鞘翅射线在翼盒外侧、爬梯射线在手臂一侧，vanilla clip 同时落空），鞘翅样本带服务端重建翼角，梯子朝北时 `renderYaw=bodyYaw=0`、朝东时 `bodyYaw=0` 而 `renderYaw=90`。
- 服务端配置 `PlayerHitboxOuterSkin`：`false` 时 35 盒、`true` 时 46 盒（2_steve 站姿，外层盒包含全部内层盒），外层帽子顶部从 2.0 抬到 2.03125；内层中心射线在两种模式都命中，帽子带仅外层命中，切回内层后缓存刷新。
- 真实位置差构造的 ping=1 历史样本：三帧移动样本与 TaCZ `getVelocity`/`getBoundingBox` 一致，四个水平方向都能在历史样本位置补命中；不使用 `setDeltaMovement` 伪造速度。
- 卧姿腿超出 AABB 的补命中、卧姿头端/脚端 `HEAD`/`BODY` 分区。
- ParCool 式 END 延时趴姿：在真实 `EVENT_BUS` 注册一个晚于 TaCZ/KINETIC 普通监听的 NORMAL 监听器，在样本快照之后才设 `Pose.SWIMMING`；断言 END LOWEST 的样本仍为卧姿、移动卧姿动画时间跨 tick 推进、TaCZ 历史路径在 AABB 外的脚尖/腿段命中（原版与 TaCZ 快照 AABB 均落空）。该用例同时守护采集时序和动画时钟，不依赖客户端。

单元测试覆盖 `HitPoseFactoryTest`（站姿/蹲伏/卧姿/鞘翅/爬梯、头部转动与最终 Head 后处理、胸段侧弯、四向身体朝向、移动卧姿、鞘翅翼角/弹簧/循环时间、爬梯三态/循环、动画时间、渲染偏移、PLAY_ONCE 夹帧、TaCZ 枪型归一/按枪 id 覆盖/主覆盖频道选择、可选枪械层缺失时基础姿态仍可用）、`ProjectilePlayerHitQueryTest`（守卫盒、`+0.01` 偏移、蹲姿 `-0.125`、renderYaw 与 bodyYaw 分离、GD 侧倾顺序）和 `PlayerElytraPoseTrackerTest`（60 FPS 翼角滤波、二阶弹簧与目标分支）。本轮（2027-01-01）复跑：带 TaCZ 专用自检为 `TOTAL=448 FAIL=0`，无 TaCZ 同一自检为 `TOTAL=100 FAIL=0`（日志确认跳过 TaCZ 断言且无类加载错误，验证可选依赖隔离）；定向单元测试 `HitPoseFactoryTest`、`ProneHitboxRegressionTest`、`TaczBulletSpawnTest`、`ProjectilePlayerHitQueryTest`、`HitRigRaySemanticsTest` 通过。按用户要求未复跑布娃娃等无关测试；全量单元测试本轮未重新计数。GD656Peek、LR 本次未复跑；历史 GD656Peek 记录不能替代当前基线复跑。这些是可重复的离线/专用服务器结果，不是真实客户端开枪、伤害结算或 GPU 视觉验收；没有启动 Minecraft 客户端。

## 多帧动画受击箱审查图

以下图由 `TaczHitPoseFigure` / `TaczHitPoseGifFrames` 直接调用生产 `HitPoseFactory.build` 离线渲染，不读取客户端骨骼；每帧取同一个服务端动画样本，所有默认图都使用内层皮肤边界。图例：**灰色实体面=模型网格；橙色粗线=HEAD 受击盒；青色细线=BODY 受击盒；浅灰参考框=只用于锁定取景的固定边界，不是受击箱**。每帧底部印有相位、可见盒数量、盒总数和 HEAD/BODY 数量；`15/35` 是内层默认，`17/46` 是外层配置。

完整循环 GIF：

- [行走持枪（20 帧，1.0s 循环）](../../status/figures/tacz-hit-walk.gif)
- [疾跑持枪（16 帧，约 0.64s 循环）](../../status/figures/tacz-hit-run.gif)
- [四向行走持枪（40 帧，yaw 0/90/180/270）](../../status/figures/tacz-hit-four-directions.gif)
- [站立持枪转头（40 帧，2.0s 左右转头）](../../status/figures/tacz-hit-stand-turn.gif)
- [卧姿胸段侧弯（40 帧，2.0s 左右侧弯）](../../status/figures/tacz-hit-prone-bend.gif)
- [卧姿爬行持枪（20 帧，1.0s 循环）](../../status/figures/tacz-hit-prone-crawl.gif)

多帧静态对照：

- [内层皮肤 / 外层皮肤并排对照](../../status/figures/tacz-hit-layers.png)：左列内层默认，右列 `PlayerHitboxOuterSkin=true` 外层叠加；同一姿态、同一相机。
- [行走/疾跑持枪六帧](../../status/figures/tacz-hit-locomotion.png)
- [四向行走持枪两相位](../../status/figures/tacz-hit-four-directions.png)
- [站立持枪/瞄准转头三视角](../../status/figures/tacz-hit-standing.png)
- [卧姿胸段侧弯/爬行六帧](../../status/figures/tacz-hit-prone.png)

这些图是离线几何核对，不替代真实客户端画面、伤害结算或 GPU 视觉验收；图中盒与模型直接来自同一个 `HitRig` 求值，因此可以看到模型的肢体与头部盒同步移动。

### 真实玩家皮肤离线审查

`analysis/hitbox/tacz_textured_hitbox_render.py` 用同一套内置主/枪械动画和 `PerBoneBoxes` 形状规则，在用户提供的 64×64 真实皮肤（标准 4px 手臂、内层皮肤 + 外层叠加层）上离线渲染内置 `2_steve`。图例与灰模图一致：贴图模型=真实皮肤，橙色粗线=HEAD 受击盒，青色细线=BODY 受击盒；只画当前朝前可见盒的边。默认内层图可以同时看到可见的外套/头发叠在受击盒之外，这是默认内层边界的预期结果；对照图左列隐藏外层，仅用于单独核对内层皮肤与内层盒是否贴合。

- [真实皮肤四视图（无受击盒）](../../status/figures/tacz-skin-model.png)
- [六个常见动作的默认内层多帧图](../../status/figures/tacz-skin-actions.png)
- [真实皮肤内层/外层对照](../../status/figures/tacz-skin-layers.png)
- [真实皮肤行走 GIF](../../status/figures/tacz-skin-walk.gif)、[疾跑](../../status/figures/tacz-skin-run.gif)、[站立转头](../../status/figures/tacz-skin-stand-turn.gif)、[卧姿胸段侧弯](../../status/figures/tacz-skin-prone-bend.gif)、[卧姿爬行](../../status/figures/tacz-skin-prone-crawl.gif)、[四向行走](../../status/figures/tacz-skin-four-directions.gif)

审查工具首轮曾把盒边误用骨骼局部坐标绘制，盒体因而保持直立；最终图使用姿态后的世界角点，和生产 `HitPoseFactory` 的盒体求值一致。外层配置仍是向内层并入叠加层、扩大可命中体积，内层命中继续有效。

复现（需要 64×64、标准 4px 手臂的皮肤 PNG；用户提供的样本未纳入仓库）：

```bash
python3 analysis/hitbox/tacz_textured_hitbox_render.py --skin /path/to/skin.png --size 512
python3 analysis/hitbox/tacz_textured_hitbox_render.py --skin /path/to/skin.png --size 384 --gif-frames
python3 analysis/hitbox/make_tacz_skin_gifs.py --skin /path/to/skin.png
```

### 鞘翅与爬梯动画的真实皮肤渲染

`analysis/hitbox/make_elytra_ladder_gifs.py` 使用同一份 64×64 皮肤和内置 `elytra_fly` / `ladder_up` / `ladder_stillness` / `ladder_down` 资产，逐帧输出模型与真实逐立方体受击盒。鞘翅帧先按服务端 `PlayerElytraPoseTracker` 的 60 FPS 一阶等效、固定 50ms 二阶步长重建翼角与 `鞘翅yaw`/`鞘翅pitch`，并应用生产 `HitPoseFactory` 的最终 Head 后处理；爬梯帧展示上/停/下三态。每帧左半为默认内层受击盒，右半为 `PlayerHitboxOuterSkin=true` 外层扩展，模型本身都显示完整真实皮肤。橙色线=HEAD 受击盒，青色线=BODY 受击盒；这是离线纹理诊断渲染，不是 Minecraft 客户端实机截图，也未读取客户端骨骼。

- [鞘翅飞行与受击箱（40 帧，2.0s 循环）](../../status/figures/kinetic-hitbox-elytra.gif)
- [爬梯上/停/下与受击箱（80 帧，4.0s）](../../status/figures/kinetic-hitbox-ladder.gif)
- [鞘翅 + 爬梯合集（120 帧）](../../status/figures/kinetic-hitbox-elytra-ladder.gif)

复现：

```bash
python3 analysis/hitbox/make_elytra_ladder_gifs.py --actions elytra ladder
```

## 版本边界

TaCZ 内部类与注入点随版本变化。后续若扩大适配范围，必须针对构建实际固定的 `1.2.0-hotfix` 构件核对构造器、候选收集、历史样本、命中点、headshot 与伤害循环，并在缺少 TaCZ 时验证 Mixin 不加载和回退；只通过另一 TaCZ 版本的编译或离线检查不能证明兼容。构建把 TaCZ 作为可选依赖，不打包其类；Zarith/Jolt 由 Ragdollified 侧另行提供，与 TaCZ 命中链独立。

## 装死目标与行动锁

装死玩家仍可能被 TaCZ 单/多目标与延迟模式命中；其 `PLAY_DEAD` 样本使用服务端 15 刚体 OBB，TaCZ 延迟样本按 tick 查询 `PlayDeadService.rigAt`，静止后仍取最后权威姿态。装死期间服务端取消非 `kinetic` 的 C2S 自定义负载（含 `tacz:network`），客户端取消本地 TaCZ 开火/换弹/近战事件；已预约的近战与换弹 tick 由可选服务器 mixin 暂停。伤害/击退仍走原版 `hurt`/`KnockBack`，不取消 TaCZ 弹道。详见[ragdoll](ragdoll.md#玩家装死服务端权威独立于死亡)与[play-dead 决策](../../product-decisions/decisions/play-dead.md)。
