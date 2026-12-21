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

`TaczHitboxHistoryMixin` 在 `HitboxHelper.onPlayerTick` 的 `TAIL`、即 TaCZ 更新完自己的三个历史队列后调用 `PlayerPoseHistory.capture`，并用与 TaCZ 相同的 `SAVE_TICK` 设置容量；`onPlayerLoggedOut` 同步清理，死亡状态也清空。每个样本是服务端可验证的 `HitPoseSample`：tick、位置、速度、身体朝向、头部相对朝向、俯仰、姿态、模型 ID、持枪动画、步态相位、移动/疾跑/潜行标志。历史样本只由服务端玩家 tick 状态生成，不上传客户端骨骼或 hitbox。

### 命中重算

`TaczEntityUtilMixin` 以 `@Pseudo` / `require = 0` 接入 `EntityUtil.findEntityOnPath` 和 `findEntitiesOnPath` 的 `TAIL`，交由 `TaczHitResolver`：

- **样本帧**：目标与射手都是 `ServerPlayer` 且延迟修正开启时，按与 TaCZ 相同的 ping 下标取姿态样本，并核对 `HitboxHelper.getVelocity` 与 `getBoundingBox` 的对应值；不一致、样本缺失、目标骑乘或姿态不受支持时返回 `null`，保留 TaCZ 原结果。否则使用当前实时姿态。玩家目标的形状原点再施加与 TaCZ 相同的 `(ServerHitboxOffset − 5) × velocity` 平移。
- **候选**：只查玩家候选，粗筛盒为子弹 AABB `expandTowards(deltaMovement)` 再膨胀 `2 + min(16, 0.8 × ping)` 格；超过 `96` 个候选时整发放弃接管。候选过滤镜像 TaCZ：`isPickable`、非旁观者、存活、排除射手/同载具、`EntityUtil.isBulletDamageIgnored`、`IGNORE_TEAM_FRIENDLY_FIRE` 队伍规则。
- **求值**：用 `HitPoseFactory` 按同一历史样本生成逐立方体 `HitRig`，同一发内按玩家缓存；`raycastSample` 的命中点换算回世界坐标，命中分区决定 `EntityResult` 的 headshot 布尔值。动画/资源求值失败（rig 不可用）和“rig 正常但射线没打到”严格区分：前者整组回退 TaCZ 原结果，后者才删去该玩家的 AABB 命中。
- **单目标**：原结果是玩家时用同一模型样本复核；模型确实未命中（或被过滤掉）时，按 TaCZ 同样的候选盒、过滤与固定 AABB 窄相补查同一线段后方的非玩家目标，并与其他更近的玩家模型命中比较距离；原结果不存在时按模型命中最近者补入。原结果或候选不可用、候选超预算或任意异常都保留原结果。
- **多目标**：复制原表，逐项重算玩家并删掉模型未命中项，补入候选中的模型命中，保留非玩家项，再按命中距离对结果稳定排序；没有变化时返回原表，避免半改状态。
- **开关**：`HitShapeToggle.disabled` 为真时两个注入点直接放行；诊断字符串只在 `HitShapeProbe.enabled` 时写入，异常按一次告警并保留 TaCZ 结果。

### 服务端姿态求值

`HitPoseFactory` 只对内置玩家模型 `misc/2_steve` 与 `misc/1_alex` 构建形状；模型 ID 来自玩家模型能力与服务器模型目录的 `ModelSelectionService.displayId` 结果，未知或非内置玩家模型在 `supportedPose` 中直接判为 `UNSUPPORTED`，退回 TaCZ 原 AABB，不套用中性 Steve。动画和几何从模组内置资源读取，不依赖客户端当前渲染帧：

