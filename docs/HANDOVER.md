# KINETIC 新对话交接入口（全项目）

> **给下一位 agent：先完整阅读本文件，再开始任务。**
>
> 本文件是面向当前工作区的**操作性交接快照**，不是产品契约，也不是正确性证明。它用来告诉你项目在哪里、代码为什么这样组织、哪些地方已经明确有问题、哪些只是尚未验证，以及如何安全地继续。
>
> **这是内部测试版。问题多、历史包袱重、文档与实现存在漂移，且包含大量 AI 辅助生成代码。不要默认可用于生产、重要存档或公开发布。**
>
> 快照基线：仓库根 `HANDOVER.md` 给出的当前检出，分支 `exp/player-ragdoll`，代码基线提交 `49dafb4`。本文件提交后，最新提交号会变化；先运行 `git status --short --branch` 和 `git log -1 --oneline`，不要机械沿用旧哈希。

---

## 0. 最重要的阅读规则

1. **先读本文件，再按任务读代码。不要无目的地全仓遍历，也不要只凭文档改代码。**
2. **当前源码和可复现运行结果决定“现在实际做了什么”。** 注释、类名、测试名和文档都可能过时；类存在不等于生产路由接通，测试通过不等于真实游戏可用。
3. **产品决策是“应该做什么”的 Root Authority。** 见[产品决策入口](product-decisions/README.md)。实现与产品契约冲突时，不得用实现反向改写契约；涉及改变产品选择时交给 human 仲裁。
4. **标准/Schema/协议定义格式与 wire；架构文档帮助定位职责；状态文档记录支持边界。** 它们都不能替代源码和运行验证。
5. **本文件的问题清单是当前审查所能给出的最佳快照，不是完备性证明。** 新 agent 必须围绕具体任务继续扫描调用方、线程、生命周期、异常路径和真实测试；发现新问题就更新清单。
6. 严格区分：
   - **[缺陷]**：源码可直接确认错误，或有明确失败证据；
   - **[缺口]**：功能未接通、明确不支持或仅有内部实现；
   - **[边界]**：有意的范围限制、降级或协议选择，不应擅自当 bug“修复”；
   - **[风险]**：实现让人担心或验证不足，但尚无证据证明已经出错；
   - **[文档冲突]**：文档之间或文档与源码不一致。
7. 不把 `TODO`、被注释代码、`require = 0`、空 catch 或 `UnsupportedOperationException` 自动判为 bug。只读集合、刻意降级和兼容门面也会使用这些写法；必须结合调用链判断。
8. **不要为了追求“全绿”删除断言、放宽判据或绕过自检退出码。** 先证明测试能在修复前失败、修复后通过。

---

## 1. 项目是什么，为什么存在

KINETIC 是 Minecraft Java Edition `1.20.1` Forge 模组，当前版本标识为 `3.0-dev-forge+mc1.20.1`。当前产品定位是原版风格动画模组：只提供并替换随模组构建发布的 `2_steve` / `1_alex` 两个内置玩家模型及其动画、声音和联动表现；玩家不能添加、导入、选择、导出或分发自定义模型，也不需要支持外部 raw/legacy 模型格式。皮肤类型自动决定宽/细内置模型。

