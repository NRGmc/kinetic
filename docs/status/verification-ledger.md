# 交付验证台账

> 用途：把「崩溃安全 / 内存·枪械 LOD / 性能 / 动画」四类修复与**验证证据**逐条对齐。
> 每条都给出提交、守护测试和可复现的命令，避免"改了什么"只能从对话历史里翻。

## 0. 产物与总体状态

| 项 | 值 |
| --- | --- |
| jar | `kinetic-3.0-dev-forge+mc1.20.1.jar` |
| 字节数 | 18,121,117 |
| sha256 | `2a064508aa0df5e9c986a6831e394a93e057443dda18f71d178bfd22903e5b1b` |
| 测试 | 受击箱、装死与相机定向测试：179 通过，1 项既有停用；TaCZ + Zarith/Jolt 专用服务器自检 `TOTAL=476 FAIL=0`（含起身后回查命中躺姿历史、真实死亡后历史清空两条新断言），无可选联动自检 `TOTAL=100 FAIL=0`。未复跑全套测试及与本轮无关的布娃娃物理专项。 |
| 构建 | JDK 17：`./gradlew build -x test --offline` 成功（`processorTest` 随 `check` 运行） |
| 文档自检 | `python3 docs/tools/check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py --source-root src/main/proto`、`git diff --check` → OK |

复核命令：

```bash
# Requires JAVA_HOME to point to an installed JDK 17.
LANG=C.UTF-8 LC_ALL=C.UTF-8 ./gradlew build -x test --offline --console=plain
sha256sum build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar
./gradlew test --console=plain   # full audio verification also requires KINETIC_AUDIO_FIXTURE_DIR
./gradlew ragdollPhysicsTest --offline -I gradle/dev/local-repo-init.gradle --no-build-cache
python3 docs/tools/check_docs.py   # requires Python 3
```

### 本轮：玩家体验与受击性能复核

- **专服帧计数**：TaCZ + Zarith/Jolt 场景下，单名玩家躺稳后的 100 tick，`PlayDeadFrame` 从 100 帧、43,600 B 降至 0；击退后两次更新从 872 B 降至 436 B（只补发一次新位置）。计数取编码后的 KINETIC 帧，不含 Forge/传输层开销，也不按接收者累计。新观察者的首帧、起身全部 30 帧、动作锁解除与伤害/击退仍通过断言。复核可用 `KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 ./gradlew runServer --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/tacz-only.gradle -I gradle/dev/playdead.gradle --no-build-cache --console=plain`；无可选联动用 `gradle/dev/no-collab.gradle` 替代后两份脚本。
- **受击几何与分配**：同一 JDK 17 环境下，对未命中缓存的姿态构建，比较 Steve/Alex、站立/潜行/卧姿/鞘翅/攀爬、两种皮肤层共 2,560 副形状；全部盒的中心、旋转、半尺寸和分区逐字节一致。用 JVM 线程分配计数器测得每次构建约从 70,358 B 降至 32,537 B（约少 54%）；这是该离线负载的热身后分配量，不是整服 MSPT 或客户端 FPS。定向用例另外锁定了端点、非排序关键帧、线性插值和逐样本表达式的语义。
- **相机与控制**：组合朝向测试核对头部正向/上方向在视图空间的投影。服务端规则、消息 ID 和 schema 未变；未在真实客户端交互、真实多玩家链路或其他 GPU 上验收镜头、输入和帧率。
- **不回退核查（2027-01-01 第二轮）**：审查通用 `ProjectileUtil` 窄相与 TaCZ 解析的全部回退分支：只有死亡/旁观/骑乘/真实游泳/创造飞行/睡眠等按产品契约判为不支持时用原版 AABB；资源/动画求值失败按单候选回退；非内置模型用内置骨架近似，不回退。装死 `rigAt` 在起身收尾后保留躺姿历史，真实死亡/登出/换维度/异常收尾才清空——新增专服断言「起身后回查命中 15 盒躺姿」「真实死亡后回查为 null」与生命周期单测守护。

在基线和待测工作树分别生成开发运行时 classpath（用上面的专服自检命令）后，从各自仓库根目录运行同一份探针，分别指定 `BEFORE` 与 `AFTER` 输出路径。探针放在仓库的 `analysis/hitbox/ComparePoses.java`，比较时使用同一 JDK、内置资源与探针版本。

```bash
# PROBE_SOURCE 指向同一份 ComparePoses.java；OUT 指向本次的输出文件。
probe_classes=$(mktemp -d)
runtime_cp="build/classes/java/main:build/resources/main:$(paste -sd: build/moddev/serverLegacyClasspath.txt)"
javac -proc:none -cp "$runtime_cp" -d "$probe_classes" "$PROBE_SOURCE"
java -Xms256m -Xmx512m -cp "$probe_classes:$runtime_cp" com.kinetic.hitbox.ComparePoses "$OUT"
# 两个版本运行结束后：cmp "$BEFORE" "$AFTER"
```

## 1. 崩溃安全

### 1.1 顶点缓冲预留越界（曾导致启动崩溃）

- **症状**：`BufferBuilder.kinetic$reserve` 抛 `IndexOutOfBoundsException: Range [0, 0 + 20304) out of bounds for length 1536`。
- **根因**：把**顶点数**传给了按**字节**计容的 `ensureCapacity(int)`。
- **修复**：`BufferReservation.bytesFor()` 做溢出拒绝，`fits()` 复核；放不下时返回 `null` 交给 `FallbackVertexWriter`，不再"预留后丢弃"。
- **提交**：`8b48fcf`
- **守护**：`BufferReservationTest`（含常量池扫描，防止调用点再退化）

### 1.2 控制器异常隔离

- **症状**：任一谓词抛 `RuntimeException` 会直接冒到渲染帧，整个游戏崩溃。
- **修复**：`AnimationProcessor.tickAnimation` 里 `controller.process` 包 try-catch，只跳过该控制器这一帧；**只吞 `RuntimeException`**（`Error` 继续冒泡）；日志按 1200 tick 限流。
- **提交**：`a9b1509`
- **守护**：`AnimationProcessorFailureIsolationTest`
  - **行为级**：把 try-catch 抽成 `AnimationProcessor.tryProcess(...)`，用一个"只会抛异常的最小控制器"
    验证两件事——`RuntimeException` 被收成**返回值**（调用方不会被打崩），`OutOfMemoryError` 继续冒泡。
  - **结构级**：渲染循环必须走 `tryProcess` 而不是直接 `controller.process`；失败日志必须按 tick 限流。
- **边界**：`tryProcess` 之外的 `tickAnimation` 完整路径（入参是 `AnimationEvent`、`ExpressionEvaluator`、
  `ModelBones` 一整套运行期对象）仍然只能实机验证；离线覆盖到的是"异常不会从控制器这一层冒出去"。

### 1.3 Curios 跨线程访问

- **症状**：`CuriosCompat` 的 FIXME——`CuriosApi` 的 `ItemStackHandler` 非线程安全，而 native extract / 模型烘焙在 worker 上。
- **修复**：三个 `hasAnyItemEquipped*` 先过 `onRenderThread()`；非渲染线程返回 `false`（不崩）；无 GL 的离线环境探测失败时放行以保持原行为。
- **提交**：`f0f7195`
- **守护**：`CuriosCompatThreadGuardTest`（**源码级**三点断言）
- **为什么不是行为测试**：`CuriosCompat` 直接 `import top.theillusivec4.curios.api.CuriosApi`，
  离线类路径上没有 Curios，加载这个类就会 `NoClassDefFoundError`，因此无法在单测里调用
  `onRenderThread()`。这条同样只能靠源码断言 + 实机日志。

### 1.4 片段着色前的数值安全

- `kinetic.prone_roll` 经 `ease()` 的 clamp 恒落在 `[0,1]`，所以 `math.sqrt(prone_roll)` 不会产生 NaN。
- `LinearBlendTransition` 长度 0 时 `get()` 返回 1（源码里已有 `ticks != 0` 判断），不会 0/0。
- **守护**：`LinearBlendTransitionTest`（提交 `6af5296`）

## 1.5 与本任务相关的提交一览

```bash
git log --oneline 987d98e..HEAD
# a737504 挥砍/投掷重做：按世界 -Z 前方向重新求解，手真正往前挥
# 76157be 整理 PronePredicate 常量位置
# 05c7c14 趴下动作：识别改读玩家使用状态、挥砍/投掷重做、打药舒展加节奏
# ed975bc 侧躺节奏加快：站姿动作途中趴下当帧即完全侧躺
# 0d49ab6 去掉 prone 频道的冗余淡入
# a9b1509 动画控制器故障隔离
# f0f7195 Curios 装备查询加渲染线程门
# 081000a 枪械 LOD 裁决材料 + 文档断链修复
# 6af5296 换弹/掐雷姿态审查（结论：不改）+ 0 长度过渡护栏
# 1debe42 性能实测 + 本台账
```

（`8b48fcf` 的顶点缓冲修复在这段之前，可用 `git show 8b48fcf` 单独查。）

## 2. 内存 · 枪械 LOD 预热

**结论：预热已整体消除，不是"未修复"而是"移除"。**

移出的规模与完整性（可复现）：

```bash
unzip -l build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar | grep -ci "gunlod\|gun_lod"   # → 0
grep -ri "gunlod\|gun_lod" src/ | wc -l                                               # → 0
find todo/gun-lod/src -name "*.java" | wc -l                                          # → 38
find todo/gun-lod/src -name "*.java" -exec cat {} + | wc -l                            # → 7215
```

| 项 | 移出前 | 移出后 |
| --- | --- | --- |
| jar 内 LOD 类 / 资源 | 38 个类 + 进度条 overlay | **0** |
| `src/` 内引用 | 接线点散布 5 处 | **0** |
| 配置项 | `gun_lod` / `gun_lod_prewarm` / `other_player_gun_lod` 等 11 个 | **0**（旧配置残留段被 Forge 忽略） |
| 预热磁盘 | 1000 把约 250 MB | **0** |
| 预热 CPU | 单核约 5%，1000 把约 17 分钟 | **0** |

因此"LOD 预热内存"这一项在当前构建里不存在可占用内存的路径。

**未做**：重做。它需要产品先回答三个问题（可辨识轮廓的底线 / 是否降级自己的枪 / 250 MB 磁盘是否可接受），
材料见 [枪械 LOD 裁决材料](../future/gun-lod-decision.md)。

## 3. 性能

### 玩家布娃娃多人压力（2026-12-19，`exp/player-ragdoll`）

`PlayerRagdollPerformanceTest` 同时创建 32 具真实 Steve 15 刚体布娃娃，预热后测量 180 帧活跃期、后续落地休眠、
1000 帧睡眠轮询；另拆分纯 Jolt update 与姿态反解/native extract。诊断机为 Intel Xeon E5-2673 v3 @ 2.40 GHz、
Linux x64、JDK 17，Jolt 报告 AVX2。数据是单次离线同机前后对照，不包含 Forge/GPU/其它模组，不是跨设备帧率承诺。

| 32 具尸体场景 | 优化前 | 优化后 |
|---|---:|---:|
| 每具集中创建 | 1.724 ms | 0.738 ms |
| 32 具全部 60 Hz，物理+姿态 | 20.112 ms/帧 | 7.440 ms/帧 |
| 默认 8 具 60 Hz + 24 具 20 Hz | — | 3.890 ms/帧 |
| 其中纯 Jolt（32 具全 60 Hz） | 18.082 ms/帧 | 6.781 ms/帧 |
| 其中姿态反解+extract | 0.472 ms/帧 | 0.326 ms/帧 |
| 睡眠后轮询（32 具合计） | 0.023 ms/帧 | 0.0036 ms/帧 |
| 32 具 + 每具 147 个方块静态盒（全 60 Hz） | — | 8.182 ms/帧；创建 0.750 ms/具 |

前五行的夹具每具只加一块 60×60 大地面盒，用于同夹具前后对照；最后一行用真实 `Shapes.block()` 铺生产 7×7×6 扫描在平地上会加的三层实心方块（147 个静态盒/具），
覆盖静态盒创建与较多静态体的 broadphase 成本（不包含真实 Level 的方块扫描/`getCollisionShape`，那需要 Minecraft 运行时；夹具同时断言实际步进、落地接触）。
两者都是离线物理+姿态成本，不含 Forge/GPU。

主要收益来自微型 15 刚体世界改用 `JobSystemSingleThreaded`（不再为每次 update 付出多线程调度/屏障），不是减少关节迭代。
多人默认预算为最多 32 具、每 tick 创建 2 具、24 格内最多 8 具全速率；远处/超额尸体 20 Hz；绘制距离只影响绘制，不停止物理（所有保留尸体继续推进），
最远优先淘汰且保护本地玩家。地形只在骨盆换格时补扫，形状几何跨尸体缓存，同尺寸 `BoxShape` 复用；睡眠结果锁存。
复现命令与输出：

```bash
./gradlew ragdollPhysicsTest --offline -I gradle/dev/local-repo-init.gradle --no-build-cache \
  --tests 'com.kinetic.client.playerragdoll.PlayerRagdollPerformanceTest'
# build/verification/player-ragdoll/performance-latest.txt
# build/verification/player-ragdoll/performance-scheduled-latest.txt
# build/verification/player-ragdoll/performance-breakdown-latest.txt
```

`ragdollPhysicsTest` 34/0（新增 20 Hz 落地/休眠、形状复用、最远淘汰、生成预算、排队爆炸补放、实例 key 复用、构造失败释放原生世界、真实方块地形与 32 尸体压力夹具）。KINETIC 自研刚体不注册
网络消息、不在服务端建世界；服务端 MSPT 与 LAN 带宽没有因本功能增加直接成本。真实多人 Forge/GPU 仍未实机验收。

`ProneAction.advance` 每个渲染帧、每个被跟踪玩家各跑一次，是动画侧最热的纯逻辑路径。
`ProneActionThroughputTest` 用 20 万次预热 + 100 万次计时量出单次成本：

```bash
./gradlew test --offline --tests "*ProneActionThroughputTest"
# 本轮本机 system-out：
# [perf] ProneAction.advance = 35.8 ns/call (1000000 calls in 35 ms)
# [perf] ProneAction.ease    = 30.8 ns/call
```