- 基础动画：站立静止 `idle`、行走 `walk`、疾跑 `run`、卧姿 `climbing`。卧姿几何已包含动画 Root 的放平变换，不再额外套用旧静态 `ProneTransform`。
- 持枪叠加：`TaczGunPoseProvider` 根据主手枪械、瞄准进度、疾跑和卧姿选择 `tac:hold:`、`tac:aim:`、`tac:run:`、`tac:climbing:` 或 `tac:climb:` 前缀。枪型后缀与客户端 `TacCompatInner.getGunTypeAnimation` 同规则：`pistol` 保留、`rpg` 保留，其余 `rifle`/`smg`/`shotgun`/`sniper`/`dmr`/`mg`/未知类型统一为 `rifle`，避免服务端拼出 `tac:hold:smg` 等不存在的动画而把整组形状判为不可用并退回 TaCZ AABB。内置 `tac.animation.json` 存在按具体枪 id 的覆盖动画时（如 `tac:hold$tacz:minigun`），且当前目标模型资源确实包含该名字，则优先选用该覆盖名，与客户端 `ConditionTAC` 一致；不存在时回到枪型动画。该提供者只在 TaCZ 存在时由 TaCZ mixin 注册，公共命中层不依赖 TaCZ 类型。
- 头部：服务端 `yBodyRot` 作为身体朝向，`yHeadRot − yBodyRot` 夹到 ±85° 后作为 `kinetic.head_yaw`，`-xRot` 作为 `kinetic.head_pitch`；主模型和枪械叠加都使用同一头部输入。姿态表达式支持比较、条件、`!`、`math.*` 与头部/潜行查询，未知表达式使 rig 不可用而不是猜值。
- 缓存：`HitPoseFactory.rigFor` 按玩家、样本 tick 和包含姿态/模型/枪动画/步态相位/头部输入的签名缓存几何；`PlayerPoseHistory` 每玩家最多保留与 TaCZ 相同数量的样本。每 tick 的样本采集中在 TaCZ 延迟修正开启且 TaCZ 自己的 `HitboxHelper` 更新时才发生，没有新增网络包。

### GD656Peek 探头

GD656Peek `0.1.1` 自己也有 TaCZ 兼容 Mixin：在 `EntityUtil.getHitResult` 的 `HEAD` 返回 `PeekHitboxGeometry` 的下半身 AABB + 上半身 OBB。它在 KINETIC 的 `findEntityOnPath` / `findEntitiesOnPath` `TAIL` 复核之前运行，因此必须单独处理，否则 KINETIC 会把该结果当作普通 TaCZ 命中再用直立形状否决。当前接入见 [GD656Peek 探头姿态](gd656peek.md)：KINETIC 读取 `PeekServerRuntime.getCurrentAngle`，用与服务端客户端 legacy 渲染相同的整体侧倾仿射求交；GD656Peek 绕开 TaCZ 过滤得到的玩家原结果会在复核前按 `canHit` 丢弃，多目标候选数超过 `96` 的整发回退路径也同样先剔除。保留 KINETIC 的逐骨骼形状，不采用 GD656Peek 的粗上下半身盒作为最终形状。

## 回退与限制

- **仅服务端状态**：形状是服务端按内置资产和玩家状态求值的近似动画几何，不是客户端 GPU 骨骼回读；客户端上传的骨骼矩阵或 hitbox 从不作为权威输入。真实客户端中每个枪械数据包/动画的视觉对应关系尚未实机逐帧验收。
- **支持范围**：玩家目标且模型为内置 `2_steve`/`1_alex`、姿态为站姿（含头部转动、行走、疾跑、持枪叠加）或卧姿（`Pose.SWIMMING`、非游泳且非鞘翅飞行）。TaCZ 枪种均按上节规则归一，未知枪种不会单独触发不可用；没有枪械索引时只按基础动画求值，按枪 id 的覆盖动画仅在资源存在时采用。潜行、骑乘、游泳、鞘翅、其他姿态、非内置玩家模型以及形状/资源/动画求值失败仍沿用 TaCZ 原 AABB；这些姿态没有 KINETIC 形状保证。开火/换弹中的枪械动画不在服务端姿态范围，服务端仍以 hold/aim/climbing 非开火叠加入账。
- **皮肤层配置**：`serverconfig` 的 `PlayerHitboxOuterSkin`（默认 `false`）选择内层皮肤形状；设为 `true` 时在内层基础上并入 Hat、Jacket、袖子、裤腿和 `UpBody` 外套副本，作为尺寸扩展（内层盒始终保留，内层命中仍有效，不要求先命中外层）。两种层分别缓存并随配置切换重建，手部的 `inflate` 不视为外层叠加层。
- **单目标非玩家后继**：若 TaCZ 单目标原命中是玩家且模型复核未命中，本层补查同一线段后方的非玩家目标；非玩家仍沿用 TaCZ 的固定 AABB 与爆头分区，只补回被玩家目标否决一起丢掉的后继。
- **候选余量**：为补回延迟期间移出 TaCZ 原粗筛的玩家，候选盒比 TaCZ 的 `inflate(1.0)` 多一个有界历史余量；非玩家目标仍使用 TaCZ 原 AABB，不因该余量获得模型形状。候选超过 `96` 个或余量超上限时保持保守回退。
- **过滤器差异**：`AmmoConfig` 的伤害忽略和友伤配置按 TaCZ `EntityUtil` 当前字节码镜像；`TaczHitResolver` 对所有候选统一使用同载具排除，未逐一复刻 TaCZ 单/多目标在载具分支上的细微差异。
- **分区**：headshot 由模型命中区域的 `HitPart.HEAD` 决定，不复用 TaCZ 按实体类型配置的 `HeadShotAABBConfigRead` 头部盒；非玩家目标完全沿用 TaCZ 分区与伤害流程。
- **异常**：任一候选的样本、资产、几何求值或 `EntityResult` 构造抛出异常时，整个相位丢弃并保留 TaCZ 原结果；不会提交半改列表。
- **不改变**：玩家物理 AABB、移动/阻挡、TaCZ 方块命中、爆炸范围伤害、近战、弹道速度和伤害数值。KINETIC 不改变 TaCZ 的候选谓词之外的过滤结果；候选补充仅限玩家模型形状。