仓库中仍保留大量早期自定义模型平台实现，包括 raw/archive/`.mxc` 解析、模型 catalog、按需分发、授权、exact-connection session 和 legacy importer 等。这些属于待清理或内部迁移代码，**不是当前产品能力或交付承诺**；产品契约以[产品范围](product-decisions/README.md#当前产品范围)为准。

当前产品相关代码与能力包括：

- 内置玩家模型渲染、动画控制器、Molang、骨骼输出与模型声音；
- native 图像、bake / extract / CPU vertex render 能力（仅使用仓库预编译制品）；
- 玩家、TaCZ、ParCool、Quick Skin、Real Camera、Ragdollified 等视觉联动；
- 实验性的逐骨骼投射物命中、玩家布娃娃、相机绑定、受伤外观等功能；
- 玩家/实体动画状态同步及对应的协议路径。

项目正在从旧版“C++ 同时拥有模型业务、同步、加密和渲染”的深耦合架构迁移到“**Java 拥有业务与权威状态，native 只提供可替换计算能力**”。背景和迁移理由见[迁移概览](migration-overview.md)，运行职责见[架构总览](architecture/README.md)与[运行模型](architecture/runtime-model.md)。

当前不是稳定替代品：格式 `0.1.0-unstable`、协议 `0.6.0-unstable`，公开结构和缓存布局未冻结；模型列表 GUI、第一人称、附着 layer、部分模组联动等旧能力尚未完整恢复。

### 1.1 当前工作区事实

| 项 | 当前值 |
|---|---|
| 项目根目录 | 当前仓库根；绝对位置见根 `HANDOVER.md` |
| 当前远端 | `https://github.com/NRGmc/kinetic.git`；以 `git remote -v` 实测为准 |
| 当前分支 | `exp/player-ragdoll` |
| Minecraft / Forge | `1.20.1` / `1.20.1-47.4.3` |
| Java | JDK 17，Gradle toolchain 固定 17 |
| Gradle | wrapper 8.12；`org.gradle.daemon=false` |
| 主 JAR | `build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar` |
| 主 JAR 基线校验 | 18,001,073 字节；SHA-256 `35c89d67ba3b333200af1209d096369df928c208ea73bfb23016f7161a04d1e1`（2026-12-23 鞘翅/爬梯受击箱轮验证构建） |
| 当前 native | 仓库仅跟踪预编译 `kinetic.dll` 和 `libkinetic.so`，没有 C++ 源文件 |
| 独立附属模组 | TaCZ 静态网格 addon（`kinetic_tacz`）已迁出本仓库，单独维护，不等于主模组能力 |
| 休眠代码 | `todo/gun-lod/` 不在 source set，不编译、不打包 |

**不要执行 `docs/build.md` 中旧的私有仓库、代理或 release 推送步骤。** 其中部分发布说明属于旧工作区；推送前必须以当前 `git remote -v` 和用户要求为准。

本交接及导航变更会作为文档交付单独提交，旧 `docs/future/HANDOVER.md` 的删除属于本次替换，不是新 agent 需要恢复的文件。任何时候若 `git status` 非干净，先阅读 diff、确认归属并保护已有工作；不要用 reset/restore/clean 把“看起来旧”的内容清掉，也不要把他人改动混入自己的提交。

---

## 2. 技术地图：先形成问题，再读源码

以下只是导航，不是实现正确性的承诺。详细职责从[架构总览](architecture/README.md)按问题进入，复杂度来源见[复杂度地图](complexity-map/README.md)。

### 2.1 主数据流

```text
模型目录 / raw archive / direct .mxc
  → source discovery 与 capture
  → Java parser / validation / converted storage
  → local catalog 或 exact remote session
  → activation / lease / Ready render target
  → Java controller + Molang + entity state
  → native bake / extract / vertex output
  → Minecraft render adapter / GPU 提交

玩家与实体事实
  → Minecraft 自身权威状态
  → KINETIC reporter / protocol / session
  → 远端投影
  → 动画与模型绑定；不能替代原版位置和生命事实
```

每一阶段成功都不能推出下一阶段成功：目录发现成功不等于转换成功，catalog 可见不等于资源 Ready，协议接收不等于 target 激活，动画求值不等于 native extract 成功，离线渲染不等于真实 GPU 正确。

### 2.2 源码定位表

| 领域 | 主要位置 | 阅读重点 |
|---|---|---|
| 容器与 raw 转换 | `src/main/java/com/kinetic/format/`、`src/main/proto/` | discovery、capture、parser、writer、presence、验证与 schema 是否一致 |
| 模型目录与存储 | `src/main/java/com/kinetic/model/catalog/`、`model/storage/` | 生产 resolver、candidate 发布、缓存身份、prune、失败隔离 |
| session 与资源 | `src/main/java/com/kinetic/model/session/`、`model/resource/` | exact owner、Deferred/Pending/Ready、lease、worker 与关闭 |
| 网络 | `src/main/java/com/kinetic/network/` | typed full/delta、dispatch、资源生命周期、player state、late outcome |
| 动画核心 | `src/main/java/com/kinetic/geckolib3/` | controller、processor、snapshot、事件、骨骼写入与故障隔离 |
| Molang | `src/main/java/com/kinetic/molang/`、`client/animation/molang/` | 解析/求值分离、binding、Struct、roaming、线程与函数实际返回值 |
| 渲染 | `src/main/java/com/kinetic/natives/`、`model/resource/client/render/`、`client/renderer/` | native handle/view 有效期、输出槽、矩阵、透明、失败与释放 |
| 游戏接入 | `src/main/java/com/kinetic/mixin/`、`client/compat/`、`client/event/` | optional 类加载、Mixin 是否实际应用、客户端/服务端侧别、静默回退 |
| 受击形状 | `src/main/java/com/kinetic/hitbox/` | 服务端样本、姿态动画、缓存、世界/局部变换、回退与宿主过滤 |
| 自研玩家布娃娃 | `src/main/java/com/kinetic/client/playerragdoll/` | Jolt 生命周期、死亡捕获、队列、物理预算、配置和本地实例身份 |
| Ragdollified 回退 | `src/main/java/com/kinetic/client/compat/ragdollified/` | 与自研路径区分；提供方物理、注入让位、配置和回收 |
| 相机与伤口 | `src/main/java/com/kinetic/client/compat/realcamera/`、`client/wound/` | 几何来源、帧上下文、渲染状态与真实 GPU 盲区 |
| 自检 | `src/main/java/com/kinetic/selftest/ServerSelfTest.java` | 断言是否真有 oracle；日志不是 PASS；FakePlayer 不是完整客户端 |
| 公共扩展 API | `src/main/java/com/kinetic/api/` | 声明不等于发布事件；核对生产调用方与 processor 生成物 |
| 离线分析 | `analysis/`、`scripts/` | 仅作独立复算和诊断；不是游戏内验收，也可能与实现共同犯错 |

### 2.3 几条不可混淆的边界

- **通用 ProjectileUtil、TaCZ、LR 是三条不同命中入口。** 修复其中一条不能自动证明另外两条。
- **自研 15 刚体玩家布娃娃与 Ragdollified 六刚体回退是两条路径。** 自研路径用 `PlayerRagdoll.LifetimeTicks/RenderDistance`；提供方回退的绘制距离和快照 TTL 读 Ragdollified 配置。不要用一套配置解释两者。
- **已迁出的 TaCZ 静态网格 addon 与 `todo/gun-lod` 不是同一功能。** 前者单独维护，后者未构建；本仓库不包含 addon 源码、构建或 CI。
- **hash 完整性不是签名或授权。** 当前 ED25519 未实现，opaque verification bytes 不能证明作者、许可或抗篡改。
- **离线图、CPU 光栅、Jolt/JBullet fixture、JNI 微基准、FakePlayer 自检各自只覆盖一层。** 不能互相替代。

---

## 3. 当前证据基线：可以说什么，不可以说什么

最近一次已记录验证（`exp/player-ragdoll`，受击箱修复后的鞘翅/爬梯轮工作树）：

| 验证 | 结果 | 能证明什么 |
|---|---:|---|
| 全量普通单元测试 | 1089 tests / 0 failures / 0 errors / 12 skipped | 已执行的 Java/fixture 分支；跳过项不是通过项 |
| `ragdollPhysicsTest` | 36 / 0 | 专用物理与离线视觉 fixture，不等于多人/GPU 验收 |
| `processorTest` | 11 / 0 | 注解处理器相关测试 |
| 无外部联动服务端自检 | `TOTAL=94 FAIL=0` | 基础专用服务器路径，含鞘翅/爬梯形状 |
| TaCZ 自检 | `TOTAL=431 FAIL=0` | Mixin、直接 EntityUtil、FakePlayer、姿态/形状、鞘翅/爬梯、玩家前/非玩家后等已写断言 |
| TaCZ + 临时 GD656Peek | **本次未复跑**（历史 405） | 需在当前基线重跑确认 |
| LR 投掷物 | **本次未复跑** | 需 LR 专用测试环境重跑确认 |
| 构建 | 成功 | 当前 Java 资源和预编译 native 可打包 |
| 文档检查 | `python3 docs/tools/check_docs.py` 通过 | 文档树自包含/链接规则，不证明事实正确 |

**当前基线没有留下真实 Minecraft 客户端、双客户端 LAN、真实开枪/伤害、真实 GPU、长期联机、跨平台和公开发布验收的通过证据。** “自检 423/0”绝不等于“模组 423 项实机功能正常”。这与“没有客户端验证资产”不同：当前分支有 `.github/workflows/client-smoke.yml`，可用 Xvfb 真正启动 `runClient` 并检查窗口/OpenAL/崩溃，但启用条件和证据边界见 T-08。

现有支持矩阵见[支持状态](status/support-and-verification.md)（与本交接冲突处同时看 §5），逐轮历史见[验证台账](status/verification-ledger.md)。台账只有 §0 是当前汇总；后续条目是各次交付时的历史记录，不能把旧数字当现状。

---

## 4. 问题清单（本项目最重要的交接部分）

### 4.1 已确认的高优先级实现问题、契约状态或范围裁决

以下不是“可能发生”，而是当前源码/明确证据已经能确认的事实。修复前仍应写最小复现，避免只修表象。

表中已标记为“按产品范围关闭”的条目不再作为修复任务；保留事实与证据供查阅，不要因旧判断重新扩大产品范围。

| ID | 类型 | 当前事实与影响 |
|---|---|---|
| D-01 | **[已按产品定位关闭：不开放自定义模型] legacy v3 产品导入被拒绝** | 当前产品只含随模组发布的内置 `2_steve` / `1_alex`，不提供自定义模型导入；legacy v3 拒绝是范围边界而不是缺陷，也不要求重建 native。上游 native 源码调研（Windows-only CI、fork 头部移除 legacy、JNI 包名与 Linux 符号差异）保留在[构建指南](build.md#native-与-legacy-边界)中，作为未来恢复时的背景；本仓 native 制品本轮未改动。 |
| D-02 | **[已裁决并修复] 近战形状门控越界** | human 已裁决按产品 `DD.rendering-only-replacement` / `BC.visual-size-does-not-change-physics` 移除近战越界门控：已删除 `MeleeAttackMixin`、其 `kinetic.mixins.json` 注册与 `ProjectilePlayerHitQuery.meleeCovers`，近战恢复原版逻辑；相关自检/文档已同步。仍需真实客户端近战回归。 |
| D-03 | **[已修复] `EntityModelData.isMoving` 比较符号错误** | 已改为 `Math.abs(limbSwingAmount) > threshold`（`EntityModelData.movingFromLimbSwing`），负速度回摆不再误判 moving；阈值边界与负值单测覆盖。`CtrlBinding.isMoving` 仍是独立实现。 |
| D-04 | **[已修复] 骨骼自身隐藏与子节点隐藏被混写** | `BoneSnapshot.copyFrom` 的 `hidden` 改读 `bone.areCubesHidden()`，`childrenHidden` 保持 `areChildrenHidden()`；新增双通道独立性单测。 |
| D-05 | **[已修复] `kinetic.bone_pivot_abs` 空实现** | `BoneAbsolutePivot` 现返回 `BoneView` 的模型空间 pivot 分量（模型像素单位，不叠加父级动画变换）；旧名称 `kinetic.bone_absolute_pivot` 已注册为同一函数。定向单测覆盖 pivot 分量与新旧注册名。 |
| D-06 | **[已按产品范围关闭：inert 输入] raw visible bounds 被丢弃** | 用户裁决：不扩展当前模型表示，明确记录为 inert 输入。`GeometryDescription` 读取三字段但转换器不写入当前 `GeoProperties`/模型，无渲染、剔除或相机 consumer；已写入[资产与验证](standards/model-schema/assets-and-validation.md#geometry)、转换架构与格式已知问题。当前产品不支持 raw/自定义导入，该限制不构成产品缺口；未来支持需新 schema version。 |
| D-07 | **[已修复] TaCZ 单目标否决后丢掉后方非玩家目标** | `TaczHitResolver.single` 在原玩家命中被否决/过滤后，按 TaCZ 同样的候选盒、过滤与固定 AABB 窄相补查后方非玩家目标，并与玩家模型命中比较距离；TaCZ 自检新增“玩家在前、僵尸在后”场景。仍需真实枪击验收。 |
| D-08 | **[已裁决：未接线不承诺，不构成当前产品阻塞] RenderStateModifier 扩展只有声明** | 用户裁决：先标为未接线、不承诺公共 API。类型与注册事件仍存在，生产路径不发布 `RegisterRenderStateModifierEvent`、不调用 `modifier.apply()`；Javadoc、接入架构与渲染已知问题已标注。`@ParallelInvoke("entity")` 不作为已接通证据。 |
| D-09 | **[已按产品范围关闭：不重建 native] 渲染失败会丢当前模型输出** | 事实仍保留为上游 native 源码风险：`ModelState::Extract` 失败路径不恢复上一有效状态，当前预编译制品无法从本仓源码重新构建。用户已裁决当前产品不为此重建或替换 native；不将现有二进制视作待修复交付阻塞，也不以 Java 注释宣称该风险已消失。若未来开放 native 重建，再按上游源码现实处理。 |
| D-10 | **[已修复] roaming 32-bit 短键碰撞；单变量删除明确不支持** | 按用户裁决：`Hash256.roamingHash()` 改为返回 `word0`（前 8 bytes，64-bit），`RoamingState.model_key` 由 `fixed32` 改为 `fixed64`；客户端/服务端存储、planner、reporter、服务器属性跟踪与测试全部改为 long 键，协议提升为 `0.5.0-unstable` 并同步标准/文档/golden。FULL 仍 reset/replace、DELTA 仅 merge；单变量删除不支持，只保留整命名空间 `clearRoamingVars()`。 |
| D-11 | **[已按裁决新增位移移动轴] 徒步玩家的服务端输入轴不是权威移动量** | 按用户裁决：保留旧 `kinetic.xxa/yya/zza`（仍来自服务端 `ServerPlayer` 轴，徒步不可靠），新增 `kinetic.move_forward` / `kinetic.move_strafe` 由逐 tick 水平位移与视图偏航推算（旧名 `input_vertical` / `input_horizontal` 同源）；`CtrlBinding.run` 已用 `MovementFacts`。新变量只给方向分量，不还原真实输入幅度、跳跃或潜行；未新增协议字段。 |
| D-12 | **[已按裁决使用短时保持] 死亡相机在布娃娃接管让位时可能失效** | 用户裁决：保留上一次有效绑定一小段时间。`RealCameraBindingInner` 已有 `HOLD_NANOS = 150_000_000L` 的 `recentOrEmpty()`：绑定源为空时按相机实体 UUID 与时间窗复用上一有效 `BindResult`，超时/换相机实体/持续失败交回 Real Camera 自身兜底；无更长静态回退源。已补源码护栏测试；真实 Ragdollified + Real Camera 客户端组合仍未实机验收。 |
| D-13 | **[已修复] 箭端到端没有有效断言** | `arrowEndToEndChecks` 改用非致死 baseDamage=1、把箭放在猪体高度，断言命中后血量下降 3 点、目标存活且箭被移除；旧玩家夹具/未跑通注释已清理。只证明专用服务器猪受伤管线，不证明真实玩家伤害。 |
| D-14 | **[已修复] 普通副手物品渲染参数** | `CustomPlayerItemInHandLayer` 的普通副手分支现传入 `offhandItem` 和 `HumanoidArm.LEFT`，display context 由 arm 推导为 `THIRD_PERSON_LEFT_HAND`；新增参数/源码回归。最终画面仍需实机确认。 |
| D-15 | **[已修复] Curios worker 固定 false** | 异步更新在 `ThreadTools.submit` 前于渲染线程捕获不可变 `CuriosSnapshot`；三个装备查询在 worker 读取快照，渲染线程仍实时查询，无快照时失败关闭。新增快照匹配单测与源码护栏；真实 Curios + worker 组合仍需实机验收。 |
| D-16 | **[已修复] 自研布娃娃忽略 `RealCamera.DeathRagdollBinding=false`** | 自研 `PlayerRagdollService.bindSource` 在查找实例前检查该配置，关闭时直接返回 null，交回既有来源链；离线单测/源码护栏已补。 |
| D-17 | **[已修复] 自研布娃娃缺少相机位于头内时的强制裁剪** | 自研 `draw` 用与 legacy 相同的 0.5 格头部半径（相机到头刚体中心距离平方 < 0.25）判断并并入背面裁剪；真实 GPU 观感未验收。 |
| D-18 | **[已修复] 自研布娃娃空贴图窗口** | `PlayerRagdollCapture.capture` 在贴图为空时拒绝接管，`materialize` 再次检查空贴图，不再隐藏活体渲染却画不出尸体；仅源码护栏/离线测试。 |
| D-19 | **[已修复] 自研布娃娃 active 与 pending 未共享总上限** | 接纳与淘汰改为按 `INSTANCES.size()+PENDING.size()<MaxRagdolls` 合计计数；满员时先淘汰最远的已建/排队尸体，非本地新死亡保护本地死亡相机尸体；离线单测覆盖预算与淘汰辅助。 |
| D-20 | **[已修复] 伤口 RenderType 缓存漏掉 cull 配置** | 缓存键改为 (texture, cull)，深度档分表；热切换 `CullBackFaces` 会得到对应裁剪状态的实例。新增缓存键单测与源码护栏。 |
| D-21 | **[已修复] 65+ roaming 名称会在客户端报告链抛出未捕获异常** | `LocalRoamingStruct` 达到 64 个名称后拒绝新名称（不再写 values，也不漏记已有名称的变更），零值新名称仍会记录；`LocalPlayerStateReporter` 过滤空/超长名称与非有限值并截断到 64，不再抛异常。新增 64/65 名称与报告过滤单测并通过变异验证；真实客户端链未实机。 |

### 4.2 格式、Schema、legacy 与音频（残留实现记录）

详细原文：[格式、Schema 与编解码问题](status/known-issues/format-and-schema.md)。D-01/D-06 已按产品范围关闭；以下保留格式与 legacy 残留实现的旧问题记录。

当前产品不开放自定义或 legacy 模型导入；下面是仓库保留代码的格式风险记录，不是当前产品交付阻塞。

| ID | 类型 | 问题或边界 |
|---|---|---|
| F-01 | [缺口/风险] | Asset Container 与 Model Schema 都是 `0.1.0-unstable`，缺跨实现 portable binary golden；同一 Java 实现自产自读不证明标准互操作。 |
| F-02 | [缺口/风险] | Canonicalizer 缺跨 source adapter 的公开 golden。 |
| F-03 | [边界/缺陷] | verification 的 hash/signLength/preamble 已接线，但 opaque `sign` 不提供作者、授权或抗篡改保证；固定字符串 ASCII、图像 payload 长度与 metadata 一致性仍有严格校验偏差。 |
| F-04 | [边界] | Schema 允许无 thumbnail，而 Local Catalog 对 direct 成品另要求有效内嵌 preview；内部 raw/builtin/legacy 可保留合法缺图。不要统一改成同一种准入而不读产品裁决。 |
| F-05 | [边界/语义缺口] | 历史 `start_delay`、`loop_delay`、`override_previous_animation` 能读取但无业务 consumer，当前转换静默丢弃；若未来支持需新 schema version/字段，不能重解释旧容器。 |
| F-06 | [缺口] | ED25519 明确抛 `NotImplementedException`；不要把 verification chunk 称作数字签名支持。 |
| F-07 | [缺口/风险] | ZTX 是未冻结私有格式；PNG/JPEG/WebP/AVIF/ZTX 的各平台 encode/decode 组合未系统验证，JPEG XL 不支持。 |
| F-08 | [风险] | v1/v2 raw archive 路径与音频 fixture 存在，但缺可信历史 provenance 的 Java 端到端声音包装验证；重建 fixture 不等于原始历史 golden。 |
| F-09 | [风险] | 模型声音已有局部 descriptor、JNI decode、播放与 handoff 自动化，但真实 legacy 来源、remote session、Minecraft/OpenAL adoption、设备容量、stream pool N+1、长期 GC/Cleaner 回收未闭合。 |
| F-10 | [风险/构建边界] | 外部历史记录称 MSVC fresh native source build 会在 GNU-style asm 失败；本仓没有 native 源码，无法在此复现或修复。预编译 DLL/SO 的测试通过不等于 fresh native build 通过。 |
| F-11 | [缺陷/严格校验缺口] | Asset Container 固定/短字符串要求 ASCII、无内嵌 NUL；当前 `BinaryUtil` 未显式拒绝非法 ASCII/NUL/固定字段终止符后的非零字节，reader 对 summary 也未完整验证 UTF-8。编码替换不能替代规范要求的拒绝。 |
| F-12 | [缺陷/严格校验缺口] | verification table 规范要求 `decodeSize=0`、`flags=0`，reader 未检查这两个字段。 |
| F-13 | [缺陷/边界风险] | 通用 `readPreamble` 返回 preambleSize，却不独立要求传入范围恰好等于该 preamble；若调用方把 verification 后的 ordinary bytes 也放入同一数组，且 chunk table 的总末端与数组长度一致，通用 API 可返回而不是拒绝“preamble 输入附带额外数据”。模型 metadata 入口另有 manifest 精确末端复核，不能扩大成已证实远端可利用。 |
| F-14 | [缺陷/图像门禁缺口] | Java producer 写 `frame_count=1`，但 consumer 未检索到对应校验；`ChunkImageSource` 对已知格式未先核对 RGBA 精确长度和解码后实际宽高。native 可能进一步拒绝，因源码缺席，既不能断言畸形文件最终必被接受，也不能宣称 portable image profile 已完整验证。 |
| F-15 | [供应链/验证边界] | 预编译 DLL/SO 对应的上游 native 源提交、是否含可用 legacy `nImport`、以及外部 185/778 等语料数字无法由当前源码树独立确认；发布或修复 native 前必须补齐制品 provenance 和校验。 |

### 4.3 网络、同步与协议（含残留分发实现）

详细原文：[网络与同步问题](status/known-issues/network.md)。该文件混有历史预算记录，必须结合本节和源码读。

当前产品仍需玩家动画状态同步；模型目录、下载、授权和模型会话分发不属当前产品，以下相关条目只用于解释残留实现。

| ID | 类型 | 问题或边界 |
|---|---|---|
| N-01 | [缺口] | 协议 `0.6.0-unstable` 只接受同步构建，没有旧 wire reader；真实旧版本 peer 拒绝未形成机器可判定验收。 |
| N-10 | [缺口] | 玩家装死：服务端权威布娃娃/命中形状/行动锁已完成单元与 JVM 专用服务器自检；真实 Minecraft 客户端/GPU、键位、相机、装死时护甲/手持/披风图层、双端联机与网络延迟未验收；服务端需可选 Zarith 才能进入真实 Jolt 布娃娃；同时活跃会话上限为 8。 |
| N-02 | [风险] | 真实 Forge 双端的 full/delta/resource/player-state、secondary-login 单 session、多人、重连、退出世界、no-channel、版本不匹配、迟到 fragment/state/entity/notice 组合未完整验证。unit/contract/thin host 不是 LAN frame oracle。 |
| N-03 | [边界/风险] | 协议有意不提供 catalog revision、缺号检测或 resync；exact connection 能隔离重连前工作，但同一 active connection 内普通消息若发生残余乱序，较旧 collection view 是否可保留仍需实机确认。 |
| N-04 | [缺口/清理] | preview/icon/cover 协议和浏览 GUI 已退役，但 `ServerAssetTransfers` presentation、`PreviewStore`、`ClientPreviewGenerator` 等内部实现仍在，部分仍由 bootstrap/client tick/export 使用；不能统称可安全删除的死代码，也不要重新启用旧协议 ID。 |
| N-05 | [边界] | `kinetic.sync`、表达式提交、挥动等控制事件是 best-effort：无通用 ACK、replay、revision、持久化或全局去重；实体/模型/session 变化时可能丢失。不能为“可靠化”擅自改成逐帧骨骼同步。 |
| N-06 | [缺口] | 收藏快照仍可能超过单帧物理 `<30 KiB` 约束，大收藏分页/分片未完成。 |
| N-07 | [缺口] | 独立 32 格可见触发尚未接入；当前按需激活由本地可解析、选择、皮肤适配、强制/远端状态等路径触发。 |
| N-08 | [风险] | 缺真实 Forge/LAN 的包数、每玩家字节、fan-out、token 丢弃、资源传输与 gameplay 竞争测量；不能用 Proto 微基准宣称公网带宽改善。 |
| N-09 | [边界/风险] | 已提交 transport 的 frame 不可撤回，owner close 只在后续 tick/dispatch boundary 生效；遗漏 close 时 Cleaner 不保证回收时限。 |

**已修或已接通、不要再按旧文档当现状：** 内置 default animation 契约已在 exact-build 下本地补齐，当前预算是 3 个集合并有 `builtinJoinPayloadFitsThreePacketsAndOneKilobyte` 门禁；remote activation 已有 `Deferred` 和 `ensureActivated`，不是“加入即请求所有 metadata”。`network-baseline.md` 和 `network-bandwidth-budget.md` 中 366 包、18.4 KB、全量 activation 等表格多为 P1/P2/P3 历史过程。

### 4.4 模型目录、资源与所有权（残留实现记录）

详细原文：[模型管理问题](status/known-issues/model-management.md)。

当前产品只从 jar 内加载内置 `2_steve` / `1_alex`；目录、远端模型和用户来源管理不属当前产品，以下条目不是当前产品交付阻塞。

| ID | 类型 | 问题或边界 |
|---|---|---|
| M-01 | [风险] | 目录观察、大目录、多进程 prune、广泛 reload、长期资源/图片回收未独立验收；局部 LRU/Cleaner 测试不是长期无泄漏证明。 |
| M-02 | [风险] | 真实 LAN/集成 server 的模型切换、共享 target demand、在线 delta、授权矩阵、动画资产、pack cover、重连组合仍缺完整机器可判定验证。 |
| M-03 | [缺口] | `/kinetic export` 用户命令已删除，内部 export/offscreen readback/encode 管线仍在；其真实 Forge 视觉、失败矩阵、长期空间和最坏成本没有产品入口验收。 |
| M-04 | [非当前产品能力] | 当前产品不开放自定义模型导入，也没有模型列表、贴图、下载、配置等浏览/选择 GUI；皮肤只自动选择内置 `2_steve` / `1_alex`。残留目录扫描入口只属于旧实现，不是支持渠道。 |
| M-05 | [风险] | 低内存、退出过程、render-thread 销毁、native/buffer 兜底无双释放和及时回收未实机验证；Cleaner 是兜底而非确定生命周期。 |

### 4.5 动画、Molang 与线程

详细原文：[动画问题](status/known-issues/animation.md)。D-03/D-04/D-05/D-10/D-11 不在下表重复展开。

| ID | 类型 | 问题或边界 |
|---|---|---|
| A-01 | [缺口] | coded head-bone 应用仍被禁用，尽管 head yaw/pitch 输入已计算；第一人称手臂使用独立且未完成的运行时，不共享完整 controller 进度。 |
| A-02 | [缺口] | 旋转混合仍保留不完整历史行为；current Schema 不再承载 `blend_via_shortest_path`，reader 按 false，模型无法表达该行为。 |
| A-03 | [风险] | 模型声音与 controller-state 声音共享 SoundInstanceManager，但真实 Forge 的 once-only、音量、OpenAL adoption、设备容量和停止时序未验收。 |
| A-04 | [缺口/风险] | 动画降频只减少 controller/Molang/物理等求值，不减少每渲染帧 native Extract；不同刷新率观感和 60 Hz 是否足够没有游戏内 A/B。 |
| A-05 | [边界/视觉风险] | 高落差落地仅靠 2 tick 主控制器混合，没有独立落地压缩；跳跃起始相位与 walk/run 相位不保证一致，已有离线约 9°/20° 接缝估计但无实机验收。 |
| A-06 | [风险] | 头部朝向每渲染帧重写 locator，因此绕过降频门禁；高频转头正确性缺独立实机验证。 |
| A-07 | [已修复，见 D-15] | Curios 查询已改为渲染线程捕获快照、worker 读取不可变快照；真实 worker + Curios 组合未实机验收，其他外部模组 live 输入仍处于 A-09 风险。 |
| A-08 | [风险] | Quick Skin 皮肤变体失效依赖其标注 internal 的反射事件 API；版本变化会静默退化为每玩家判定一次，当前只实际走过未安装 Quick Skin 的反射分支。 |
| A-09 | [风险] | 异步求值没有不可变输入快照，会读取 live Entity、level、Minecraft 输入和可选模组 API，可能混用不同时间点数据或违反外部 API 线程限制；`Struct` 也明确留有 foreign 变量线程安全 FIXME。 |
| A-10 | [风险/缺陷倾向] | canonical pose 可跨兼容 pass 复用，但逐次 draw metadata 可能一起复用，同帧 shadow pass 可能看到上一 RenderContext；需构造多 pass 定向测试，不可只查最终图。 |
| A-11 | [风险] | 同一 render target 内热替换保留动画状态并依赖烘焙兼容，兼容门禁和第一人称独立运行时未形成完整闭环。 |
| A-12 | [已确认故障语义] | controller `RuntimeException` 被隔离后，之前控制器对共享 snapshot 的写入不会回滚，本帧可部分更新；被跳过控制器冻结在上一帧，`Error` 仍冒泡。不能把“单控制器不崩整帧”当成事务一致性。 |
| A-13 | [风险] | Forge world 中 controller/instruction/defer/config、多 RenderContext 的 once-only 和 `executeMolangExp` 队列排空次数没有完整端到端证据。 |
| A-14 | [风险] | Molang 广泛语义、AST 节点/嵌套/求值步数预算、生产热路径和完整 context 成本未覆盖；StringPool/scoped 名称增长、pending/defer 队列也缺统一有界预算。加载期 source→AST、求值期遍历 AST，不是每帧重新 parse；24 ns evaluate/2.3 μs parse 等合成微基准不能代表真实模型。 |
| A-15 | [边界/风险] | `kinetic.sync` 最多 16 个 F32 参数，无目标 identity、独立频率限制、sequence/ACK/replay；真实 relay/disconnect 未验证。 |
| A-16 | [风险] | 匍匐战术/空仓换弹、三种手雷、连续投掷、副手互斥、联机高延迟，以及 ParCool 翻滚和侧躺换弹最终观感未实机验收；资产数值断言不是视觉通过。 |
| A-17 | [边界/风险] | GD656Peek 在 KINETIC 下统一为整体侧倾，不复刻 PlayerAnimator 的 torso/头/两臂分别旋转；关闭 KINETIC 玩家渲染的混合组合未覆盖。 |
| A-18 | [缺口/风险] | 大量战斗、移动、载具和装备 adapter 仍直接在主线接线，未统一迁移和完成线程审计；不能按“有 compat 类”视为正式支持。 |
| A-19 | [风险] | BoneAttribute/BakedModel preorder、visibility、locator 的跨语言布局缺独立 golden，重复定义可能漂移。 |
| A-20 | [缺陷，见 D-21] | 超过 64 个名称既有增量漏记，又会在完整报告采样时抛出未捕获异常；不能把 roaming 当作无限变量集，也不能只按“少同步”处理。 |
| A-21 | [风险] | 骑乘接地修正、披风最终像素、披风随 UpperBody 俯仰的有意差异，以及 Quick Skin 动画披风帧序列只有结构/离线证据，双端观感未确认。 |
| A-22 | [证据边界] | capability/locator 等逐帧缓存的分配减少量来自局部测量，不是游戏内端到端性能收益；worker、皮肤失效和多 pass 组合仍需实机。 |

### 4.6 渲染、native 与扩展

详细原文：[渲染问题](status/known-issues/rendering.md)。D-08/D-09 不重复展开。

| ID | 类型 | 问题或边界 |
|---|---|---|
| R-01 | [缺口] | 透明排序只覆盖单次模型 draw；跨实体/模型/draw 次序由上层决定，Iris shadow 不执行该透明排序。 |
| R-02 | [风险] | PBR 依赖 Iris 版本、shader pack 与 companion texture；baked tangent 存在不保证效果一致。 |
| R-03 | [缺口/风险] | 双手物品、披风、鞘翅、肩宠、头部等 renderer 入口已存在，背包也可选注册，不能再写“只有右手接通”；普通副手参数错误（D-14）已修，逐层视觉/兼容仍未完整验收。第一人称 KINETIC 手臂与背景入口仍未完成，`ReplacePlayerHandRenderEvent` 主体整段注释。 |
| R-04 | [风险/安全校验缺口] | serialized baked cache 虽校验结构/索引/计数，但不重新验证全部几何浮点有限性和语义域，也不能独立证明 SIMD capability 匹配；极端有限输入派生 plane/tangent 的结果域未完整校验。 |
| R-05 | [风险] | 上层必须提供与 position matrix 匹配的 normal matrix；native 只查数值有限，不验证二者一致，该组合缺端到端验证。 |
| R-06 | [潜伏缺陷] | `force_translucent` 可把原 opaque 骨骼放入透明分区而未同步透明深度准备；Java 主加载目前不启用，启用前必须补验证。 |
| R-07 | [边界/并发风险] | ParallelExecutor、translucent scratch、VertexConsumer fallback、NativeRenderer matrix scratch 不可重入，多个 native Render 必须全局串行；同一输出槽的 Extract/Render/换模/释放必须串行，Java view 不得跨有效期使用。 |
| R-08 | [风险] | CPU 微基准只覆盖合成 opaque Extract 和 direct JNI fallback，不含 Java VertexConsumer、Minecraft/Iris pass、GPU、多实体、透明/PBR；不能宣称端到端 FPS 或视觉等价。 |
| R-09 | [性能风险] | 任务按 CubeGroup 数而非 quad/PBR/剔除成本分配，复杂模型可能尾部不均衡；剔除分区按最大容量预留并补零，有固定 offset 成本。 |
| R-10 | [证据边界] | 既有 spark/RSS 归因只适用于对应采样环境，不证明其他版本、枪包、机器或场景无性能问题。 |
| R-11 | [风险] | `CullBackFaces` 默认关闭以保留枪包刻意单面的 cube；开启可能破洞。Java 没有只提交裁剪顶点的安全路径，真实 GPU A/B 未完成。 |
| R-12 | [风险] | 主模组使用 `MemoryUtil` 等 native/LWJGL 路径，不能仅凭 no-collab 专服自检就宣称全部 shared/native 类对 dedicated server 类加载绝对安全。 |
| R-13 | [缺口] | level 多 pass、inventory/paperDoll mutable 输出、irisShadow、热切换、fallback、透明/PBR、非均匀缩放和全部 locator layer 没有完整支持级验收。 |

### 4.7 投射物、TaCZ、LR、GD656Peek 与近战

详细原文：[通用投射物](architecture/integration/projectile-hit-detection.md)、[TaCZ](architecture/integration/tacz-hit-detection.md)、[LR](architecture/integration/lr-throwable-hit-detection.md)、[GD656Peek](architecture/integration/gd656peek.md)。D-02/D-07/D-13 不重复展开。

| ID | 类型 | 问题或边界 |
|---|---|---|
| H-01 | [边界] | 动画受击形状支持内置 Steve/Alex 的站姿（onGround）、蹲姿、卧姿（非游泳且当前及最近 40 tick 未高速移动）、鞘翅（`Pose.FALL_FLYING` 且 `isFallFlying`）和爬梯（`onClimbable`，按客户端主频道顺序）；空中、骑乘、真实游泳、激流/创造飞行、睡眠与其他姿态仍回退宿主 AABB。鞘翅翼角/弹簧是按服务端 tick 的近似重建，爬梯渲染朝向用梯子 `FACING` 覆盖而保留 `bodyYaw`；客户端 FPS 与过渡相位不保证一致。 |
| H-02 | [已修复] | 通用资源失败不再回退旧静态 `2_steve`；`raycastPlayer` 抛出形状不可用，调用方对该候选/整条路径回退自己的原版膨胀 AABB。`ProneTransform` 只保留在诊断与旧测试入口。 |
| H-03 | [边界] | TaCZ 历史候选余量为 `2 + min(16, 0.8×ping)`，候选超过 96 整发回退；单/多目标过滤已按 TaCZ 字节码区分。玩家姿态历史由 KINETIC 自己在 END LOWEST 采样，死亡/旁观/登出/重生克隆清空，不再与 TaCZ 的 AABB/速度历史做六边界校验；延迟历史只用来选择形状，命中帧不因历史细节回退原版。 |
| H-04 | [边界] | 玩家 headshot 由模型 `HitPart.HEAD` 决定，不复刻 TaCZ 玩家头部配置；非玩家已改用 `HeadShotAABBConfigRead` 配置盒（无配置才眼高 ±0.25）并验证。 |
| H-05 | [已修复] | TaCZ 主枪械频道与开火/换弹/近战一次性频道分别求值并叠加；开火用 `base+shoot` 时间戳，换弹/近战用绝对时间戳，PLAY_ONCE 夹帧。非 TaCZ 枪械仍不由 `TaczGunPoseProvider` 处理。 |
| H-06 | [风险] | TaCZ 的真实客户端开枪、命中回调、伤害结算、逐枪视觉、第三方枪包、实机高延迟和 GD 高延迟角度历史未验收；服务器动画时钟未复制客户端过渡混合与网络延迟，鞘翅翼角/二阶弹簧还假定 60 FPS 的一阶滤波与固定 50ms 步长，客户端逐帧过渡不能精确还原。 |
| H-07 | [边界] | LR 适配只承诺 0.4.4 的指定静态入口及子类；本轮未重跑 LR 自检，真实投掷、伤害、弹跳和爆炸未验收，其他版本/API 不自动支持。 |
| H-08 | [缺口] | 其他绕开 ProjectileUtil 的模组命中 API 必须逐项适配；不存在任意模组投射物的通用保证。 |
| H-09 | [已修复/边界] | 通用查询状态、形状 scratch 与缓存容器已线程隔离/同步；同一玩家同一侧的 `HitPoseFactory` builder/rig 仍按游戏线程串行复用，异步读取仍不支持。 |

**最近已修，不要重复当现存问题：** TaCZ `smg/shotgun/sniper/dmr/mg` 等枪型按客户端规则归一为 `rifle`，`pistol/rpg` 保留；按枪 id 的覆盖动画（如 `tac:*$tacz:minigun`）已对齐。九把真实枪 × 五状态 × 内外层的服务端直接 EntityUtil 回归通过。本轮另修：通用/ LR/ TaCZ 起点守卫盒、`+0.01` 与蹲伏 `-0.125` 原点、GD 侧倾顺序、`Head` 最终旋转、动画时钟镜像、移动卧姿 `climb`、静态 Steve 回退移除、TaCZ 非玩家爆头配置、单目标推远后非玩家重排、单/多目标过滤、KINETIC 自己的姿态历史与容量读取、一次性枪械覆盖，以及查询状态线程隔离。仍不是实机伤害验收。

### 4.8 布娃娃、相机与受伤外观

详细原文：[渲染问题](status/known-issues/rendering.md)、[布娃娃架构](architecture/integration/ragdoll.md)、[相机绑定](architecture/integration/camera-binding.md)、[受伤外观](architecture/rendering/wound-overlay.md)。

| ID | 类型 | 问题或边界 |
|---|---|---|
| G-01 | [边界/风险] | 自研 15 刚体按内置 Steve 几何手工建模，需可选 Zarith/Jolt；当前代码实际只检查 15 个同名骨骼是否存在，**没有 built-in 模型门禁**，可能接纳同名自定义骨架。非单位缩放、不同枢轴/几何是高风险未覆盖边界；真实 GPU、多人同步、MOD 骨链、长期多尸体帧时间未验收。 |
| G-02 | [边界/成本] | 自研物理只在客户端创建，但专服上的 Ragdollified 仍可能生成并广播自己的六刚体玩家尸体，客户端再丢包；可手动关提供方玩家布娃娃，但没有能力握手，KINETIC 不自动改全局配置。 |
| G-03 | [边界/风险] | Ragdollified 多个注入点 `require=0`；版本变化可静默失配。部分路径靠“观察到注入实际调用”避免双身体，但自研让位失配可能回到两侧各一具的旧行为，不能只凭无崩溃认定兼容。 |
| G-04 | [边界] | 提供方断肢仍按原版人形绘制，可能与自定义模型不一致；非 Steve/Alex 骨架也回退原版人形。 |
| G-05 | [风险] | 皮肤模组、护甲/饰品对齐、多尸体真实帧率未验收；提供方路径配置反射缺失时绘制距离回退 128，自研路径则用自己的 64 默认，两者不可混淆。 |
| G-06 | [风险] | Real Camera 的准星像素、FOV/瞄准组合、150 ms 保持、快速转头、目标解析日志和对方真实调用次数均无游戏内验收；对方版本变化会整体让位并可能恢复原问题。 |
| G-07 | [边界/风险] | legacy 路径在相机位于头内时强制背面裁剪；自研路径缺这层且有 D-17，不能统一宣称受保护。准星、绑定、裁剪均未实机验收。 |
| G-08 | [提供方物理边界] | legacy 六刚体靠墙案例与墙距强相关：既有 fixture 中 0.70–1.00 为斜靠边界、1.20 才进入坐姿；KINETIC 不修改提供方物理，不能把该观感当作本层单独可修的回归。 |
| G-09 | [边界] | Real Camera 本身只在第一人称等其接管情形调用绑定；第三人称、旁观、载具等非接管情形不会因本层存在而获得相机绑定。 |
| W-01 | [风险] | 受伤外观没有真实 GPU 验收；离线软件光栅不能证明混合、裁剪、深度、光照和批处理顺序正确。 |
| W-02 | [风险] | 内/外层伤口依赖 `GL_EQUAL` 深度逐位相等；驱动/精度差异可能让外层血消失或透明处浮血。透明身体不写深度时回退 `LEQUAL`，透明外层仍可能浮血。 |
| W-03 | [风险] | 伤口 RenderType 使用混合+alpha 裁剪+写深度+不排序，并额外提交两层；真实遮挡和每玩家帧成本未测量。 |
| W-04 | [缺口/边界] | 第一人称原版手臂看不到 KINETIC 伤口；第三方模型默认不画，强行开启后 UV/伤口位置不保证合理。 |
| W-05 | [风险] | 距离/隐身/满血不画、尸体最高档、头部权重和单处伤口大小主要是单测或离线主观标定；仍需真人和真实皮肤验收。 |
| W-06 | [缺陷，见 D-20] | RenderType 缓存未包含 cull 配置，热切换后可能继续使用旧状态。 |

### 4.9 独立 TaCZ addon、休眠 LOD、平台与发布

| ID | 类型 | 问题或边界 |
|---|---|---|
| X-01 | [缺口/风险] | TaCZ 静态网格 addon 已迁出本仓库；其真实客户端 Mixin apply、附件/瞄具顺序、首次持枪卡顿、GPU/FPS/RSS 收益仍由 addon 仓库负责验收。 |
| X-02 | **[非当前能力]** | `todo/gun-lod/` 整体移出构建，不做距离减面、远处停枪动画、后台预热或 LOD 配置。其文档中的面数、缓存、指纹和预热问题只在将来恢复时相关，不能列为当前 JAR 的运行缺陷。 |
| X-03 | [风险/休眠代码] | 若未来恢复 LOD：产品降级语义未裁决，内存/并发/生命周期需重做；目录 fingerprint 只用路径/大小/mtime，保留时间戳覆盖会漏预热，但按需真实缓存键仍保证正确性。 |
| X-04 | [缺口] | 当前平台声明有限：x64 要求 SSE4.1；x86-64-v1、Windows 7、macOS 和其他架构未支持。Android arm64 的文档声明不能由本仓现有两份 DLL/SO 直接复现。 |
| X-05 | [缺口] | 独立 Backend、通用外部模型源、GPU Compute Renderer 均未实现。 |
| X-06 | [发布/许可风险] | Apache-2.0 不覆盖内置资产、独立标准或第三方作品；`RESOURCES.md` 还明确提示公开仓库前应审视 resources 分支中的第三方素材。当前远端公开不等于这些归档已完成发布许可审计。 |

### 4.10 测试与工程本身的隐患

| ID | 类型 | 问题或边界 |
|---|---|---|
| T-01 | [验证边界] | 大量自检使用 FakePlayer、直接方法调用或手工状态，未覆盖真实连接、输入包、客户端渲染、伤害回调和多人时序。 |
| T-02 | [验证边界] | `12 skipped` 包含 assumption、环境门禁和禁用规格，不是 12 个通过；`ProneBakeTest` 仍是带占位实现的禁用旧规格，不能拿它证明或否定当前动画卧姿路径。 |
| T-03 | [验证边界] | 音频、真实枪包、GD、LR、native benchmark 等依赖外部 fixture/临时 Maven/环境开关；换机器后测试数和覆盖可能变化。 |
| T-04 | [工程风险] | 多个兼容层使用 `require=0`、反射、静默异常回退。它们可避免启动崩溃，也会把版本失配隐藏成“功能没生效”；修改时必须检查实际 Mixin applied/调用证据，而不是只看构建成功。 |
| T-05 | [工程风险] | 可变静态缓存、weak map、scratch 数组、线程本地缓冲和跨层 view 很多；不能因为单测顺序执行就假定线程与生命周期安全，也不能一概判定都有泄漏。 |
| T-06 | [工程风险] | 文档、注释和历史 fixture 曾多轮滞后。修复时必须同步当前状态文档，但不要为了“文档一致”篡改产品契约或历史证据。 |
| T-07 | [验证边界] | `TOTAL=431 FAIL=0` 的同次日志仍可能有故意断连接夹具的 NPE 警告、专服尝试加载客户端 `AudioStream` 的 ERROR、缺可选模组 tag 引用的 ERROR，以及跳过 GD/LR 的记录。自检通过不等于日志干净；每条需单独解释或立项。持久 `run/server` 世界还曾有 GD 后卸载的 MISSING/数据包警告，不能代替 fresh-server smoke。 |
| T-08 | [CI 边界] | 当前 `exp/player-ragdoll` 不在 verify workflow 的 push 分支列表；addon workflow 有独立路径/手触条件。当前分支另有 `client-smoke.yml`：push 只列 `test/prone-anim-rework`，虽声明 `workflow_dispatch`，但 `origin/main` 不含该文件，不能承诺 GitHub 当前一定可手动 dispatch。它可在确认启用条件后复用为 Xvfb 客户端启动 smoke，只证明窗口/OpenAL/无启动崩溃，不证明画面、性能或玩法；当前基线没有其通过记录。 |

---

## 5. 已发现的文档漂移与阅读警戒

这些不是让你放弃文档，而是告诉你如何读：先用文档定位，再用源码闭环。

| 位置 | 当前警戒 |
|---|---|
| 旧 `docs/future/HANDOVER.md` | 原来是 2026-12-06 的受击箱专题，含旧分支、旧测试数、已修问题和未修近战说明。现由本文件取代，不再作为第二份交接权威。 |
| `docs/architecture/asset-pipeline/conversion-and-export.md`、`docs/migration-overview.md`、`docs/status/support-and-verification.md`、`docs/status/known-issues/format-and-schema.md` | 已同步“当前产品不开放自定义/legacy 模型导入，不要求恢复 native”；相关正文仍保留旧实现细节，仅用于解释残留代码。 |
| `docs/status/known-issues/network.md`、`docs/status/network-baseline.md`、`docs/future/network-bandwidth-budget.md` | 混合 P1/P2/P3 前后数据与“当前”措辞。363 包、全量 metadata activation、预览 GUI/协议仍存在等旧描述必须对照当前源码，见 N 节。 |
| `docs/architecture/README.md` | 仍列 client presentation、`ClientAssetBatch`、UI 数据流等旧入口；GUI/协议已部分退役，不能按图推断现有页面。 |
| `docs/status/known-issues/rendering.md` 的枪械 LOD 段 | 多属于已移到 `todo/gun-lod` 的休眠实现，不是当前 JAR 主链。 |
| `docs/architecture/integration/ragdoll.md`、`docs/status/known-issues/rendering.md` | 自研路径和提供方回退写在同一长文档中，配置归属容易误读；旧测试段还可能写“Jolt 不在测试类路径”，与后来 34 项真实 Jolt fixture 结果不同。“自研只接纳内置模型”也与当前仅按骨骼名解析不符，见 G-01。 |
| `docs/future/hit-shape.md`、`docs/future/universal-hit-layer.md` | 含多轮原型和历史“当前”措辞，包括旧盒数、旧 TaCZ 候选状态和近战放弃说明；只作历史调查，现行机制以架构页、Root Authority 与本交接 D-02 为准。 |
| `docs/build.md` | 含旧私有源码/release 远端和本机代理步骤，不适用于当前 NRGmc 工作区；native 构建还依赖本仓之外的上游源码。 |
| `ServerSelfTest` 注释 | 箭端到端段仍残留旧玩家夹具描述；代码实际使用猪且没有伤害断言，见 D-13。 |
| 验证台账历史条目 | 只表示当轮交付，不代表当前；当前总表和问题状态必须重新核对。 |

发现新的漂移时，优先修复你任务触及的当前状态/架构文档；不要在一次不相关任务里无依据重写全仓，也不要把错误历史数字改成没有运行过的新数字。

---

## 6. 可复现环境与命令

### 6.1 Linux 当前工作区

所有命令从当前仓库根执行：

```bash
source ../gradle-env.sh
export LANG=C.UTF-8 LC_ALL=C.UTF-8
```

工作区旁的 `gradle-env.sh` 设置 JDK 17、独立 Gradle home 和外部 `audio-fixtures` 目录。仓库另有 `gradle/audio-fixtures/`；两者都是重建的等价 fixture，不是原始冻结 golden。若要改用入库目录，应显式设置 `KINETIC_AUDIO_FIXTURE_DIR="$PWD/gradle/audio-fixtures"` 并重跑相关测试。不要盲目运行生成器：其工具/输出路径含工作区硬编码。

**必须保留 UTF-8 locale。** 非 UTF-8 环境可能把中文文件名资源误判为缺失。离线构建通常需要 `-I gradle/dev/local-repo-init.gradle`；默认本地 Maven 位置以该脚本为准（当前是系统临时目录下的 `local-maven`），可用 `KINETIC_LOCAL_MAVEN` 改指。临时目录不是长期交付物。`--offline --no-build-cache` 也不是 clean-room：wrapper、依赖和 transform 缓存必须已准备好。

当前 `build.gradle` 给所有 run 配了 `kinetic.selftest=true/exit=true`，普通开发 `runServer` 也可能执行自检并退出；环境变量写法是为了明确测试意图。失败时自检无条件 `halt(1)`，`KINETIC_SELFTEST_EXIT` 只控制成功后的 `halt(0)`。`Runtime.halt` 不是正常关服，测试后要检查生成物与进程。

### 6.2 常用验证

```bash
# 全量普通测试
./gradlew test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache

# 专用测试
./gradlew ragdollPhysicsTest processorTest --offline \
  -I gradle/dev/local-repo-init.gradle --no-build-cache

# 无外部联动服务端自检
KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 \
  ./gradlew runServer --offline \
  -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle --no-build-cache

# TaCZ 1.2.0-hotfix 自检
KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 \
  ./gradlew runServer --offline \
  -I gradle/dev/local-repo-init.gradle -I gradle/dev/tacz-only.gradle --no-build-cache

# 装死真实 Jolt 自检（no-collab/tacz-only 会剔除 libs；playdead.gradle 只把可选 Zarith 加回开发运行期）
KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 \
  ./gradlew runServer --offline \
  -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle -I gradle/dev/playdead.gradle --no-build-cache

# 构建（测试另行运行，不把 -x test 写成测试通过）
./gradlew build -x test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache
sha256sum build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar

# 文档
python3 docs/tools/check_docs.py
python3 docs/tools/check_complexity_relationships.py
python3 docs/tools/check_proto_snapshot.py --source-root src/main/proto
git diff --check
```

LR 自检还需 `KINETIC_LR_TEST_MAVEN` 指向包含 `test.local:lrtactical:0.4.4` 的本地 Maven，并额外加载 `gradle/dev/lr-test.gradle`。GD656Peek 目前没有永久入库的专用 init 脚本，之前的 405/0 是临时把本地 Maven 构件加入 `modRuntimeOnly` 后运行，随后已还原；不要谎称默认构建包含 GD。

独立 addon 已迁出本仓库，构建与测试命令见 addon 仓库；本仓库不再包含 `tacz-kinetic-addon/`。

### 6.3 自检夹具规则

- `run/`、`logs/`、`build/` 是生成物，不是源码证据；测试后检查配置是否恢复，尤其 `PlayerHitboxOuterSkin`。
- `discard()` 在同一 tick 不一定立刻从实体查询消失；自检用 `retire` 先移走再 discard，避免“幽灵玩家”。
- FakePlayer 不适合真实伤害验收；猪能受伤也不代表玩家连接链已验收。
- 正向命中必须有独立对照，避免“双方都 null”假通过；角度测试至少包含非 0/90/180°。
- 性能测试要防 JIT 消除，使用足够样本、ABAB/分位数和实际命中消费；不要把反射夹具成本算进生产路径。
- 自检失败应以非零退出结束。不要吞掉失败或修改退出逻辑来让 Gradle 变绿。
- 跟踪自己启动的后台进程；交付前收集/停止不再需要的 job，不留下 runServer。

---

## 7. 修改代码时的工作纪律

1. **先明确用户这一轮要解决的问题，不要按本清单自行全面重构。** 本清单是地图，不是授权一次修完。
2. 读 `AGENTS.md`；沿文档定位产品契约和架构，然后读当前生产调用链、测试和最近相关提交。保护已有工作区改动，禁止用硬重置、整树恢复或强制清理作为回撤手段。
3. 先写能区分修复前后的测试。必要时做临时变异验证，确认测试真的会红，再完整还原变异。
4. 优先最小修复，不顺手改无关渲染、协议、LR、资产或公共 API。
5. 涉及产品决策、架构、机制、格式或协议变化时，按[文档政策](governance/documentation-policy.md)同步闭环；实现不能反向改写 Root Authority。
6. 涉及 native 行为时，明确本仓只有二进制。需要改 C++ 就先取得上游源码和可复现构建，不要对二进制做无依据补丁。
7. 对 optional mod：同时验证“模组不存在可启动”和“目标版本实际应用”；类存在、日志无错或 `require=0` 都不够。
8. 对失败回退：分别测试“形状/资源不可用”和“确定未命中”，不要混成一种 null；对生命周期：覆盖 replacement、late completion、disconnect、close 和构造中途失败。
9. 测试后说明真实范围：运行了什么、跳过了什么、用了哪些外部夹具、没有启动什么。禁止把离线/服务端结果写成实机视觉或伤害通过。
10. 交付前审查最终 diff、运行相关测试和文档检查、核对 JAR 大小/hash、恢复配置，并按用户要求提交和推送。

---

## 8. 建议的后续优先级（不是代替用户新指令）

### 第一层：先解决权威冲突和明确错误

- ~~human 仲裁 D-02 近战~~：已裁决移除门控，见 D-02 行。
- ~~D-01~~：已按产品定位关闭。当前产品不开放自定义模型或 legacy v3 导入，不要求恢复 native；保留 build.md 的上游调研作为未来恢复背景。
- ~~D-21 的 64/65 名称测试与有界报告修复~~：已完成，64 上限拒绝新名称、报告链过滤限额，见 D-21/A-20。D-10 已扩为 64-bit 模型键并明确单变量删除不支持。
- ~~D-03、D-04、D-05 的定向测试与修复~~：已完成，见各行。D-06 已裁决明确丢弃 visible bounds，并写入兼容/标准文档。
- ~~D-07 的“玩家在前、非玩家在后”回归与后继搜索~~：已完成，TaCZ 自检已加场景。
- ~~D-14～D-20~~：已完成（副手、Curios worker 快照、自研布娃娃相机开关/头内裁剪/空贴图/合计预算、伤口 RenderType cull 缓存），见各行；真实客户端/GPU 组合仍未验收。D-08 已裁决标为未接线不承诺；D-11 已新增位移移动轴变量；D-12 使用现有 150 ms 最近有效绑定保持。

### 第二层：补最关键的端到端 oracle

- ~~修复或替换 D-13 箭端到端夹具~~：已改为非致死固定伤害断言；只覆盖专用服务器猪受伤，不等于真实玩家伤害链。
- 在具备客户端/双端环境后，优先验证真实开枪与伤害、模型切换/重连、动画停止、第一人称/附着层、透明/伤口/相机/布娃娃。可先核实并启用/本地复现 T-08 的 client-smoke 作为启动门禁，但它不能替代这些视觉和玩法验收。
- 网络和资源测试记录真实 frame、字节、owner 关闭、乱序/迟到和长期回收，不只增加纯 Java 状态测试。

### 第三层：降低维护和文档风险

- 清理退役 presentation/export/GUI 残留前先确认产品入口和启动依赖，不做机械删除。
- 将当前状态文档中的 v3、网络、LOD、ragdoll 和旧发布说明逐项闭环。
- 对 native cache 校验、异步输入快照、多 pass metadata 和故障部分更新建立专门设计和测试，避免无计划扩大改动。

---

## 9. 新 agent 第一轮应做什么

```text
[ ] 完整读完 HANDOVER.md
[ ] git status --short --branch；git log -1 --oneline；git remote -v
[ ] 若工作区非干净，先阅读 diff 并保护已有改动；不得 reset/restore/clean 覆盖，不把他人改动混入后续提交
[ ] 阅读 AGENTS.md 和本轮用户任务
[ ] 只加载与任务有关的产品决策、架构、已知问题和源码
[ ] 判断文档 statement 是“目标”“当前机制”“历史”还是“风险”
[ ] 写复现/验收标准，再改代码
[ ] 运行最小相关测试，再按影响扩大
[ ] 更新当前状态与交接问题状态；保留历史证据，不伪造新结果
[ ] 最终 diff、文档检查、工作区/配置/后台进程检查
```

如果你只接手一个具体 bug，不需要先跑完全部测试或修完所有 D/F/N/M/A/R/H/G/W/X/T 项；但必须在最终答复里说明未覆盖范围。

---

## 10. 最近一段工作的接续点

最近一段工作对应基线 `86ab894 docs: prepare whole-project agent handover` 之后的接手轮：

- 按用户裁决将产品定位收窄为仅内置 `2_steve` / `1_alex` 的原版风格动画模组：自定义模型导入、选择、独立制品、兼容与分发撤出当前范围，D-01/D-06/D-08/D-09 按范围关闭，D-10/D-11 保留；
- 已按用户裁决移除越界近战门控，恢复原版近战（D-02）；
- 已修 D-21/A-20、D-03、D-04、D-05、D-07、D-13、D-14、D-15、D-16～D-20，并为有界纯逻辑补了定向/变异可红测试；
- D-01：按用户裁决关闭为产品范围边界（只保留内置 `2_steve`/`1_alex`，不开放自定义/legacy 导入，不重建 native）；
- 鞘翅与爬梯真实受击箱（2026-12-23，`exp/player-ragdoll`，接续受击箱修复）：① 支持姿态新增 `ELYTRA` 与 `LADDER`；分类顺序按客户端主频道同档位实现（死亡/睡眠/游泳/激流优先拒绝，慢速 `SWIMMING` 爬行先于爬梯，爬梯先于创造飞行与鞘翅，鞘翅需 `Pose.FALL_FLYING && isFallFlying`）。② `ladder_up/stillness/down` 按客户端 `20 × (y − yo)` 的 float 符号选，新增梯子 `FACING` 反方向 `renderYaw` 覆盖；动画表达式/头部与 GD 侧倾仍用 `bodyYaw`，`HitPoseSample`、射线变换和 TaCZ 历史样本分离 `renderYaw`。③ `elytra_fly` 新增服务端 `PlayerElytraPoseTracker`：按服务端速度/蹲伏/头身朝向重建 `kinetic.elytra_rot_z` 与 `second_order('鞘翅yaw'/'鞘翅pitch', ...)`，一阶每 tick 3 帧（60 FPS 假定）、二阶固定 50ms 步长，样本与历史保存；`PlayerHitPoseClock` 键加入爬梯三态与鞘翅并让它们不依赖 walk 速度推进。④ 通用/LR 候选粗筛统一加 `MODEL_SEARCH_MARGIN=0.75` 格并只放行受支持模型形状玩家，非玩家/不支持姿态收回原搜索盒；形状失败仍回退各自 AABB，不读取客户端骨骼。⑤ 回归：全量 `1089/0/0/12`、`ragdollPhysicsTest` 36/0、`processorTest` 11/0、无 TaCZ 专用服务器自检 `TOTAL=94 FAIL=0`、TaCZ 专用服务器自检 `TOTAL=431 FAIL=0`；新增鞘翅/爬梯模型在 vanilla AABB 外命中、梯子朝向覆盖、鞘翅翼角/弹簧/循环与爬梯三态/循环单元测试。`build -x test` 成功（JAR 18,001,073 字节，SHA-256 `35c89d67ba3b333200af1209d096369df928c208ea73bfb23016f7161a04d1e1`）；文档四项检查通过。未启动真实客户端/GPU/Windows/双端联机，GD/LR/独立 addon 未复跑；服务端鞘翅变量与动画时钟仍是近似。

这些结果只说明对应离线/专用服务器断言通过。**下一步优先在真实客户端确认伤害、服务器一次性枪械覆盖与可见开火/换弹帧、动画时钟的过渡/延迟误差、多模组组合与实机 GPU；不要重复已修项。若要重新开放自定义模型、legacy 导入或模型分发，需要 human 重新裁决产品范围。**

---

## 11. 附件与权威入口

- 项目状态与许可警告：仓库根 `README.md`
- 文档导航：[docs/README](README.md)
- 文档治理：[documentation-policy](governance/documentation-policy.md)、[verification-policy](governance/verification-policy.md)
- 产品 Root Authority：[product-decisions](product-decisions/README.md)
- 架构：[architecture](architecture/README.md)、[runtime-model](architecture/runtime-model.md)
- 支持矩阵：[support-and-verification](status/support-and-verification.md)
- 原始问题清单：[格式](status/known-issues/format-and-schema.md)、[模型管理](status/known-issues/model-management.md)、[网络](status/known-issues/network.md)、[动画](status/known-issues/animation.md)、[渲染](status/known-issues/rendering.md)
- 验证历史：[verification-ledger](status/verification-ledger.md)
- 构建：[build](build.md)（注意旧发布步骤）
- 资源归档：仓库根 `RESOURCES.md`
- 独立 addon：已迁出本仓库，单独维护
- 休眠 LOD：`todo/gun-lod/README.md`

---

## 12. 最后的诚实声明

这份交接已经努力把**已确认缺陷、明确缺口、刻意边界、未验证风险和文档冲突**分开，但它不可能证明“项目只有这些问题”。本项目的模块多、外部版本敏感、native 源码不在仓、实机覆盖不足，任何全量清单都会随代码和依赖变化而失效。

**新 agent 应以本文件建立假设，再用当前源码和测试推翻或确认假设。不要全信本文，也不要因为它强调风险就过度解读、把每个回退都当成事故。**