断言上限 2000 ns/call，留了约 40 倍余量吸收 CI 抖动；目的是发现"这条每帧路径上出现分配或哈希查找"
级别的退化，而不是精确 benchmark。

其余性能结论（无新增逐帧分配）：

- `PronePredicate.detect` 的物品分类有两条入口：`isUsingItem()` 为真时，以及"按着使用键且主手未变"的输入回退（`ProneUseIntent`）。两条入口共用 `actionForStack`，且回退本身只是一次 `ConcurrentHashMap` 查表；未按使用键时不会进入分类。
- `PronePredicate.idLooksLike` 原先把注册名 `toLowerCase()` **每次调用都新建字符串**，而它每帧、每个可见玩家都会被问一次。改为按 `Item` 缓存小写 path（表项上限即物品注册表，常驻对象，不会泄漏），热路径上不再产生该分配。
- `PlayerAnimatableCapability` 的皮肤变体判定已从"每帧轮询"改为"事件 + 失效集合驱动"（提交 `987d98e` 之前的工作）。
- `LocalPlayerStateReporter` 原先每次 tick 都先复制、转换整份 roaming 变量，再由 `PlayerStateReportPlanner` 判断这一刻能不能发。改为传供给器：只有通过会话/权威/最小间隔/是否需要该 section 的判断后才采样；无变化的 DELTA 也不再构造 `RoamingState`。
- `ModelRenderTargetLoader` 原先在判断烘焙缓存命中**之前**就 `geoModel(...)` 解析整份源几何，热启动与热切换白付一次 protobuf 解析。改为传几何供给器后，命中路径与 cache-only 探测都不再解析。Geometry bake key 同时包含 raw-UV version 与 culling/translucency/PBR 选项，避免语义变化静默复用旧 native payload。计数回归见 `BakedModelCacheTest`：冷缺失解析 1 次、热命中 0 次、损坏重建 1 次。Intrinsic default 仍绕过磁盘 baked cache，保持 required resident bake 契约。
- 枪械 LOD 移除后遗留的 `BakedModelCache.shared/installShared/bakeOnly/profileRoot/resolveCachePath/isCached` 没有调用方，其中静态入口还会在启动失败后继续持有烘焙根引用，整组删除。
- 内置默认模型的动画原先只做到"按需解析"，proto 原文仍被 `AnimationSource` 捕获并可能常驻整轮会话。现在启动阶段建立完整名称索引并将每条 payload 序列化为独立 bytes；首次取用才 parse、绑定和契约校验，绑定成功后立即 `release` 该条 bytes。362 条真实内置 payload 的 serialize/parse hash round-trip 与 contract 校验已回归；required publication 后后台预绑定有限常用热集，按名称隔离加载并由 close 等待已开始的绑定。渲染路径的首次请求使用受限单航班后台绑定，存在性探针不触发 payload 解析；关闭时活动绑定不会阻塞 render owner，source release 失败按关闭模式分别同步报告或后台重试。即时 release 异常不污染已绑定动画的 READY 状态；未请求或绑定失败的条目也在 close 时释放，且已成功释放项不重复处理、失败项可由后续 close 重试（落盘来源为空实现），回归见 `AnimationStoreTest`、`BakedAnimationCacheTest` 与 `ClientModelBootstrapTest#serializedDefaultAnimationsPreserveAllContractHashes`；`ModelRenderTarget.destroy()` 负责沿资源 owner 生命周期关闭各动画 store。
- 新增 TaCZ 整棵骨骼树的逐帧 CPU 基线（`TaczModelRenderBenchmarkTest`）：57 cube / 1368 顶点 = 19.8 µs/帧、4,816 B/帧，折算 0.347 µs/cube。三个"少建临时对象"的候选实测为负优化（374→486/389/478 ns），已淘汰并记录。

### 本次 CPU 基线

诊断主机为 Intel Core i5-1135G7 @ 2.40 GHz、Windows 10 x64、Temurin JDK 17.0.20.1；内嵌 Windows native DLL 报告 AVX2。以下是单次本机基线，不是跨设备性能承诺。

```bash
KINETIC_BENCH_EXTRACT=1 KINETIC_BENCH_DIAGNOSTIC=1 KINETIC_BENCH_RENDER=1 ./gradlew test --offline --tests "*NativeExtractCostBenchmarkTest*"
KINETIC_BENCH_MOLANG=1 ./gradlew test --offline --tests "*MolangEvaluationBenchmarkTest*"
```

`NativeExtractCostBenchmarkTest` 用合成 opaque 模型；Extract 预热 5,000 次，计时 200,000 次并按 5 个 40,000-call batch 报告中位数。render 直接计时 `NativeRenderer.nRender` 的 JNI fallback `int[]` 输出，预热 500 次、5 个 2,000-draw batch，不包含 Java `VertexConsumer` 回放、Minecraft/Iris draw 或 GPU。

| 模型形状 | 骨骼 / cube | scheduled vertices | Extract batch 中位数 | Native render batch 中位数 |
| --- | ---: | ---: | ---: | ---: |
| tiny | 1 / 1 | 12 | 437.8 ns/call | 670.3 ns/draw |
| small | 6 / 6 | 72 | 666.9 ns/call | 783.6 ns/draw |
| mid | 16 / 16 | 192 | 873.6 ns/call | 1,588.9 ns/draw |
| large | 31 / 25 | 300 | 1,410.3 ns/call | 1,585.8 ns/draw |
| player shape | 61 / 46 | 552 | 2,372.1 ns/call | 2,605.1 ns/draw |

线程分配计数显示，Extract 原先每次稳定分配 `144 B`，来源是 Java pose/render-index 借用视图包装；按 native 地址与数量复用后，本轮稳定状态计量为 `0 B/call`。其中 player shape 从 144 B 降至 56 B 再到 0 B；Extract 耗时在各轮 batch 波动内，没有据此宣称帧耗时下降。`NativeModelStateIntegrationTest` 覆盖稳定地址复用、ShortBuffer cursor 重置、失败失效与 close。

`MolangEvaluationBenchmarkTest` 使用一个动态 `query.life_time` 变量及固定表达式。本机单次测量为 parse `2,322 ns / 1,128 B`、evaluate `23.6 ns / 32 B`；evaluate batch 约 13~36 ns，波动较大。该样本不代表完整 controller、实际模型表达式分布或生产 GC。

这些诊断不含真实模型加载、动画 controller 全链、Java 顶点提交、多实体调度、透明/PBR、多 pass、GPU 同步、MSPT 或 GC 周期；不能替代 Forge/Iris A/B 或目标设备验证。native 源码工程不在当前工作树，以上 native 数据来自预编译 DLL。

### TaCZ 受击路径与 Roaming 同步（2026-12-15）

这轮只削减 KINETIC 附加开销和重复的视觉增量，不改 TaCZ 候选集合、目标过滤、姿态/命中判定、命中点/爆头结果、穿透顺序或协议字段；没有启动客户端。

- **命中路径**：原结果非 `null` 时不再构造候选 AABB、不再解析 `EntityResult` 构造器；只有原结果为 `null` 的补命中分支才建 `getBoundingBox().expandTowards(getDeltaMovement()).inflate(1.0)`。单目标补命中只为最终选中项算一次 `worldHit`；多目标同一次遍历完成 present/副本/否决；`getEntity`/`getHitPos` 的 `Method` 按运行时类型校验后缓存。补命中改变结果且多于一项时，按 `distanceToSqr(getHitPos)` 稳定排序；无补命中保留 TaCZ 原表序。访问器/构造失败放弃整条相位、不提交半改表。
- **进程内计时**（同机、同一自检夹具、含自检反射，`KINETIC_SELFTEST=1` 带 TaCZ；不代表实机 MSPT/GC）：多目标单发 `47.96 µs → 32.55–43.52 µs`（8 发占 tick `0.7673% → 0.5208–0.6964%`，多次运行随 JIT/主机负载波动）。单目标补命中查询+形状门禁 `3.42–7.87 µs`/发，8 发 `0.0547–0.1259%`；该门禁不含完整生产过滤/结果构造，只作冒烟。此前“未命中路径”夹具实际量到的是 veto 分支，已纠正，不能拿旧数作前后对比。
- **带宽**（构造重复夹具；`NetworkTrafficStats` 统计交给 Forge 前的帧/字节，不是 Netty 或到达 ACK）：同 ID 动画重触发 20 次仍 `1 → 21 帧` / `15 → 315 B`，故意不去重（客户端要 `indicateReload()` 重新播放）。相同 Roaming 再发 20 次新增 `0 帧 / 0 B`；Roaming 真变化立即发并清 pending；限流中 A→B→A 取消未发出的 B，过窗口 tick 也不补发；`tryBroadcast` 失败不推进基线，恢复后同值仍可重试。FULL 只在交给分发层成功后按**实际发出的 Roaming 段**替换基线（`sendAuthoritativeFull`、客户端报告 FULL、`CapabilityEvent` 脏 FULL 均走 `broadcastFull`），单观察者 FULL 不推进全局基线。
- **验证**：带 TaCZ 的 `KINETIC_SELFTEST=1` / `KINETIC_SELFTEST_EXIT=1` 为 `TOTAL=96 FAIL=0`；全量单元测试 1027 tests / 0 failures / 0 errors / 12 skipped。独立复审当前 diff 无 blocker/high。一次运行在既有箭 tick 用例处被 watchdog 以 70 秒 tick 终止（尚未进入新增断言），同命令重跑 96/0，记录为未复现的主机停顿异常。
- **限制**：Roaming 去重只覆盖服务端驱动的 Roaming 增量；不阻止动画重触发，也不改客户端 50ms 报告计划器。补命中过滤沿用 `canBeHitByProjectile` + `canHarmPlayer`，未复刻 TaCZ 的伤害忽略名单/`IGNORE_TEAM_FRIENDLY_FIRE=false` 配置（既有行为）。真实 LAN 带宽、手机/Iris/Forge 实机 MSPT 与 GC 仍未验证。

## 4. 动画

| 场景 | 修复 | 提交 | 守护 |
| --- | --- | --- | --- |
| 滑铲与趴下互斥 | 只排除 `SlideLock` 不够：它仅在**持枪**滑铲时锁定，拿刀/空手滑铲会被当成爬行，滑铲挥刀于是播成趴下挥刀。改为按**水平速度**判定（与 `AnimationRegister` 区分 `climb`/`climbing` 同一门槛 0.2 格/tick），并在最后一次"快"之后再保留 0.6 秒覆盖滑铲减速尾段；判定抽成纯函数 | — | `SlideLockTest` / `SlideLockWiringTest` / **`ProneActionPoseGateTest`**（逐条否决 + 速度门槛专项） |
| 近战（趴下挥砍） | 0.75s / 13 关键帧，降低中段抬刀后集中前向横扫；两段由同一生成源正反同步，首末帧锚定 `prone:hold:sword`；193 帧刀尖最高 12.46、最低 0.95；手腕 X 扫距 2.17~8.54、Z 前伸至 -10.90，命中时肘接近伸直；预备位→侧滚 41 档最低 2.792 | — | `ProneSwingAlternationTest`、`PronePoseDataTest`、多视角带刀渲染 |
| 近战（站起后残留） | 挥动结束且不再趴着时 `STOP` 趴下变体（判定抽成 `shouldStopProneVariant`） | `05c7c14` | `ProneWiringTest`（结构）+ **`SwingPredicateStopRuleTest`**（行为） |
| 打药 | 1.44s 完整循环：拿起/接触/推注/停顿/拔离/收回；首末姿势闭合，Catmull-Rom 与运行期一致 | — | `PronePoseDataTest`、逐帧渲染 |
| 死亡 | 布娃娃捕获死亡瞬间的 KINETIC 骨骼，不退回僵直站姿 | — | `KineticRagdollMathTest`（映射/零跳变/关节范围） |
| 侧躺过渡 | 站姿动作途中趴下**当帧即完整侧躺**（`CATCH_UP_PROGRESS=1.0` + 频道过渡 0），进入 0.15s / 退出 0.24s | `ed975bc`、`0d49ab6` | `ProneActionTest` |
| 站起 / 死亡时的收尾 | 不再趴着时走 **SNAP 0.08s** 而不是 EXIT 0.24s；`armedCatchUp` 留住"动作是站着开始的"，再趴下当帧到位 | — | `ProneActionTest#standingUpSnapsTheRollBackWithinTheSnapWindow`、`#standingUpKeepsTheActionKindSoLyingDownAgainIsImmediate` |
| 换弹 / 掐雷 | 换弹有退匣/取匣/插入/上膛，持雷有拔销/抬雷；左手操作物品时不再冒充支撑臂，持雷与投掷共用接缝补偿 | — | `TacReloadHintTest`、`GunFirePredicateGateTest`、`PronePoseDataTest` |
| 趴下动作识别 | 换弹由 CLIENT 事件→当前 PLAY_ONCE→服务端同步接力；投掷按蓄力/主手脱手/随挥分态，无裸持有常驻；第二次投掷显式重播，副手不串主手。趴着按右键拿不到 `isUsingItem` 时，改用真实按键意图（`ProneUseIntent`：按着使用键 + 同一件主手物品 + 3 秒上限），两条入口共用同一个分类函数 | — | `GunFirePredicateGateTest`、`TacReloadHintTest`、`ProneThrowableReleaseTest`、`PronePredicateMappingTest`、**`ProneUseIntentTest`** |
| 布娃娃没生成 | Ragdollified 1.2.2 由服务端权威生成；客户端死亡入口仅注入姿态并等待 6 tick，未收到服务端布娃娃才兜底 spawn。排队后验证 20 tick，仍不存在就登记回退、恢复死亡动画和尸体可见性 | — | `RagdollDeathYieldTest`、`RagdollTuningTest` 定向测试通过（禁止立即客户端 spawn、独立探测待处理状态） |
| 跨姿态接力 | 趴着挥到一半站起来（或反向）时，新动画从**同一进度**继续（`seekTo` + `playAnimationSeeked`），不再回到第 0 帧 | — | `AnimationSeekTest`、`ProneSwingHandoverTest` |
| 侧躺时头的侧倾 | `Head` 的 Y（绕身体长轴）从默认 +20（实测侧倾 **84°**，像整个头侧躺在耳朵上）收到目标 **45°**；X/Z 由 `prone_head_tilt.py` 联立反解，视线俯仰与横偏都不变 | — | `PronePoseDataTest`（只钉通道存在）；数值见 `prone-actions.md` §2.1 |
| 2026-11 实机性能归因 | spark 全线程 300s（59 线程 / 99,324 节点）+ 启动内存采样 + GraalVM 25 参数：KINETIC 代码占全部线程采样 **0.67%**、存活集 **819.8 KiB / 3.0 GiB（0.03%）**；可归因最大常驻项为 TaCZ 依赖的 GeckoLib 动画烘焙（`software.bernie...Keyframe` 1055 万个 ≈ 483 MiB，连同 mclib 常量约 1 GiB）；启动平台期 68.8s 与 4.3s 级 MSPT 尖刺对应 `AlwaysPreTouch` + ZGC/JVMCI 与 17 GiB 换页 | — | `build/verification/performance/2026-11-attribution.md`；结论只对这份采样成立 |
| 趴下侧躺蓄力循环 | `prone:action:grenade` 是 1.2s 的**单向抬臂**（首末帧不同，资产声明 HOLD_ON_LAST_FRAME），但运行时把非 THROW 的动作一律强制 `LOOP`，于是每 1.2 秒把手臂弹回起点。改为按动作分型：THROW=PLAY_ONCE、GRENADE=HOLD_ON_LAST_FRAME（举到位后停住）、打药/换弹=LOOP | — | `ProneGrenadeHoldTest`（分型映射 + 两套骨骼资产的首末帧必须不同）、`ProneWiringTest` |
| 支撑侧手臂入地 | 落地按动作真实支撑关系计算：左臂静止支撑时参与，换弹/拔销/投掷操作物品时退出；头与动作侧右臂始终不参与 | — | `PronePoseDataTest`、65 帧接地检查 |
| 行进/疾跑跳跃与滞空 | 两段跳跃曾是"同一姿态的两档幅度"，且整段循环、手臂外甩、落地跳帧。现在：跳跃为一次性弧线（0.60s），第 12 tick 交给 1.0s 循环 `fall`；首帧精确等于 `walk@0.50` / `run@0.29` 步态帧（接缝 ≤3°），末帧逐通道等于 `fall` 首帧（0°）；`fall` 循环闭合；时间曲线用 PCHIP 烘焙成 0.03s 密集关键帧（快起—短促顶点—加速释放，无过冲脉动），根部走真实抛物线；滞空手臂独立、贴身屈肘、不前后摆动（≤32°），左手 Z 负方向才是外展 | — | `MovementAnimationAssetTest`（一次性/循环、首末接缝、烘焙关键帧数、手臂幅度、两段差异）、`MovementAnimationStateTest`（airTicks 与 12 tick 边界）、`walking_jump-angles.png`、`sprint_jump-angles.png`、`fall-angles.png`、`jump-seam.png`、`jump-walking-vs-sprint.png` |