## 自检与证据

`KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1` 的 Forge 专用服务器自检（TaCZ `1.2.0-hotfix`）当前为 `TOTAL=405 FAIL=0`。其中 TaCZ 段包括：

- 四个运行期反射断言：`TaczBulletSpawnMixin`、`TaczHitboxHistoryMixin`、`TaczEntityUtilMixin` 的 handler 已合并到目标类，且枪械动画提供者已注册。
- 真实持枪姿态：用真实 TaCZ 枪械索引与 `IGun` 枪弹栈覆盖 `m4a1`、`m1911`、`rpg7`、`hk_mp5a5`、`aa12`、`m700`、`m1866`、`m249`、`minigun` 九把枪，分别在站立、行走、奔跑、趴下、趴下移动下检查 `PlayerPoseHistory.live` 枪械动画、内/外层形状构建与真实 `EntityUtil.findEntityOnPath` 命中；断言命中不走 AABB 回退、外层帽檐带只在外层命中、历史样本保持同一动画。`smg`/`shotgun`/`sniper`/`dmr`/`mg` 必须归一为 `rifle`；`minigun` 必须选中 `tac:*$tacz:minigun` 覆盖动画而不是通用步枪姿势。
- 真实 TaCZ 子弹构造器：取已加载枪械索引（自检中为 `tacz:qr_24`），设置 `xOld=0.5`、当前位置 `x=1.0`，调用 `ModernKineticGunScriptAPI` 使用的公开 9 参构造器；断言实体位置与私有 `startPos` 都是当前眼位 `(1.0, 101.62, 0.5)`，而不是 TaCZ 原半 tick 位置 `0.75`。
- 单目标/多目标静止缝隙否决、中心命中、候选补充、稳定排序、旁观者排除。
- 服务端配置 `PlayerHitboxOuterSkin`：`false` 时 35 盒、`true` 时 46 盒（2_steve 站姿，外层盒包含全部内层盒），外层帽子顶部从 2.0 抬到 2.03125；内层中心射线在两种模式都命中，帽子带仅外层命中，切回内层后缓存刷新。
- 真实位置差构造的 ping=1 历史样本：三帧移动样本与 TaCZ `getVelocity`/`getBoundingBox` 一致，四个水平方向都能在历史样本位置补命中；不使用 `setDeltaMovement` 伪造速度。
- 卧姿腿超出 AABB 的补命中、卧姿头端/脚端 `HEAD`/`BODY` 分区。

单元测试覆盖 `HitPoseFactoryTest`（站姿/卧姿、头部转动、胸段侧弯、四向身体朝向、步态相位、旧顶/手臂/卧姿腿夹具、未知模型拒绝、全部 TaCZ 枪型归一及按枪 id 覆盖动画）和 `TaczBulletSpawnTest`（移动与左右平移起点）。全量单元测试为 `1068 tests / 0 failures / 0 errors / 12 skipped`；无 TaCZ 的同一服务器自检为 `TOTAL=81 FAIL=0`，日志确认跳过 TaCZ 断言且无类加载错误，验证可选依赖隔离；GD656Peek 本次未复跑（历史记录为 `TOTAL=405 FAIL=0`，当前基线增删检查后需重跑确认）。这些是可重复的离线/专用服务器结果，不是真实客户端开枪、伤害结算或 GPU 视觉验收；没有启动 Minecraft 客户端。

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

## 版本边界

TaCZ 内部类与注入点随版本变化。后续若扩大适配范围，必须针对构建实际固定的 `1.2.0-hotfix` 构件核对构造器、候选收集、历史样本、命中点、headshot 与伤害循环，并在缺少 TaCZ 时验证 Mixin 不加载和回退；只通过另一 TaCZ 版本的编译或离线检查不能证明兼容。构建把 TaCZ 作为可选依赖，不打包其类；Zarith/Jolt 由 Ragdollified 侧另行提供，与 TaCZ 命中链独立。