## 5. 已知限制（明确未做）

| 项 | 原因 |
| --- | --- |
| 枪械 LOD 重做 | 需产品裁决，见上文 |
| 第一人称手臂 / 背景渲染 | `RenderArmEvent` 与背景层调用仍被注释；启用必须实机验证 |
| Curios worker 路径 | 已加线程门，但 worker 上"条件为 false"的观感没有实机验证 |
| 动画求值的事务性 | 控制器级已隔离，但被跳过的那一帧仍是"部分更新"（同帧更早的控制器写入不回滚） |
| 玩家布娃娃 Jolt 后端与真实客户端观感 | 自研 15 刚体 Jolt 已有真实离线物理与 32 尸体压力夹具；提供方旧路径仍是 JBullet 夹具。真实 GPU、多人同步与 Forge 端到端帧时间未测 |
| 自定义同名骨架与非单位缩放的布娃娃 | 当前验证对象是内置 Steve 骨骼；宏父链存在非单位静止旋转或高度缩放不为 1 时的精确对齐仍是已知边界 |

## 6. 本轮执行记录（2026-11-28）

- 聚焦验证通过：`NativeExtractCostBenchmarkTest`、`NativeModelStateIntegrationTest`（3 tests）、Molang benchmark/语义测试（2 tests）和 `ProneActionThroughputTest`（2 tests）。`processorTest --offline` 通过。
- 本轮动画定向验证通过：`ProneActionTest`、`PronePoseDataTest`、`PronePredicateMappingTest`、`ProneSwingAlternationTest`、`ProneSwingHandoverTest`、`ProneWiringTest`、`SwingPredicateStopRuleTest`。
- 本轮 JDK 17 toolchain 构建 `./gradlew build -x test --offline` 通过，最终 JAR 字节数和 SHA-256 见 §0；Javadoc 生成过程有 generated source/comment warning，但任务未失败。`processorTest` 与 shaded schema check 也随构建通过。
- 全量 `./gradlew test --offline --console=plain` 通过：884 tests、0 failures、0 errors、11 skipped；本轮网络回归包含 `QuantizedMovementStateTest`、`ModelInfoCapabilityDedupTest`、`MinecraftStateHandlerTest`。
- `git diff --check`、`docs/tools/check_docs.py` 与 `check_complexity_relationships.py` 均通过。本轮改进没有启动真实 Minecraft 客户端或 dedicated server；Java 25 仅保留源码/构建兼容性边界，未声称 Java 25 实机验证。
- 工具：新增 `scripts/profile-java-memory.py`（启动前挂着、OS+JVM 采样、结束时类直方图与包归因；已支持 ZGC 的 `ZHeap used …M` 与 K/M/G 单位，并输出“运行环境与 JVM 体检”段；支持 `--manual` 手选 java.exe/javaw.exe 进程、回车开始/结束，并从目标进程自身的 java 旁边找 GraalVM 的 jcmd）与 `scripts/analyze-spark.py`（离线解码 spark bytebin protobuf，输出 self-time 热点与线程/聚合器告警），分别带 `scripts/test_profile_java_memory.py`（12 项，含真实子进程冒烟）。
- 动画/侧躺修复（2026-12-01）：ParCool 四种翻滚的 `AllBody.position` Y 从 -16/-10 收到 -5/-3，保留小幅贴地并消除整格下压；侧躺换弹 `MAllBody` 侧滚 70°→45°、横向位移 0.96→0.65；换弹改 `PLAY_ONCE`，医疗/换弹仅在新动作沿 `indicateReload()`，TaCZ 换弹提示 8→40 tick 且开火清除，`ProneUseIntent` 不再要求按下瞬间已趴下。新增 `ParCoolRollGroundingTest`、`ProneSidePoseTest`、`PronePredicateMappingTest` 重播边界；全量 `880 / 0 / 0 / 11`。
- 真实相机/TaCZ 准星（2026-12-01）：自动绑定回退不再要求贴图前缀匹配（默认头部 UV 找不到面仍让位）；不动真实相机相机位姿；新增 `CrosshairMath`/`TacCrosshairCalibration` 与条件式 `TacCrosshairMixin`，仅在 True Camera 接管且 TaCZ 画准星时按玩家弹道方向投影平移准星；绑定增加默认头部目标自动回退与 150 ms、同相机实体的短暂保持。回归：`CrosshairMathTest`（上下/左右符号、背后目标、NaN 边界）；全量 `877 / 0 / 0 / 11`。真实 GPU/TaCZ 腰射与快速转头仍需实机验收。
- 审查修复（2026-11-30）：`RemoteCatalogActivation` 在本地激活汇总及 metadata 网络边界重新校验 owner，取消/替换/关闭不再继续发起请求，也不把取消记为可重试模型失败；`ClientSessionRuntime` 对迟到完成同时校验 connection 与 activation，避免旧连接取消回调踢掉新连接。补 4 项回归：替换 Deferred 不联网、取消不产失败、迟到回调 superseded、显式错误动画契约/假 slim 标志拒绝。全量 `873 / 0 / 0 / 11`。
- P4d 安全清理（2026-11-30）：删除零调用的 `ClientAssetBatch` 与 `ClientModelService.createAssetBatch()`；`ClientAssetRepository`/`ClientPreviewGenerator`/导出服务仍被客户端 bootstrap 引用，未改启动路径。全量 `869 / 0 / 0 / 11`，JAR 缩小 1.2 KB。
- 网络预算门禁（2026-11-30）：`SessionCollectionPublicationPackingTest.builtinJoinPayloadFitsThreePacketsAndOneKilobyte` 断言 catalog+空 grants+空 packs 三个 operation 的序列化载荷 ≤1 KiB；结合 P2 receiver 测试固定 3 包上限。全量 `869 / 0 / 0 / 11`。
- 网络稳态门禁（2026-11-30）：`PlayerStateReportPlannerTest.unchangedIdleAndWalkingTicksProduceNoReportsAfterTheBaseline` 断言初始 FULL 后 200 个不变机会 0 报告；与“步行不改变 animation/roaming 输入”的代码路径一致。全量 `868 / 0 / 0 / 11`。
- 网络 P5（2026-11-30）：`ModelReference` 新增 `builtin_slim` 标志；服务端按内置 `misc/1_alex` 路径发 2 B 标志，客户端映射到本地 slim 模型。alex 玩家 FULL 从 55 B 降到 23 B。回归：`ModelReferenceCodecTest.slimFlagIsCompactAndDistinctFromHashes`、`PlayerStateHandlerDeltaTest.slimReferenceResolvesToTheLocalSlimModel`；全量 `867 / 0 / 0 / 11`。
- 网络 P3（2026-11-30）：`ActivationSnapshot.Deferred` + `ClientModelSession.ensureActivated`；join 只激活本地可解析条目，客户端选择/皮肤适配与服务端强制/远端 state update 触发按需 metadata；未就绪继续默认模型。回归：`RemoteCatalogActivationTest.deferredPublicationDoesNotFetchUntilExplicitlyActivated`、`ModelSessionContractTest`（delta 新条目 Deferred、ensure 转 Pending）。全量 `865 / 0 / 0 / 11`。独立 32 格可见触发未接入。
- 网络 P4c（2026-11-30）：删除恒失败的 `/kinetic export` 命令与 `RootCommand` 注册；内部 `ModelExportService` 因仍被 `ClientPreviewGenerator` 引用而保留，待预览链清理。全量 `863 / 0 / 0 / 11`。
- 网络 P4b（2026-11-30）：preview/icon/cover 四个消息从注册表注销（ID 6/13/14/15 保留不复用），删除客户端/服务端入口、`ServerModelService.acceptPresentationPageRequest` 与对应测试；`FrameCodec` 对未注册 ID 失败关闭。全量 `863 / 0 / 0 / 11`。内部 `ServerAssetTransfers` presentation 代码、`PreviewStore`、`ClientPreviewGenerator` 与导出服务仍待清理。
- 网络 P4a（2026-11-30）：删除已禁用的模型列表/贴图/下载/配置/女仆界面、卡片/按钮/页面 owner 与 IMC 下载入口；更新 selection 产品决策为“自动皮肤适配 + 服务端裁决”，标记相关 complexity 机制退休。全量 `882 / 0 / 0 / 11`（删除 14 项 GUI 测试），JAR 缩小 115 KB。P4b（预览/导出协议）待做。
- 网络 P2（2026-11-30）：协议提升到 `0.4.0-unstable`；`default_animations` 改为可选，缺席时接收端以本地内置契约补齐，显式携带仍要求完全一致；`fullFragments` 不再发送该集合。内置服务器加入从 4 包/≈18.6 KB 降到 **3 包/194 B 载荷**。回归：`SessionCollectionPublicationPackingTest`（含 receiver 补齐）、`PublicUnstableVersionTest`；全量 `896 / 0 / 0 / 11`。
- 网络 P0/P1（2026-11-30）：`NetworkTrafficStats` 按 message id 计数并接入 `NetworkHandler` 收发，`/kinetic netstats` 输出快照（`NetworkTrafficStatsTest` 6 项）；`SessionCollectionPublication.fullFragments` 改为按集合、24 KiB 预算批处理（`SessionCollectionPublicationPackingTest` 5 项）。内置服务器加入分片 366 → 4；363 条动画契约仍待 P2。全量 `895 / 0 / 0 / 11`；构建环境因清理 `build/tmp/.cache` 丢失 `intermediateToNamed.zip`，已从仓库 `gradle/mcp` 恢复，mixinextras 经本地 Maven 种子解析（未改构建配置）。
- 网络带宽审计（2026-11-30）：确认 KINETIC 不改服务端玩家 AABB/碰撞箱，原版位置/姿态/潜行/趴下事实仍由 Minecraft 网络负责；玩家表现同步仍是 tracking-scoped。新增 Q7 量化轴比较，抑制同一 wire 桶内的原始浮点抖动（实测该输入包只在骑乘时发送，步行时服务端轴不变，故收益仅限骑乘+模拟输入的窄场景）；删除客户端 roaming 对空 `reportRoamingChanges` 的无效字符串转换；投射物/载具重复 model+Molang state 更新去重，`StartTracking` 仍发送当前快照。回归：`QuantizedMovementStateTest`、`MinecraftStateHandlerTest`；真实 Forge/LAN 包数/字节/fan-out 仍未验收，详见 `docs/status/known-issues/network.md`。
- 第三轮（滞空与接缝）：把"长滞空循环跳跃、手臂外甩、起落跳帧"作为缺陷处理，改为一次性弧线 + 循环 `fall`，首帧复刻步态帧、末帧等于 `fall` 首帧；改用 PCHIP 烘焙曲线并量化每帧姿态变化（疾跑起跳 33°/帧 → 顶点 2.4 → 落地前 6）。证据：`jump-seam.png`（sha256 `b6ffe5645b6ccb93f795ff53ba07b27339cae65f056453e75f199df214ca247e`）、`fall-angles.png`（`f4bf52e1912bf3def612a86da29ba4aabd5f43e531c019d7f159e7dc0a806a24`）。
- 第二轮（分型打磨）：把"两段像同一个动作"作为缺陷处理，按 FA 的组织思路（普通跳/疾跑跳独立状态、按脚起跳计时、速度平方缩放、疾跑抑制平衡摆臂）重写为双足跳 vs 跃出，并修掉 `UpBody`+`UpperBody` 累加导致的双倍前倾。对照图 `jump-walking-vs-sprint.png`（sha256 `c31fe504fe7bf6fd2adf8dee1d8795fdab78de6e3ecc8e58c914e3e07a3905e3`）、`walking_jump-angles.png`（`0c59fa2eba1222244e98fb47b80591518a81e65a637af4a2f2da393477ce13e4`）、`sprint_jump-angles.png`（`dac5020ffd58fbb42d256e7dc9187c2259462fca880d70a51933a1e3f49d66fe`）。
- 玩家布娃娃物理修复（2026-12-16）：完整 `MobPose` 注入补齐提供方要求的六段非空半尺寸，消除 `MobPoseCapture.extentsFor` 的必现 NPE；移除 `getXRot()` 视角俯仰对整具尸体初始朝向的污染；细分关节重力改用当前关节角旋转后的力臂；高帧率零子步帧不得进入休眠；地面检测从变形矩阵变换骨骼静止枢轴取得真实关节位置，按每个末端所在列采样地形，手/脚使用末端半径；地面约束使用与绘制一致的根旋转，地形变化使休眠缓存失效。证据：`KineticRagdollSubJointTest`、`KineticRagdollStatePhysicsTest`（真实内置 Steve 骨架/状态）、`RagdollifiedPhysicsFixtureTest`（真实 Ragdollified 1.2.2 六刚体/JBullet）与 `RagdollOfflineVisualTest`；`ragdollPhysicsTest` 10/0；全量 `1030/0/0/12`、processorTest `11/0`；最终 JAR 见 §0。边界：未启动客户端，Jolt 与真实 Forge/GPU 观感、自定义骨链和非单位缩放未验收。
- 玩家布娃娃视觉对照补验（2026-12-17）：把原先混在同一张图里的普通死亡与爆炸冲击拆成三条序列。无冲量对照在落地后（tick 60–240）断言 `torsoY` 不高于落点 +0.04 且 `<0.30`、`torsoUpY<0.35`；爆炸序列在 tick 100 注入全局速度增量，断言峰值抬升 `>0.5`、过顶后 30 tick 内落地、之后不再 `>0.30` 且终态线速度 `<0.25`；靠墙序列加入静态墙近面 `z=+0.70`，断言全时段不穿透（`maxZ<=nearZ+0.06`）、实际接触墙、最低点高于地面余量、终态 `torsoY<1.0` 且 `torsoUpY<0.7`（实测约 `0.925 / 0.57`，呈倚墙塌坐而非站立），并输出墙体可见的侧视与前斜视。证据图：[无冲量侧视](figures/ragdoll-control-side.png)、[爆炸弹道侧视](figures/ragdoll-blast-side.png)、[靠墙侧视](figures/ragdoll-wall-side.png)、[靠墙前斜视](figures/ragdoll-wall-front.png)；其余视角文件在同一目录。`ragdollPhysicsTest` 10/0、全量 `1030/0/0/12`。前一版红圈中的 5.30s 腾空对应本序列 5.00s 测试注入的速度增量（弹道顶点附近），不是无冲量死亡自行浮起；上一版没有对照组、也未标注冲量时刻，现已修正展示与断言。
- 玩家布娃娃惯性/爆炸动作补强（2026-12-17）：细分关节恢复“受击惯性”，对刚体线速度作 0.07s 一阶低通后求相对加速度（扣除六刚体均值，排除自由落体/整体平移），力矩 `-(jointRotation·rest) × a_relative × inertia`；`RagdollSecondaryTrajectoryTest` 以提供方真实轨迹驱动生产状态，测得普通倒地膝/肘最大屈曲 >12°，爆炸（按 ClientRagdoll 的距离/质量份额+外扩方向的真实分布冲量）膝/肘 150°/145°，明显大于无惯性时的 84°/27°。爆炸视觉改为该分布冲量（`ragdoll-blast-*.png`）后出现翻滚与折叠，不再是整具同速平移。墙距扫描（0.30~1.20）显示 1.20 时收成坐姿（`ragdoll-wall-*.png`），0.70~1.00 仍为提供方六刚体求解器的斜靠边界；KINETIC 未修改提供方物理。另将地面防穿透从“每帧叠加冲量”改为“0.08s 消除穿透的目标角速度、不反向叠加”，但真实轨迹下仍会因末端在模型坐标中的深度检出而饱和（未改观，属已知遗留）。`ragdollPhysicsTest` 12/0；全量 1032/0/0/12。
- 第一轮多角度实渲染审查：侧视放大发现旧稿躯干后仰、双腿角度接近导致侧视重合成一条腿、小臂未参与、0.82 秒尾段超出滞空窗口。修正符号与错腿收腿后重渲染，`analysis/anim_render.py` 新增 `--fixed-frame`（逐帧自动取景会把腾空高度归一化掉），`analysis/jump_review.py` 输出五角度固定取景图。证据：`build/verification/animation/walking_jump-angles.png`（sha256 `7d4028d5b7e99818e735299c8d7a273ef4231dfb6f90e41e2b386b88a2594e82`）、`sprint_jump-angles.png`（`87dabf33651a1049f01852ee3fd5eeceacde5f63b47d5ac7adb36a2f8211e22b`）；守护 `MovementAnimationAssetTest`。默认动画契约仍是 362 条，modelHash 随动画内容更新为 `d61ecaf47313e1fb99fec7584b9d89fe15da2e1dde2d5c7788849eaa2f3edb16`。

- 玩家自研布娃娃物理（2026-12-18，实验分支 `exp/player-ragdoll`）：玩家死亡不再是 Ragdollified 的六刚体，而是 KINETIC 自己用 Zarith（可选前置、不打包）的 Jolt 跑 15 段刚体（骨盆/胸口/头、上臂/前臂/手、大腿/小腿/脚）+ 14 个 SixDOF 关节，重力按 1 格≈1 m 取 9.81 格/秒²。肘/膝单轴铰链，肩/髋/脊柱/颈/腕/踝用扭转+双轴摆动；关节限制取保守活动度（太大对折成团），并把限制放宽到包含死亡姿态保证首帧逐骨骼一致（`L = C⁻¹ Dp⁻¹ D C L0`）。只对相邻/相贴的刚体对禁用自碰撞（否则四肢穿入躯干）；地形为尸体周围的方块碰撞静态盒；刚体碰撞盒取最小半轴 15% 的圆角盒（近似直角盒，避免小肢体被 Jolt 默认 0.05 凸半径变成球）；接触穿透容差 0.003；出生时把捕获姿态整体平移到刚好贴地（捕获脚可低于实体原点 1.5cm），不动关节角；刚体慢到阈值 45 步视为睡着（Jolt 睡眠 + 低速度窗口兜底）；爆炸致死从 DamageSource 爆心给初速度（仰角 30–60°、10 格/秒、距离衰减），之后 `applyBlast` 按距离分配速度增量（每刚体份额 0.6–1.3）。Ragdollified 让位：`isRagdollEnabledFor` 对玩家返回 false 的 mixin、丢弃玩家 `RagdollSpawnPacket` 的 mixin（均 require=0），`PlayerRagdoll.Enabled=false` 或 Zarith 缺失时回退旧提供方路径。证据：`PlayerRagdollPhysicsTest` 7 项（首帧一致、落地并入睡、肘膝胸峰值弯曲、关节限制、爆炸与靠墙、自由飞行段按 y=c+bt+at² 拟合得 g=9.81±1、死亡后爆炸唤醒并再次落地）、`PlayerRagdollOfflineVisualTest` 4 项（无冲量/爆炸/靠墙/死亡后爆炸 CPU 深度图）；`ragdollPhysicsTest` 23/0，全量 `1032/0/0/12`。图：[无冲量侧视](figures/player-ragdoll-control-side.png)、[爆炸侧视](figures/player-ragdoll-blast-side.png)、[靠墙侧视](figures/player-ragdoll-wall-side.png)（其余视角同目录）。多轮黑盒视觉审查后修正：时间标签曾按 20 tick/s 换算（显示值=真实秒数×3，看起来像慢动作/反重力），已改 60 tick/s 并加密弹道帧、标注 `com` 质心高度与图例；墙在倒向一侧 z=−1.30，墙距按完整 OBB 支撑计算（先前误用单轴投影），终态 −0.003 即压入 3mm 贴墙，physics 测试断言终态与墙的距离 ≤1cm；爆炸为从骨盆下 0.2 格的径向分布冲量（仰角 25–60°、每刚体份额 0.6–1.3，图题标注 radial、10 格/秒），在 9.81 下顶点约 5.7m、约 2.0s 落地，落地瞬间最低角点 −0.025、10.12 回到 −0.004、10.17 −0.012，10.33 起在 −0.004 内；爆炸落地后 10.5/10.75/11/11.5/12/13s 帧显示姿态缓慢趋于静止（COM 0.379→0.325；10.33 的 up=−0.386 在 10.50 翻到 +0.444，终态 +0.345，属一次 head-first 落地后的半翻身，非大回正）。第六轮黑盒视觉审查（只看渲染图）结论为「可作为交付证据」；遗留备注：控制序列 1.0–1.4s 为双脚着地时的被动屈膝塌陷（无主动姿态控制），blast 落地瞬间 10.07 最低角点 −0.025（超出 3mm 接触容差，10.12 回到 −0.004，10.17 −0.012，为冲击瞬态），终态是贴地半折叠而非 control 式平躺；径向爆炸冲量图上只体现竖直弹道与翻滚，横向位移未单列。关节处仍可能有小范围接触穿插。边界：未启动客户端，真实 GPU/多人同步/多尸体帧时间未验收；只支持内置 Steve 15 段骨架。
- 死亡后爆炸冲量接入（2026-12-18，`exp/player-ragdoll`）：客户端 `ClientboundExplodePacket` 通过 `ClientPacketListener.handleExplosion` 的 RETURN 注入（`require=0`）进入 `PlayerRagdollService.applyExplosion`。每具仍存在的玩家布娃娃按刚体到爆心距离施加 `2×power` 范围内线性衰减的径向速度（基准 `EXPLOSION_MAX_SPEED=10` 格/秒，仰角下限 25°，与原版 `power×2` 范围一致）；只有至少一个刚体被推动才清 `settled` 并重新步进。布娃娃生成后 2 tick 内跳过爆炸包，避免致死爆炸的 `DamageSource` 初速度与包冲量重复。新增 `PlayerRagdollPhysicsTest.explosionAfterDeathWakesAndThrowsTheCorpse`（范围外不生效、范围内唤醒、近处比远处快、抬升 >1 格、再次入睡）与 `PlayerRagdollOfflineVisualTest.explosionThrowsTheSettledCorpse`（16 帧离线深度渲染，图 `player-ragdoll-explosion-{side,front}.png`）；`ragdollPhysicsTest` 23/0，全量 `1032/0/0/12`，processorTest 11/0；JAR 见 §0。边界：未启动客户端，真实爆炸包时序/多人/GPU 未实机验收；注入失配时只是尸体不响应后续爆炸。
- 玩家布娃娃物理源码核对后的修复（2026-12-18，`exp/player-ragdoll`）：对照 Zarith 0.4.0 源码修掉四处原有问题。① 生产路径此前从未添加地形静态盒（`addStaticBox` 只有测试调用）——新增 `PlayerRagdollTerrain`：以骨盆为中心扫 7×7×6 格方块，`BlockState.getCollisionShape` → `toAabbs()` 转静态盒（单块 >8 个 AABB 取整块包围盒；未加载区块不记已扫；总预算 320），新增累计到 64 后调用 `optimizeBroadPhase`，并随骨盆移动在每步后补扫新位置。② 释放顺序：先 `removeAllConstraints` 再关约束句柄（约束改存 `TwoBodyConstraint` 而非 `TwoBodyConstraintRef`），`removeAllBodies` + `destroyAllBodies` 后才释放形状与 `GroupFilterTable`，最后 `forgetMe()` + `PhysicsSystem.close()`；`BodyCreationSettings`/`MassProperties`/`SixDofConstraintSettings` 在用后 finally close，`create()` 失败时关闭半成品。③ 客户端不再借用 `ZarithJolt.sharedTempAllocator()`（Zarith 服务端 `PhysicsSpace` 的同一条非线程安全 `TempAllocatorImpl`），改用自己的 32MB `TempAllocatorImpl`。④ 新增 `PlayerRagdollPhysicsTest.terrainVoxelShapeBecomesStaticBoxes`（5×5 个 `Shapes.block()` 共 25 个静态盒，落地并入睡）与 `emptyVoxelShapeAddsNoBoxes`（空形状不加盒、尸体照常下落），测试也改用自有 allocator。`ragdollPhysicsTest` 25/0，全量 `1032/0/0/12`，processorTest 11/0；JAR 见 §0。边界：未启动客户端，真实 Level 的区块/方块回退路径由上述形状级测试与编译保证，未实机验收。

- 玩家布娃娃连续死亡与远处时停修复（2026-12-19，`exp/player-ragdoll`）：① 本地玩家重生时客户端复用同一实体 id，旧尸体仍占用 `INSTANCES[entityId]`，第二次死亡因此被当成已有实例而消失。现改为活跃尸体按 KINETIC 单调实例号存储，实体 id 只做死亡探测/排队去重；相机绑定、活体渲染让出和本地玩家保护按该实体 id 的最新实例查找，旧尸体与新尸体可并存。② 绘制距离此前同时阻断物理步进，导致远处未倒下的尸体在玩家回来时从头开始倒。现在距离只控制绘制，所有保留尸体仍按 32 具预算推进（近景 8 具 60 Hz、其余 20 Hz），不再冻结时间。新增 `latestInstanceKeyHandlesRepeatedEntityIds`；`ragdollPhysicsTest` 34/0。边界：未启动客户端，实际多人/GPU 观感仍需实机确认。
- TaCZ 子弹起点与玩家受击形状修复（2026-12-20，`exp/player-ragdoll`）：① TaCZ 1.2.0-hotfix 的完整子弹构造器把实体放在 `xOld + (x − xOld) / 2` 的半 tick 旧位置，移动中射击会从身体侧后方出弹；`TaczBulletSpawnMixin` 在完整构造器 TAIL 改为服务端当前眼位并同步私有 `startPos`（距离衰减也使用它）。自检用真实枪械索引 `tacz:qr_24` 调用公开 9 参构造器，`xOld=0.5`、当前 `x=1.0` 时实体位置与 `startPos` 都是 `(1.0, 101.62, 0.5)`，不是旧位置 0.75。② 原玩家命中形状是内置 `2_steve` 中性静态形状、只按当前姿态和位置，且 TaCZ 历史 AABB 与动画模型错位；新增 `TaczHitboxHistoryMixin` 在 TaCZ 同一 `HitboxHelper.onPlayerTick` 相位采集服务端姿态，`HitPoseFactory` 按内置 `2_steve`/`1_alex` 的主动画与枪械叠加动画求值站姿、卧姿、头部转动、胸段侧弯、四向身体朝向与步态相位，`TaczHitResolver` 按与 TaCZ 相同的 ping 样本、历史 AABB/速度交叉校验、`(ServerHitboxOffset−5)×velocity` 原点平移与镜像过滤重算单/多目标。候选玩家在子弹扫掠盒外按 `2 + min(16, 0.8×ping)` 有界扩展，最多 96 个；超限、样本缺失、非内置模型、骑乘或异常回退 TaCZ 原结果，动画 rig 不可用与模型确实未命中分开（前者不否决原 AABB）。枪械动画提供者只在 TaCZ 存在时注册，公共命中层不引用 TaCZ 类型。③ 验证：带 TaCZ 的 `KINETIC_SELFTEST=1` 为 `TOTAL=109 FAIL=0`（含真实位置差历史样本四向补命中、卧姿腿/头脚分区、真实子弹构造器与三个 handler/provider 反射）；无 TaCZ 为 `TOTAL=74 FAIL=0` 且日志跳过 TaCZ 断言；全量 1040/0/0/12，`ragdollPhysicsTest` 34/0，`processorTest` 11/0；最终 JAR 见 §0。边界：未启动 Minecraft 客户端，真实客户端开枪/伤害结算/GPU 视觉、未知枪械动画类型、潜行/骑乘、TaCZ `HeadShotAABBConfigRead` 自定义头部盒、以及单目标路径否决后的非玩家后继仍未实机验收。 ④ 离线审查图直接调用生产 `HitPoseFactory.build` 渲染（`TaczHitPoseFigure` / `TaczHitPoseGifFrames`，`analysis/hitbox/make_tacz_gifs.py` 合成）：循环 GIF 位于 `docs/status/figures/tacz-hit-{walk,run,stand-turn,prone-bend,prone-crawl,four-directions}.gif`，静态多帧位于 `docs/status/figures/tacz-hit-{locomotion,four-directions,standing,prone}.png`。图例：灰色实体面=模型，橙色粗线=HEAD 受击盒，青色细线=BODY 受击盒，浅灰框=仅用于固定取景的参考边界。`HitPoseFactoryTest` 与 `Diag*` 定向回归通过。
- 玩家受击箱内外层皮肤配置（2026-12-20，`exp/player-ragdoll`）：① 新增服务端配置 `PlayerHitboxOuterSkin`（`ServerConfig.PLAYER_HITBOX_OUTER_SKIN`，默认 `false`；存档 `serverconfig/kinetic-server.toml`）选择两套受击箱：默认只烘焙内层皮肤基础矩形（2_steve 站姿 35 盒、1_alex 36 盒），设为 `true` 后在内层基础上并入 Hat、Jacket、袖子、裤腿以及 `UpBody` 上未膨胀基础立方体的外套副本（2_steve 46 盒、1_alex 47 盒）；这是受击箱尺寸扩展，内层盒始终保留，内层命中仍有效，不要求先命中外层。识别规则排除手/脚（其 `inflate` 不代表外层叠加），并保留全部内层几何，因此外层是内外层并集的可见边界。② `PerBoneBoxes.bakePerCube(..., includeOuterLayer)` 生成两套模板；`HitPoseFactory` 按 model+layer 双缓存，`rigFor` 在配置层变化时重建 builder；`ProjectilePlayerHitQuery.cachedRig` 按层刷新，共享 ProjectileUtil、LR、近战与 TaCZ 路径均读取同一服务端配置。`RigTemplate.drivesGeometry` 让无受击盒的控制骨骼（如 Alex idle 的 `molang` 变量载体）跳过动画通道，避免无几何表达式拖垮整副 rig。③ 验证：`HitPoseFactoryTest.innerSkinIsDefaultBoundaryAndOuterLayerIsOptIn` 覆盖两模型内外层盒数与帽檐高度带射线；带 TaCZ 服务端自检 `TOTAL=116 FAIL=0`（35→46 盒、顶部 2.0→2.03125、内层帽子带落空/外层命中、切回内层缓存刷新），无 TaCZ 服务端自检 `TOTAL=81 FAIL=0`；全量 1041/0/0/12、`ragdollPhysicsTest` 34/0、`processorTest` 11/0；最终 JAR 见 §0。审查图已按默认内层重生成，新增 `docs/status/figures/tacz-hit-layers.png` 内/外层并排对照；`HitPoseFactoryTest` 与 `Diag*` 定向回归通过。边界：未启动 Minecraft 客户端，真实客户端画面/伤害结算未实机验收；外层识别依赖内置模型命名与重复几何约定，未知模型仍按 TaCZ/原路径回退。
- 真实玩家皮肤离线审查（2026-12-20，`exp/player-ragdoll`）：① 使用用户提供的 64×64 真实皮肤（标准 4px 手臂、内层基础皮肤 + 外层叠加层）在内置 `2_steve` 上做带贴图渲染，皮肤样本保存在 `build/figures/skins/yin-yue-jun-2.0.png`（未纳入仓库）。② 新增 `analysis/hitbox/tacz_textured_hitbox_render.py`：按生产 `HitPoseFactory` 同样的主/枪械动画合并方式和 `PerBoneBoxes` 的内外层、逐立方体、分区规则计算盒，渲染时使用真实姿态的 OBB 角点而不是骨骼局部坐标；`analysis/anim_render.py` 增加 `math.min/abs` 等 Molang 函数、身体朝向旋转、按视角选择朝前盒边和受击箱线框叠加。图例：贴图模型=真实皮肤，橙色=HEAD 受击盒，青色=BODY 受击盒；默认图只画默认内层的盒，`tacz-skin-layers.png` 左列隐藏外层后画内层盒、右列完整皮肤画外层扩展盒。③ 审查首轮发现审查渲染器把受击盒画在骨骼局部坐标上（只额外旋转身体朝向），导致盒体保持直立、与动画模型错位；已改为使用 `PerBoneBoxes` 生成的姿态后世界角点并重新出图。这是审查工具缺陷，生产 Java 形状求值/命中路径未改动。④ 输出 `docs/status/figures/tacz-skin-model.png`（干净皮肤四视图）、`tacz-skin-actions.png`（六动作默认内层多帧）、`tacz-skin-layers.png`（内/外层）与 `tacz-skin-{walk,run,stand-turn,prone-bend,prone-crawl,four-directions}.gif`。脚本自检：站姿按规则构建 35 内层/46 外层盒，与 `HitPoseFactoryTest` 及自检一致；未启动 Minecraft 客户端，未改变生产命中/伤害逻辑，也未做真实客户端画面验收。
- GD656Peek 探头姿态接入（2026-12-20，`exp/player-ragdoll`）：① 针对 GD656Peek `0.1.1-1.20.1-forge`（SHA-1 `8c3f2ff6ee8ceedcec1901bb6b3ac51b6730fbe1`）新增只读兼容层 `Gd656PeekCompat`：反射服务端 `PeekServerRuntime.getCurrentAngle/getCurrentOffset`，按 tick 缓存；`ProjectilePlayerHitQuery` 在原有玩家空间旋转换算前施加 GD656Peek legacy 侧倾的逆仿射 `Ry(-bodyYaw)·Rz(angle)·T(0.15·angle/15)·Ry(bodyYaw)`，逐骨骼形状、静态回退、TaCZ 样本与近战共用；不支持姿态的膨胀 AABB 用同一逆变换并把交点比例投回世界线段。② 候选收紧：`ProjectileUtilMixin` 将 `Level.getEntities` 的搜索盒横向扩大 1.5 格后，把非探头候选收回到调用方原搜索盒，只有正在探头的玩家能获得额外候选机会；LR 自有枚举使用同一 `preserveCandidate`。TaCZ 复核前按 `canHit` 丢弃 GD656Peek `getHitResult` HEAD 绕过 TaCZ 过滤留下的玩家原结果；多目标候选预算超限的整发回退也先剔除这些结果。③ 客户端：`ReplacePlayerRenderEvent` 改为 `EventPriority.LOWEST`，当 GD656Peek 因 PlayerAnimator 分支跳过 legacy 全侧倾、而 KINETIC 即将接管自定义玩家渲染时，`Gd656PeekRenderCompat` 补同一 PoseStack 变换；无 PlayerAnimator 或关闭 better model 时不重复。④ 验证：`Gd656PeekCompatTest` 以 JOML `Matrix4f` 对照 `PoseStack` 的 `rotateY/rotateZ/translate/rotateY` 顺序，覆盖 ±15°/±30°、四向 yaw、正逆往返，并证明真实 `2_steve` 头部在侧倾后仍命中 `HEAD`、yaw 0 的同一射线在直立形状落空；临时把 GD656Peek jar 加入运行时（本地 Maven、离线重映射）后，TaCZ 服务端自检 `TOTAL=117 FAIL=0`，日志确认服务端按玩家读取到 `angle=-15.0`；恢复构建前的无该模组基线仍为 `TOTAL=116 FAIL=0`。⑤ 无 TaCZ 基线 `TOTAL=81 FAIL=0`；全量 `1046/0/0/12`、`ragdollPhysicsTest` 34/0、`processorTest` 11/0；最终 JAR 见 §0。边界：未启动客户端，真实画面/GPU、PlayerAnimator 上半身侧弯（KINETIC 下统一为整体侧倾）、高延迟角度历史与客户端关闭 KINETIC 玩家渲染的混合组合未实机验收；实现见[GD656Peek 探头姿态](../architecture/integration/gd656peek.md)。
- GD656Peek 接入自检与隐患修复（2026-12-20，`exp/player-ragdoll`）：① `ProjectileUtilMixin` 的候选扩大在形状层 `HitShapeToggle.disabled=true` 时直接跳过，避免关闭玩家命中形状后仍扩大所有投射物查询。② `TaczHitResolver` 的多目标路径在候选数超过 `96`、整发回退原数组之前，先按同一 `canHit` 过滤 GD656Peek 原 Mixin 绕过 TaCZ 过滤的玩家结果，堵住预算超限路径重新漏回非法命中的缺口。③ 服务端可选自检不再只验证类/getter 存在：临时构造 GD656Peek `ServerPeekState` 并写入 `currentAngleDeg=-15`，断言 `Gd656PeekCompat.activeLean` 实际读回 `-15.0`，覆盖按玩家状态读取链。④ 回归：全量 `1046/0/0/12`、`ragdollPhysicsTest` 34/0、`processorTest` 11/0；带 GD656Peek 的 TaCZ 服务端自检 `TOTAL=117 FAIL=0`（日志 `angle=-15.0`）；无 GD 的 TaCZ 基线仍须保持 `TOTAL=116 FAIL=0`，无 TaCZ 为 `TOTAL=81 FAIL=0`；最终 JAR 校验值见 §0。边界仍为未启动客户端，真实画面/GPU、PlayerAnimator 上半身侧弯与高延迟角度历史未实机验收。
- 外层皮肤配置下 TaCZ 精确受击箱回退修复（2026-12-21，`exp/player-ragdoll`）：① 真实持枪服务端自检复现：目标持 `hk_mp5a5`（smg）、`aa12`（shotgun）、`m700`（sniper）、`m1866`（dmr）、`m249`（mg）等枪时，`TaczGunPoseProvider` 原实现直接把 `getType()` 拼到 `tac:hold:` / `tac:aim:` / `tac:run:` / `tac:climbing:` / `tac:climb:` 后；这些枪型动画名在内置 `tac.animation.json` 中不存在，`HitPoseFactory.build` 返回 `null`，`TaczHitResolver` 将整组形状判为 UNAVAILABLE 并保留 TaCZ 原 AABB。该缺口与 `PlayerHitboxOuterSkin` 同时出现时表现为“开了外层皮肤后精确箱坏了、自动退回原版”，但根因是枪型分类与客户端不一致，`PlayerHitboxOuterSkin` 的 35/46 盒和图层缓存本身正常。② 修复：`TaczGunPoseProvider.animationType` 与客户端 `TacCompatInner.getGunTypeAnimation` 对齐，`pistol` / `rpg` 保留（忽略大小写），其余 `rifle` / `smg` / `shotgun` / `sniper` / `dmr` / `mg` / 未知类型统一为 `rifle`；同时对齐客户端 `ConditionTAC` 的按枪 id 覆盖，内置资源确有 `tac:<prefix>$<gunId>`（例如 `tac:hold$tacz:minigun`）时优先使用，否则回到枪型动画；`HitPoseFactory.hasGunAnimation` 只在当前目标模型/当前层的内置 `tac.animation.json` 中查到该名字时才放行，不新增网络包或配置。③ 回归：`HitPoseFactoryTest.everyBundledTaczGunTypeBuildsForBothSkinLayers` 覆盖 8 个枪型串 × 两套内置模型 × 内外层 × 5 个前缀，`perGunCustomAnimationsBuildForBothSkinLayers` 覆盖 15 个内置 `$gunId` 名称；TaCZ 专用服务器自检新增 9 把真实枪（含 `tacz:minigun`）× 5 个状态（站立/行走/奔跑/趴下/趴下移动）× 内外层，逐项校验 live 动画名、形状可构建、真实 `EntityUtil.findEntityOnPath` 命中且不走 fallback、历史样本动画同步、外层帽檐带独有命中。TaCZ 自检 `TOTAL=404 FAIL=0`（默认内层和启动即外层均 404/0；116 基线 + 288 条新检查），无 TaCZ `TOTAL=81 FAIL=0`，临时装 GD656Peek `TOTAL=405 FAIL=0`（日志 `angle=-15.0`）。全量 `1048/0/0/12`、`ragdollPhysicsTest` 34/0、`processorTest` 11/0；最终 JAR 见 §0。边界：未启动客户端，真实客户端开枪、逐枪视觉、伤害结算、开火/换弹帧的枪械动作、非 TaCZ 枪械及其他姿态仍未实机验收；按枪 id 覆盖遵循与客户端相同的“当前内置模型资源包含该动画名”条件。
- 接手定向修复（2026-12-21，`exp/player-ragdoll`，基线 `86ab894`）：① 按用户裁决删除越界近战门控 `MeleeAttackMixin`、其 mixin 注册、`ProjectilePlayerHitQuery.meleeCovers` 与自检近战段，近战恢复原版（D-02）。② 修复 roaming 超过 64 个名称的增量漏记与报告链未捕获异常：`LocalRoamingStruct` 在容量满时拒绝新名称，零值新名称也记录且计数；`LocalPlayerStateReporter` 上报前过滤空/超长名称与非有限值并限制在 wire 上限内，不再抛异常（D-21/A-20）。③ 修复 `EntityModelData.isMoving` 为绝对值阈值、`BoneSnapshot.copyFrom` 的自身隐藏通道、`kinetic.bone_pivot_abs` 返回模型空间 pivot 并注册旧别名 `kinetic.bone_absolute_pivot`（D-03/D-04/D-05）。④ 修复普通副手渲染参数（D-14）；Curios 三个装备查询在异步 worker 上读取提交前由渲染线程捕获的不可变 `CuriosSnapshot`，渲染线程仍实时查询，无快照时失败关闭（D-15）。⑤ 自研布娃娃遵守 `RealCamera.DeathRagdollBinding`（D-16）、头内 0.5 格半径强制背面裁剪（D-17）、空贴图不创建接管实例且 materialize 再检查（D-18）、active+pending 共用 `MaxRagdolls` 总上限并按距离淘汰最远尸体（D-19）；伤口 `WoundRenderType` 缓存键加入 cull（D-20）。⑥ TaCZ 单目标原玩家命中被否决/过滤后按 TaCZ 同候选盒/过滤/固定 AABB 补查后方非玩家目标（D-07）；箭端到端自检改为非致死 `baseDamage=1`，断言命中后猪掉血 3 点、存活且箭被移除（D-13）。⑦ D-01 评估结论：仓库 Linux `libkinetic.so` 不含 JNI `nImport/nRelease`（Windows `kinetic.dll` 仅有相关字符串），无 native 源码、生产 resolver 仍拒绝 v3；作为阻塞记录，未冒充恢复。⑧ D-11 部分修复：`CtrlBinding.run` 改用 `MovementFacts`（本地读实体状态、远端读逐 tick 位移测量），但 `kinetic.xxa/yya/zza` 仍来自服务端旧输入轴，需客户端输入投影/协议设计。验证：全量普通测试 `1069/0/0/12`；`ragdollPhysicsTest` 36/0（`PlayerRagdollPhysicsTest` 18 项）；`processorTest` 11/0；无 TaCZ 专用服务器自检 `TOTAL=81 FAIL=0`；TaCZ 自检 `TOTAL=405 FAIL=0`（含“玩家在前、僵尸在后”单目标后继场景）；`build -x test` 成功，JAR 17,969,365 字节，SHA-256 `e37932e56b3b0fe092a4492e0b383fecd9404fd214a22a60ab1960a07a1e3155`；`check_docs.py`、`check_complexity_relationships.py`、`git diff --check` 通过。定向变异验证：临时还原 roaming/isMoving/BoneSnapshot/bone_pivot_abs/副手修复后，新增测试 11 项中 10 项失败（`BoneAbsolutePivot` 两项、`LocalRoamingStruct` 两项、`LocalPlayerStateReporter` 两项、`BoneSnapshot` 两项、`EntityModelData` 一项、副手源码护栏一项），随后完整还原。未运行：GD656Peek 自检（环境与旧记录说明见上文）、LR 自检、独立 addon 测试、真实 Minecraft 客户端/双端 LAN/GPU/真实伤害回调。剩余阻塞：D-01 需上游 native 制品/源码或产品契约裁决；D-09 native 渲染失败回退、D-08 扩展接线等既有项未在本轮处理；真实客户端与外部模组组合仍需实机验收。
- 阻塞裁决落地（2026-12-22）：① D-06 按用户裁决将 raw `visible_bounds_width/height/offset` 明确记录为 inert 输入并丢弃，更新 Model Schema、转换架构与格式已知问题，不扩展当前表示。② D-08 按用户裁决标为未接线、不承诺公共 API，补 API Javadoc 与架构/状态说明。③ D-10 扩宽 roaming 模型键：`Hash256.roamingHash()` 改为 64-bit 前 8 bytes，wire `RoamingState.model_key` 由 `fixed32` 改为 `fixed64`，客户端/服务端存储、planner、reporter、属性跟踪与测试全链路改为 long；协议提升到 `0.5.0-unstable`，同步 Proto 快照、标准、术语、协议/一致性/支持状态与冻结 wire golden；按裁决明确单变量 roaming 删除不支持（仅保留整命名空间清空）。④ D-11 按用户裁决在 `KineticBinding` 新增 `kinetic.move_forward` / `kinetic.move_strafe`（与旧 `input_vertical`/`input_horizontal` 同源的位移+视图偏航推算），新增纯函数单测，保留旧 `xxa/yya/zza` 并记录其徒步不可靠。⑤ D-12 核实 `RealCameraBindingInner` 已有 150 ms 最近有效绑定保持（`recentOrEmpty` 按相机实体 UUID 与时间窗），补源码护栏测试并文档化“只短暂保持、无更长回退源”。⑥ D-01/D-09 源码定位：`456123739/YesSteveModel-Native` 含 legacy v3 模块与 `nImport/nRelease`（CI 仅 Windows x64），`NRGmc/YesSteveModel-Native-fork` 当前 HEAD 移除 legacy、父提交仍保留；KINETIC 源码/制品包名与描述符需改写，当前 Linux `libkinetic.so` 无 legacy 符号。D-01 恢复仍需跨平台 native 制品与真实 v3 语料；D-09 的 native `ModelState::Extract` 失败路径需修改源码并重建/KINETIC 制品，均未在本轮伪造为已修。验证：全量普通测试 `1072/0/0/12`；`ragdollPhysicsTest` 36/0；`processorTest` 11/0；无 TaCZ 专用服务器自检 `TOTAL=81 FAIL=0`；TaCZ 自检 `TOTAL=405 FAIL=0`；`build -x test` 成功，JAR 17,969,633 字节，SHA-256 `a6da53e7318ef48dbc54add2f5949ff0b3c2ccffff35272245e4c5f04d2edd6a`；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。未运行：GD/LR/独立 addon 自检、真实客户端/双端 LAN/GPU/真实伤害；protocol 0.5 的旧 peer 拒绝与真实双端未实机验证。
- 产品范围收窄（2026-12-22，docs-only）：按用户裁决，KINETIC 只保留内置 `2_steve` / `1_alex` 两个玩家模型，产品定位为原版风格动画模组，不开放玩家自定义模型导入、选择、导出、目录、授权或分发。`docs/product-decisions` 将 `REQ.create-and-select-models`、`REQ.understand-content-rights`、`REQ.portable-model-artifact`、`REQ.preserve-model-semantics` 标为 Superseded，12 个自定义模型相关决策包标为 `Disposition: superseded`，`selection-and-attribution` 的创作者署名子决策也单独标为 superseded；生命周期与联机需求改为内置玩家模型语义；HANDOVER、支持状态、已知问题、构建、迁移、概念和架构入口同步更新。D-01/D-06/D-08/D-09 按范围关闭，D-10/D-11 保留。验证：`python3 docs/tools/check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py --source-root src/main/proto`、`git diff --check` 通过；本机强制重跑全量 `1072/0/0/12`、`ragdollPhysicsTest` 36/0、`processorTest` 11/0、无 TaCZ 自检 `TOTAL=81 FAIL=0`、TaCZ 自检 `TOTAL=405 FAIL=0`、`build -x test` 成功（JAR 17,969,633 字节，SHA-256 `a6da53e7318ef48dbc54add2f5949ff0b3c2ccffff35272245e4c5f04d2edd6a`）；未改 Java/native 代码，未删除仍残留的 v3 实现或测试。
- 玩家真实受击箱收口（2026-12-23，`exp/player-ragdoll`，基线 `4fec9f1`）：① 通用/LR/TaCZ 形状入口按本候选自己的原版 AABB 做射线起点守卫；形状原点补模型渲染 `+0.01` 与蹲伏渲染前 `-0.125`，并按 GD656Peek 实际矩阵区分“侧倾外的蹲伏偏移”和“侧倾内的模型 `+0.01`”。② 支持姿态增加 `CROUCHING`（`sneaking`/`sneak`），对空中、爬梯、创造飞行、激流、鞘翅、真实游泳、骑乘、睡眠等客户端可抢占姿态统一回退；卧姿移动改用 `climb`。新增 `PlayerHitPoseClock` 按服务端 tick/状态起点镜像主频道时间，替换 `walkAnimation.position()` 的步幅相位；仍不复制客户端 2 tick 过渡和网络延迟。③ 头部在所有动画层和枪械覆盖之后按客户端语义叠加 `headPitch`/`netHeadYaw`。④ 删除资源失败时套旧静态 `2_steve` 的回退，改为该候选/路径回退原版膨胀 AABB；修正 `ProneTransform` 的放平方向；查询 scratch 和 Mixin 暂存改线程隔离，缓存 map 加线程安全包装，TaCZ 历史容量首次采集后冻结。⑤ TaCZ：非玩家命中改用 `HeadShotAABBConfigRead`（无配置才眼高 ±0.25）；单目标模型把玩家命中推远后补查并比较最近非玩家；过滤按字节码区分单/多目标的同载具乘客；历史样本核对 AABB 六个边界；主频道与开火/换弹/近战一次性覆盖频道分别求值并叠加，时间分别取 `baseTimestamp + shootTimestamp`、`reloadTimestamp`、`meleeTimestamp`，按 PLAY_ONCE 夹末帧。⑥ 回归：全量 `1082/0/0/12`、`ragdollPhysicsTest` 36/0、`processorTest` 11/0、无 TaCZ 专用服务器自检 `TOTAL=86 FAIL=0`、TaCZ 专用服务器自检 `TOTAL=423 FAIL=0`；新增单元覆盖守卫盒、蹲伏/侧倾偏移顺序、无枪头部后处理、移动卧姿、PLAY_ONCE 夹帧、枪械主/覆盖频道优先级与时间戳换算；TaCZ 自检新增单目标非玩家重排、自定义爆头配置、单/多目标载具过滤差异，以及同步开火/换弹/近战覆盖选择与时间。`build -x test` 成功，JAR 17,988,513 字节，SHA-256 `5db36ca5be17f2855fa733f3d15daf92079aebc0ba2d6ee0b842e5e8d218056c`；四个文档检查全部通过。未运行 GD656Peek/LR/独立 addon 自检，未启动真实客户端；真实 GPU/画面、开枪伤害结算、远端动画起点时差、过渡混合及多模组组合仍未实机验收。
- 鞘翅与爬梯真实受击箱（2026-12-23，`exp/player-ragdoll`，接续受击箱修复轮）：① `SupportedPose` 新增 `ELYTRA`/`LADDER`，分类顺序对齐客户端主频道（死亡、睡眠、真实游泳、激流和乘客先拒绝；慢速 `SWIMMING` 爬行优先于爬梯；爬梯优先于创造飞行和鞘翅；鞘翅要求 `Pose.FALL_FLYING && isFallFlying`）。② 爬梯按客户端 `20 × (y − yo)` 的 float 符号选 `ladder_up`/`ladder_stillness`/`ladder_down`，`PlayerHitPoseClock` 状态键加入爬梯三态和鞘翅；梯子 `FACING` 的反方向作为 `renderYaw` 覆盖，`HitPoseSample`/TaCZ 历史保存该朝向，动画与 GD 侧倾仍用 `bodyYaw`。③ 新增 `PlayerElytraPoseTracker` 在服务端重建 `elytra_rot_z` 与 `second_order('鞘翅yaw'/'鞘翅pitch', ...)`：按服务端速度/蹲伏/头身朝向、每 tick 3 帧等效一阶滤波（60 FPS 假定）与固定 50ms 二阶步长更新，并随样本和历史保存；`AnimationPoseSampler`/`PoseExpression` 只接受这两个精确鞘翅通道。④ 通用与 LR 候选粗筛在调用方盒上统一加 `MODEL_SEARCH_MARGIN=0.75` 格，盒外只放行探头或有受支持模型形状的玩家，非玩家/不支持姿态收回原搜索盒；不读取客户端骨骼。⑤ 验证：全量 `1089/0/0/12`、`ragdollPhysicsTest` 36/0、`processorTest` 11/0、无 TaCZ 专用服务器自检 `TOTAL=94 FAIL=0`、TaCZ 专用服务器自检 `TOTAL=431 FAIL=0`；新增单元覆盖鞘翅/爬梯模型构建、翼角/弹簧/循环时间、爬梯三态、`renderYaw`/`bodyYaw` 分离，服务端自检覆盖鞘翅与爬梯模型在 vanilla AABB 外命中及梯子朝向覆盖。`build -x test` 成功（JAR 18,001,073 字节，SHA-256 `35c89d67ba3b333200af1209d096369df928c208ea73bfb23016f7161a04d1e1`），四项文档检查通过。未启动真实客户端/GPU/Windows/双端联机，GD656Peek/LR/独立 addon 未复跑；鞘翅变量和动画时钟仍是服务端近似。
- 鞘翅/爬梯真实皮肤 GIF 交付（2026-12-23，`exp/player-ragdoll`）：`analysis/hitbox/tacz_textured_hitbox_render.py` 增加鞘翅服务端重建变量、爬梯三态、最终 Head 后处理与 `render_yaw` 支持，新增 `analysis/hitbox/make_elytra_ladder_gifs.py`；使用既有 64×64 真实皮肤和内置模型/动画离线渲染 `docs/status/figures/kinetic-hitbox-elytra.gif`（40 帧）、`kinetic-hitbox-ladder.gif`（80 帧）及合集 `kinetic-hitbox-elytra-ladder.gif`（120 帧）。每帧左右并排显示默认内层与外层配置的逐盒轮廓（橙=HEAD，青=BODY）。已抽帧检查模型、鞘翅翼角/弹簧变化、爬梯三态、文字、循环与帧间变化；抽检鞘翅第 10 帧与爬梯第 5 帧，Python 盒世界的六边界与生产 `HitPoseFactory.build`（Java）输出缩放至同一模型单位后逐轴一致。这是离线纹理诊断渲染，不是 Minecraft 客户端/GPU 实机录屏。
- 玩家装死（2026-12-26，`exp/player-ragdoll`）：① 新增服务端玩家权限 capability（只持久化 `allowed`，缺键默认 false；死亡/克隆只复制权限）与 `/kinetic playdead allow|deny|status`（权限 2）。服务端状态机 `ALIVE → RAGDOLL → RECOVERING`，进入冷却 20 tick、退出响应冷却 10 tick；单会话 20 Hz 步进、同时活跃会话上限 8；撤权绕过冷却自动起身，死亡/登出/换维度清理。② 协议版本提升为 `0.6.0-unstable`，新增 ID 28 `PlayDeadRequest`、29 `PlayDeadState`、30 `PlayDeadFrame`；客户端热键默认 Alt+G 只发绝对进入/退出意图，状态/帧广播给追踪者与本人，后加入者补发首帧。③ 服务端用可选 Zarith/Jolt 运行与死亡布娃娃同一套 15 刚体/14 关节（实体局部坐标+局部地板），初始姿态由服务端命中骨架求得；客户端只接收刚体帧重建模型，不读/传客户端骨骼。恢复按分肢错峰插值回站姿。④ `SupportedPose.PLAY_DEAD` 直接使用服务端 15 刚体 OBB（`PLAY_DEAD` 固定 HEAD），静止后保留最后快照；候选余量 0.75→1.5 格；GD656Peek 侧倾忽略，TaCZ 枪械动画不叠加。⑤ 服务端替换移动包为原地/锁定朝向并取消攻击/使用/交互/丢弃/容器/挖掘和所有非 `kinetic` 命名空间 C2S 自定义负载；TaCZ 开火/换弹/近战包被挡，已预约的近战/换弹 tick 由可选 mixin 暂停；客户端清零输入并取消预测。不取消伤害/击退/摔落事件、不清空外部速度。⑥ 验证：普通测试 `1093/0/0/12`、`ragdollPhysicsTest` 36/0、`processorTest` 11/0；无 TaCZ 无 Zarith 专用服务器自检 `TOTAL=98 FAIL=0`（仅权限/默认拒绝，跳过真实 Jolt）；无 TaCZ + Zarith `TOTAL=120 FAIL=0`；TaCZ + Zarith `TOTAL=457 FAIL=0`。`build -x test` 成功（JAR 18,090,695 字节，SHA-256 `97ec70ff99da0c5610a1589d9c02579071536d36b48621d038ff0d4ed0c995f1`），文档四项检查通过。未启动真实 Minecraft 客户端/GPU/Windows/双端联机，未验证护甲/手持/披风图层、相机、键位与真实网络延迟；同时活跃装死会话上限为 8。
- 玩家装死多地形离线 GIF 与视觉父级修正（2026-12-26，`exp/player-ragdoll`）：① 新增 `PlayDeadOfflineVisualFixture`，用生产 `ServerRagdollWorld` 的 20 Hz 步进与 12 tick 分肢起身，在平地/靠墙/2.6×2.6×1 格凹坑三套离线静态盒上各导出 252 帧（站立 8、装死 220、静止 4、起身 12、恢复 8）；平地 96 tick、凹坑 86 tick 达到静止判定，靠墙在 220 tick 上限仍未触发静止判定（末 15 tick 最大位移 0.066 格）。② 新增 `analysis/playdead/make_player_playdead_gif.py`，以真实皮肤离线渲染并叠加服务端 15 刚体 OBB 受击盒（橙=头、青=躯干、绿=手臂、紫=腿）和白色模型轮廓，三列同步输出 [GIF](figures/kinetic-player-playdead.gif)（252 帧→GIF 合并相同帧 235 帧，50 ms/帧，共 12.6 s，1020×426，10,330,906 字节）与 [分镜](figures/kinetic-player-playdead-storyboard.png)（2040×1154）。③ 修正客户端布娃娃回写：`PlayDeadRemoteRagdoll` 与 `PlayerRagdollInstance` 改用 `PlayerRagdollRig.visualParents` 按模型层级找最近的被驱动祖先；KINETIC 模型的腿在 `DownBody` 下、与 `UpBody` 平级，原用物理关节父级会让腿不跟着躯干倒。`GeoBone` 保留父骨骼名，服务端 `PlayDeadBodyPose.parentBodies` 同源，离线夹具断言右腿父级为 -1、右臂为 1。④ 验证：全量 `1093/0/0/12`、`ragdollPhysicsTest` 37/0、`processorTest` 11/0；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py` 与 `git diff --check` 通过。未启动真实客户端/GPU/Windows/双端联机；GIF 是离线软件栅格化，三套地形是离线夹具静态盒，生产服务端仍是脚下局部地板；装死从静止站姿自然失衡（平地约 2 秒后开始倒下）；靠墙场景在 220 tick 展示窗口内已呈贴墙躺姿但未触发引擎静止判定。
- 装死 GIF 受击盒错位与凹坑轮廓修复（2026-12-26，`exp/player-ragdoll`）：① 根因是 `PlayerRagdollRig.BODIES` 的 `cx` 按模型 JSON 原始符号书写，而命中和原生模型渲染沿 X 镜像；`PlayDeadBodyPose` 捕捉位置用了 `-cx`，但 `PlayerRagdollSimulation` 的关节锚点、`PlayerRagdollInstance.computeSpawnPose` 和客户端两个 `measureAnchor` 仍用未镜像的 `centerX`。头/躯干/骨盆 `cx=0` 不受影响，手臂偏移 `2×6=12` 模型单位、腿偏移 `2×1.9=3.8`。现把 `PlayerRagdollRig.centerX()` 统一为 `-cx` 镜像坐标；修复后平地/靠墙/凹坑的模型几何中心与 Jolt 刚体中心最大偏差 ≤0.75 模型单位（约 0.05 格），此前为 12.2。② 手脚惯性倍率从 8/4 提高到 16/8，保持原 600 tick 爆炸后重新入睡断言通过；未放宽任何既有测试。③ `analysis/anim_render.py` 新增真实深度缓冲/图元标签和超采样轮廓掩码：模型轮廓只取最近可见表面为模型的边界，坑沿/墙体遮挡处不会透出，也不依赖模型与地形颜色差。④ 重新导出 127 帧（平地 75 tick、靠墙 71 tick、凹坑 95 tick 静止）并生成 [GIF](figures/kinetic-player-playdead.gif)（源帧 127、合并后 110 帧，50 ms/帧，1020×426，4,211,515 字节）与 [分镜](figures/kinetic-player-playdead-storyboard.png)（2040×1154）。⑤ 验证：`ragdollPhysicsTest` 37/0；抽帧核对站立/倒地/静止/起身/恢复三地形受击盒贴合、凹坑轮廓无坑沿缺口。未启动真实客户端/GPU/Windows/双端联机；GIF 是离线软件栅格化，不是实机录屏。
- 装死起身关节与 GIF 复查修复（2026-12-27，`exp/player-ragdoll`）：① 复查 f6d4395 发现起身阶段模型与受击盒仍有错位：各刚体位置独立线性插值，且分肢 delay 不同，起身中段手脚偏差可达约 13–19 模型单位（0.8–1.2 格），关节也会被拉开。新增 `PlayDeadRecovery` 统一服务端 `PlayDeadService.tickRecovery` 与 `PlayDeadOfflineVisualFixture`：旋转按原 delay 错峰 slerp，根刚体向静止站姿线性插值，其余刚体中心由物理关节链 FK 推出；`Session` 保存 `anchorsX/Y/Z`，删除重复的 lerp/slerp 辅助。修复后恢复阶段模型中心与刚体位置最大偏差 0.13 模型单位（ragdoll/lying 段 ≤0.75）。② 新增 `PlayDeadRecoveryTest`：每个起身 tick 的关节锚点距离 <1e-3 格，t=1 时位置回到 `restPositions`、旋转回到单位四元数。③ 重渲染离线 GIF/分镜：127 源帧→110 GIF 帧，50 ms/帧，6.35 s，1020×426，4,194,303 字节；分镜 2040×1154，280,962 字节；抽帧核对三地形受击盒贴合、凹坑轮廓无坑沿缺口。④ 验证：普通测试 `1094/0/0/12`、`ragdollPhysicsTest` 37/0、`processorTest` 11/0；文档检查与 `git diff --check` 通过。边界不变：离线软件栅格化，三套地形为夹具静态盒，生产服务端仍只有脚下局部地板；未启动真实客户端/GPU。
- 装死复查后 JAR 交付（2026-12-27，`exp/player-ragdoll`）：在 `22e8703`（起身 FK 修复）后执行 `./gradlew build -x test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache`，构建成功；`build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar` 18,093,848 字节，SHA-256 `536c7ae3ea5bbbcfef3ad4c716ba01ed2f9983078e2000b2af1309a1780ac2a4`，JAR 内含本轮新增的 `com/kinetic/playdead/PlayDeadRecovery.class` 与更新后的 `PlayDeadService`/`PlayDeadBodyPose`。测试与文档检查结果见上文；本轮未启动真实客户端/GPU，未复跑专用服务器自检。
- 装死相机绑定、控制权锁与自然起身（2026-12-27，`exp/player-ragdoll`）：① 装死/起身期间本地相机改由 `ViewportEvent.ComputeCameraAngles` 绑定到服务端权威布娃娃头部刚体（index 2）：`PlayDeadCameraPose` 纯数学取头部中心+模型空间眼睛偏移 `(0,-1,-4)` 模型单位、按头部世界朝向求位置与 Minecraft yaw/pitch/roll；20 Hz 权威帧之间按真实时间插值（≤50 ms），画面随头部翻滚侧倾。② 修复装死客户端渲染丢掉 `baseRotation` 导致模型与命中盒随 yaw 镜像/朝向不符的问题：世界帧增量直接应用，`PlayDeadRemoteRagdoll` 不再剥掉基础偏航。③ 控制锁：`MouseHandlerMixin` 拦 `turnPlayer`，`MinecraftInputMixin` 拦 `handleKeybinds`，`MinecraftScreenMixin` 拦游戏内 `setScreen`（保留 Esc 暂停、死亡/断线/维度加载界面），`RenderHandEvent` 隐藏第一人称手，KINETIC 调试/配置热键同样被锁，Alt+G 仍可请求起身；RealCamera 在装死期间让位；最后 6 帧把相机平滑交还玩家眼睛与视角（不修改本地 yaw/pitch），控制权只在收到 `ALIVE` 后恢复。④ 起身改为 `PlayDeadRecovery` 的 30 tick 分段姿态路径：躺→坐→蹲→站，躯干按最短旋转整体转正（仰躺/俯卧/侧躺各自自然方向），接近直立则跳过坐起段；骨盆按段高度插值，其余刚体沿关节链 FK 推出，t=1 精确回到静止站姿；`PlayDeadService.RECOVERY_TICKS = PlayDeadRecovery.TICKS`。⑤ 修复离线夹具每步把上一帧当起点递推导致路径跳变的问题，改为固定起点+绝对进度。⑥ 新增 `PlayDeadCameraPoseTest`、扩展 `PlayDeadRecoveryTest`（坐姿/蹲姿阶段与关节连接）、新增 `PlayDeadCameraGuardTest`（相机绑定/控制锁源码护栏）。⑦ 重导出 145 源帧（平地 75+靠墙 71+凹坑 95 tick 静止）并生成 [GIF](figures/kinetic-player-playdead.gif)（合并后 128 帧，50 ms/帧，1020×426，4,912,865 字节）与 [分镜](figures/kinetic-player-playdead-storyboard.png)（2720×1154，398,418 字节）；抽帧确认三地形躺→坐→蹲→站与受击盒贴合。⑧ 验证：普通测试 `1100/0/0/12`、`ragdollPhysicsTest` 37/0、`processorTest` 11/0；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。边界：离线软件栅格化与源码护栏；未启动真实 Minecraft 客户端/GPU，装死相机、控制锁、起身观感尚未实机验收。
- 装死 HUD 字幕（2026-12-27，`main`）：① 新增 `PlayDeadHudOverlay`（`IGuiOverlay`，注册为 `kinetic_play_dead_hud`），装死/起身期间在屏幕底部显示“按 `<热键>` 站起”；热键名取 `PlayDeadKey.PLAY_DEAD_KEY.getTranslatedKeyMessage()`，随 Minecraft“按键配置”改键实时更新；起身动画中显示“正在起身中”。② 中英文翻译键 `kinetic.playdead.hud.prompt` / `kinetic.playdead.hud.getting_up`。③ 新增 `PlayDeadHudGuardTest` 源码护栏；定向与全量测试通过，文档检查通过。未启动真实客户端/GPU。
- 装死相机/ HUD 离线证据与 JAR（2026-12-27，`main`）：① 新增 `analysis/playdead/make_playdead_camera_preview.py`：按 `PlayDeadCameraPose` 公式从 `poses.json` 头部刚体求眼位/视轴/up，用 `anim_render.py` 新增的固定相机分支 + 背面裁剪 + near 平面裁剪渲染三地形 × 站立对照/躺姿/坐起/坐姿/站起五列第一人称画面，左上角外部视角插图用黄=眼位、橙=视轴、青=头部上方向标出相机绑定，并标注 yaw/pitch；按客户端 overlay 文案模拟“按 Alt + G 站起”/“正在起身中”。输出 [相机预览](figures/kinetic-player-playdead-camera.png)（2100×1448，124,720 字节）。② `anim_render.py` 支持外部 `camera=(eye, forward, up)`、背面裁剪与 near 平面裁剪，GIF 原路径回归通过（128 帧，4,912,865 字节）。③ HUD 新增 `PlayDeadHudOverlay` 与 `PlayDeadHudGuardTest`，中英文翻译；`getting_up` 文案改为无省略号以匹配字体渲染。④ 验证：全量普通测试 `1101/0/0/12`、`ragdollPhysicsTest` 37/0、`processorTest` 11/0，文档三项检查与 `git diff --check` 通过。⑤ `./gradlew build -x test` 成功，`build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar` 18,106,624 字节，SHA-256 `9cc7ebb13ef18ff2847ffecf811bf030aca31294087b0fe2493dc437314aa796`；JAR 内含 `PlayDeadHudOverlay`、`PlayDeadCameraPose`、`CameraAccessor`、`MinecraftInputMixin`、`MinecraftScreenMixin`、`MouseHandlerMixin` 与 HUD 翻译键。边界：离线软件栅格化 + 源码护栏，未启动真实 Minecraft 客户端/GPU。
- 独立 TaCZ 静态网格 addon 迁出 Kinetic 仓库（2026-12-27，`main`）：按用户确认，addon（`kinetic_tacz`）在仓库外独立维护。删除仓库内 `tacz-kinetic-addon/` 全部源码/测试/夹具/包装器（39 个跟踪文件）、专用 `.github/workflows/tacz-mesh-smoke.yml`，并从 `.github/workflows/verify.yml` 移除 addon 测试与上传步骤；`.gitignore` 与文档中指向仓库内 addon 的路径/命令改为“已迁出、由独立仓库维护”，保留 `docs/future/tacz-mesh-handoff.md`、`tacz-render-evidence.md`、`tacz-render-optimization.md` 的历史验收边界。此前 `tacz-mesh-addon` 工作流失败的根因是 addon 测试环境（CI 全新 runner）下 `tacz-kinetic-addon` 的 `:test` 失败；本地无法复现（同一提交 20/0），本地归档位于仓库外（`backup/tacz-kinetic-addon-2026-12-27.tar.gz`，仅本机），后续由 addon 独立仓库处理。验证：`./gradlew test ragdollPhysicsTest processorTest` 通过（unit 1101/0/0/12、ragdoll 37/0、processor 11/0）；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过；`build -x test` 成功，JAR 18,106,624 字节，SHA-256 `9cc7ebb13ef18ff2847ffecf811bf030aca31294087b0fe2493dc437314aa796`。
- 网络优化与远端动画节流（2026-12-30，`main`）：将检查后的网络优化改动合入：① `AnimationParallelTicker` 改用 `scheduleAsyncUpdate`：本地玩家仍逐帧预调度；未渲染、已有烘焙数据且动画采样未到期的远端玩家跳过预调度（`AnimatableEntity.canDeferHiddenFrame` 用非消费式 `RateLimiter.due` 探测），实际绘制时由同步更新路径补齐并 `resumeHiddenAnimation` 立即求值、不重放错过的 tick；首帧按可见处理，可见性变化立即失效按 tick 缓存的频率档。② `MovementAnimationState` 用 `tick - lastSampleTick` 归一化水平速度并按 elapsed 累加 `airTicks`，避免降频/跳帧把慢走误判成冲刺或低计滞空。③ 新增 `RemoteMotion`：仅当速度稳定、停顿 1–2 tick 且下一 tick 位移超过稳定速度 1.35 倍时，对远端玩家渲染平移追加最多 0.0625 格、两帧摊还的反向补偿；传送/长停顿/速度未知/空中/骑乘/睡眠/死亡/鞘翅/纵向跳变均重置，不改服务端位置或命中形状。④ 服务端 `ServerDrivenPlayerPropertiesTracker` 把限流令牌申请前移到构造 delta 之前（被拒时不构造 update），`urgent` 动画状态逻辑不变。⑤ 新增 `RemoteMotionTest` 6 项（慢走不冲刺、跳跃按仿真 tick、补偿幅度/连续/不漂移、稳态/长停顿/传送/重入、RateLimiter 到期探测次数）。验证：全量 `test` `1107/0/0/12`、`ragdollPhysicsTest` 37/0、`processorTest` 11/0；`build` 成功，JAR 18,109,522 字节，SHA-256 `e7eadfbe82bf55738d6f9f4a4090c414b6cdc790336c1c59b92d20df454e643c`；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。边界：隐藏远端降频的实际 CPU/带宽收益、远端运动补偿观感与真实网络延迟尚未在真实 Minecraft 客户端/GPU 验收。
- TaCZ 趴下/爬行命中时序修复（2026-12-31，`main`）：① 根因：ParCool 在 `PlayerTickEvent.END` 普通优先级才把爬行写成 `Pose.SWIMMING`，而 KINETIC 原先在 TaCZ `HitboxHelper.onPlayerTick` 的 END 钩子里立即生成姿态样本、`PlayerHitPoseClock` 也挂在普通优先级。事件顺序使服务端读到 tick 中途被 `updatePlayerPose` 重置的站姿，移动爬行的主频道状态键每 tick 被重置、动画时间归零，卧姿模型停在首帧；客户端显示 ParCool 爬行动画时，TaCZ 历史路径打 AABB 外的脚尖落空。② 修复：`PlayerPoseHistory` 改为两阶段——TaCZ 钩子只 `stage` 快照它自己的 AABB/位置/游戏刻，`PlayerHitPoseClock` 移到 `EventPriority.LOWEST`，在所有普通 END 处理器之后更新时钟并 `finalizePending`，用最终姿态/移动标志/枪械频道/动画时间生成样本；位置、速度与 AABB 保留 TaCZ 快照，维持 ping 下标与六边界对账。旁观、死亡、登出清理。③ 回归：`ServerSelfTest.taczLatePoseChecks` 在真实 `EVENT_BUS` 注册晚于 TaCZ/KINETIC 的 NORMAL 监听器模拟 ParCool 设趴姿，断言样本仍为 `PRONE`、移动卧姿动画时间从 0.0 推进到 0.05s、TaCZ 历史路径在 AABB 外脚尖/腿段命中；修复前样本为 `STANDING` 且找不到盒外脚尖。④ 验证：TaCZ 专用服务器自检 `TOTAL=441 FAIL=0`，无 TaCZ 自检 `TOTAL=98 FAIL=0`，定向 hitbox 单元测试通过；按用户要求未复跑布娃娃等无关测试。`build -x test` 成功，JAR 18,114,590 字节，SHA-256 `f457f899c0d58454e5b07fc2a367f9ae4bc7c509cb920ca49210752d3b53bc66`；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。边界：未启动真实 Minecraft 客户端；真实客户端逐帧画面/枪击伤害、LOWEST 之后才改姿态的其他模组仍未实机验收。

- TaCZ 重生后受击形状根治（2027-01-01，`main` 工作树未提交）：① 根因：TaCZ 的 `HitboxHelper` 死亡不清历史，KINETIC 旧代码死亡清历史；服务端重生新建 `ServerPlayer` 却复用实体 id（`Entity.equals/hashCode` 基于 id），于是 KINETIC 历史从空开始而 TaCZ 仍指向死亡样本，速度/下标错位。`TaczHitResolver.frame` 又严格要求 KINETIC 样本与 TaCZ 的 `getBoundingBox` 六边界、`getVelocity` 一致，对不上就返回 `null` 退回原版 AABB；死亡/重生的第一发必然触发，用户看到“死后立刻退回原版碰撞箱”。旧实现还因 `PlayerPoseHistory` 的跨死亡保留/占位补丁增加了不必要的生命周期耦合。② 根治：删除历史对账与跨死亡镜像，改为 KINETIC 自己的最终姿态历史——`PlayerHitPoseClock` 在每个服务端玩家 tick 的 END LOWEST（ParCool 写完 `Pose` 后）用最终姿态/时钟/AABB 记录样本，速度取相邻 KINETIC 样本位置差；死亡、旁观、登出与 `PlayerEvent.Clone` 清空，重生从空历史重建。`TaczHitboxHistoryMixin` 只保留枪械动画提供者注册、容量读取和登出清理，不再注入 TaCZ `onPlayerTick` 或保存 TaCZ AABB/占位样本。`TaczHitResolver` 按 KINETIC 自己的 ping 历史取形状，不读取 TaCZ 私有 AABB/速度、不再对账；历史缺失或姿态不支持而当前姿态受支持时用当前样本兜底，位移仍用 `(ServerHitboxOffset−5)×velocity`，守卫改用样本自身 AABB。另按用户“不为小问题回退原版”的方向：非内置玩家模型用内置默认 Steve 近似命中形状（不扩大模型产品范围），可选枪械主/覆盖动画缺失只跳过该层，基础姿态仍求值。③ 回归：`ServerSelfTest` 把重生用例改为验证死亡后 KINETIC 历史清空、新玩家不继承旧/死亡样本、ping=1 下当前卧姿仍命中脚尖且 TaCZ 原路径因旧历史打不到新位置；新增非内置模型近似 2 项、可选枪械层缺失单元测试；`taczLatePoseChecks` 继续守护 END LOWEST 时序。④ 验证：带 TaCZ 专用服务器自检 `TOTAL=448 FAIL=0`，无 TaCZ 自检 `TOTAL=100 FAIL=0`，5 个定向 hitbox 单元测试通过；按用户要求未复跑布娃娃等无关测试。`build -x test` 成功，JAR 18,115,229 字节，SHA-256 `69e5b100566721194df98bc1c273c4612c0cabd41f2b72dd13ad742fddc95ad3`；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。边界：未启动真实 Minecraft 客户端；真实客户端开枪/伤害、TaCZ 旧历史在重生后的自路径行为、GD656Peek/LR 组合未实机复跑；模型近似只用于命中形状，不改变渲染或产品模型范围。

- 命中形状采样与发送路径性能复审（2027-01-01，`main` 工作树未提交）：① 计算审查发现并只改无行为变化的部分：`PlayerHitPoseClock` 原来先 `observe` 求一次姿态/状态键、再在采样里求一次，现 TaCZ 为单次最终样本，无 TaCZ 才走纯时钟观察；动画时钟键从每 tick 拼接字符串改为整数编码；`PlayerPoseHistory.recordCurrent` 改为 `HitPoseFactory.liveForHistory` 一次构造样本（旧实现 `live` + 复制替换速度会分配两枚样本）；不支持的姿态样本跳过枪械动画、模型目录与鞘翅弹簧求值但保留时钟推进；无 TaCZ 适配提供者时不构造命中历史样本；TaCZ 动画存在性从每 tick 的 JSON 嵌套读取改为随模型资源缓存的名称集合。② 带宽审查：玩家状态路径已有每玩家 token bucket、移动 Q7 量化去重、Roaming 对已成功发送基线的 F32 逐位去重、ABA 取消和隐藏远端动画降频/跳过；本轮检查没有发现能不改发送时机、去重基线或协议语义就压掉的冗余包，因此没有改动带宽发送路径，避免为压包引入状态收敛或动画时序回归。③ 回归：TaCZ 专用服务器自检 `TOTAL=448 FAIL=0`，无 TaCZ 自检 `TOTAL=100 FAIL=0`，5 个定向 hitbox 单元测试通过；按用户要求未复跑布娃娃等无关测试。`build -x test` 成功，JAR 18,115,310 字节，SHA-256 `fd22bd9ef857f831a9b92408cc67a29ca5aa3f8e1cdb6c8356f5d691298cf641`；`check_docs.py`、`check_complexity_relationships.py`、`check_proto_snapshot.py`、`git diff --check` 通过。边界：没有真实客户端/多玩家网络抓包或 CPU 采样对比，收益是代码层去除重复求值与分配，不宣称具体百分比；带宽字节数未改变。

- 装死相机抽搐与无法起身修复（2027-01-01，`main` 工作树未提交）：① 根因一：`ClientPlayDeadRagdolls.tryApply` 在每个新刚体帧到达时都重放了进入时的 `initialFrame`，于是 `PlayDeadRemoteRagdoll` 的相机“上一帧”永远被重置为初始躺姿，20 Hz 每次来帧都在初始帧与最新帧之间插值，表现为躺倒和起身全程强烈抽搐；服务端刚体帧本身没有这个问题。② 根因二：客户端 `PlayDeadState`/`PlayDeadFrame` 被模型同步会话 `runIfCurrent` 门控，服务的 `PlayDeadRequest` 也被模型 session 门控；`handleFrame` 会在 ALIVE 后为任意迟到帧重新创建锁定项，起身中客户端又忽略热键、撤销权限不重发状态。因此一次 ALIVE 丢失/会话异常就会永久锁定，只有重生清空客户端 ENTRIES 才恢复。③ 修复：初始帧应用成功后丢弃，之后只应用新帧；无活动状态/ALIVE 后的迟到帧直接忽略；装死控制状态与请求不再依赖模型同步会话；起身中热键改发退出/同步意图，权限撤销完整重同步当前阶段并补建模型；服务端恢复收尾的传送异常不再阻止 ALIVE，物理/恢复异常走关闭会话并广播 ALIVE 的兜底。④ 验证：TaCZ + Zarith 真实 Jolt 专用服务器自检 `TOTAL=470 FAIL=0`（含真实进入/恢复/撤权/起身解锁断言），无 TaCZ 无 Zarith 自检 `TOTAL=100 FAIL=0`；`com.kinetic.playdead.*`、`PlayDeadCameraPoseTest`、`PlayDeadCapabilityTest` 定向测试通过；未启动真实 Minecraft 客户端，相机逐帧观感、真实键位/网络排序仍以真实客户端验收为准。`build -x test` 成功，JAR 18,114,741 字节，SHA-256 `3efe3b7ca7c60a52daa209983733c0c834b00c72e3177771bde5a5d15e2d3121`；四项文档检查通过。
