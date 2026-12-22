# Product decisions

Authority: 本树是声明范围内产品目标、需求、业务约束、领域决策、理由和行为契约的 Root Authority；每项产品判断只有一个权威定义。标准、架构与实现消费这些选择，不得独立重定义；当前行为、支持和验证结论由对应下游页面维护，不能反向改写产品选择。Decision-status = Complete 仅表示决策闭合。

Scope: Minecraft 1.20.1 Forge。KINETIC 是原版风格动画模组，只提供并替换随模组构建发布的玩家模型 `2_steve` 与 `1_alex`，以及它们的原版风格动画、声音和联动表现；玩家不能添加、导入、选择、导出或分发自定义模型。玩家视觉替换、本地视听控制、模型生命周期、动画与声音、渲染、模组联动、平台最低可用性和联机动画状态同步仍属当前范围；自定义模型创作、热加载、署名与调试、模型权利及免责声明、独立模型制品、外部/legacy 模型兼容、模型目录、授权与分发，以及投射物/载具等其他模型目标的替换不在当前范围。独立 Backend、外部模型源、游戏版本/加载器迁移不在当前范围；前瞻性能观测不扩大支持。GPU/CPU 实现方式不构成产品分支。格式/schema/协议 unstable 不放宽已明确的当前产品行为。

## 当前产品范围

- 内置玩家模型固定为随机组构建发布的 `2_steve`（宽手臂 intrinsic default）和 `1_alex`（细手臂）；客户端只按玩家皮肤自动适配这两个模型，不提供玩家模型列表、导入或手动切换入口。
- 玩家自定义模型的创作、热加载、浏览、选择、导出/分享、署名保护、目录、授权、分发、外部/legacy 格式兼容，以及投射物/载具等其他模型目标的替换不属于当前产品。仓库中残留的 target、catalog、session、distribution、legacy importer 等实现只作为内部迁移或待清理代码存在，不构成产品义务。
- 仍在范围内：内置模型替换、动画求值与渲染、玩家视觉反馈、模组联动、命中和布娃娃等已记录的视觉玩法例外、本地呈现控制、平台基线、失败隔离，以及联机时内置模型的动画状态同步。
- 本树中标记 `Disposition: superseded` 或“不适用当前产品”的需求/决策只保留以解释残留实现，不代表当前行为；路由以本页 Select 中仍列出的需求为准。

## Read

1. 首次进入读取 [shared.md 的 Constraints](shared.md#constraints)，得到全局底线及默认模型的限定例外；其他目标/场景按引用读取。术语不明时查 [terms.md](terms.md)。
2. 需求 → 下表选一个 REQ → 该页 Select 选决策包 → 读取完整决策包 → 按 Needs 的条件补齐边界 → Landing 定位下游。要完整处理该 REQ 时才读取该页全部 Select/Uses。
3. 实现 → 用领域符号、配置名或下游文档名检索 [reverse-index.md](reverse-index.md) → 读取对应完整决策包 → 定位目标 BC 所属的 DD，读取其 Rationale，再经 Requirement/Motivation 追溯需求与目标。仅查当前实现时在 Landing 停止；仅查业务理由时不加载下游正文。
4. 默认以决策包为读取单元，带齐包头、DD/BC、规则优先级、例外与互斥条件。只有目标节自包含，或显式列出所需包头、共享规则与跨节引用时，才按节读取；不能要求读者扫描未读正文来发现必要边界。`### BC.*` 默认属于当前 DD，显式 Decision 字段覆盖嵌套归属。
5. Needs 只在写明条件成立时展开，去重已读 ID；不递归展开整个 REQ 或整棵树。已获得目标决定、理由、适用约束/例外和所需落点即停止。原文未裁决的问题保留未决，不用实现细节补写产品决定。
6. 新增、修改、合并、下沉或删除决策，以及审查分层或校验决策文档时，读取[维护规则](maintenance.md)。

## Select requirement

| 需求线索 | 入口 |
|---|---|
| 始终解析到可安全使用的内置玩家模型 | [REQ.authoritative-model-lifecycle](requirements/req-authoritative-model-lifecycle.md) |
| 让联机玩家同步内置模型的动画表现状态 | [REQ.bounded-model-distribution](requirements/req-bounded-model-distribution.md) |
| 屏蔽干扰游玩的模型或第一人称手臂、调节模型音效 | [REQ.control-local-presentation](requirements/req-control-local-presentation.md) |
| 从玩家状态形成模型动作 | [REQ.evaluate-entity-animation](requirements/req-evaluate-entity-animation.md) |
| 联动既有内容并适配模型表现 | [REQ.integrate-mod-content](requirements/req-integrate-mod-content.md) |
| 以可控成本提供主流平台的基础可用性 | [REQ.platform-availability](requirements/req-platform-availability.md) |
| 模型能力不能成为游戏故障源 | [REQ.preserve-gameplay-and-availability](requirements/req-preserve-gameplay-and-availability.md) |
| 保持作品语义与游戏视觉反馈 | [REQ.render-model-consistently](requirements/req-render-model-consistently.md) |

### 已撤出当前范围的需求（历史）

以下需求来自早期自定义模型定位，不是当前产品义务；保留链接只用于解释仓库中尚未移除的实现与测试：

- [REQ.create-and-select-models](requirements/req-create-and-select-models.md) — 自定义模型添加、热加载、选择与调试。
- [REQ.understand-content-rights](requirements/req-understand-content-rights.md) — 自定义模型许可、署名与内容责任告知。
- [REQ.portable-model-artifact](requirements/req-portable-model-artifact.md) — 独立模型制品、导出与用户来源保护。
- [REQ.preserve-model-semantics](requirements/req-preserve-model-semantics.md) — 更新与迁移中的自定义作品语义冻结。

## Records

- ID 前缀定义类型：PG/SCN/CON 见 shared；REQ = 需求；DD = 领域决策；BC = 可观察行为契约。ID 是稳定定位键，文件分包可调整；标题只含 ID，链接使用自动锚点（ID 转小写并去掉句点），不维护额外 HTML 锚点。
- Claim = 决定或承诺；Rationale = 产品选择理由与成本。DD 默认 selected；Disposition = superseded 的方案只解释拒绝理由，不能作为当前行为。Requirement 的 `Decision-status = Superseded` 表示该需求已撤出当前产品范围，只保留历史导航，不能作为当前路由入口。Horizon = future 的记录不表示已实现。
- Requirement 指向包内决策的需求来源；Motivation 指向上游目标/场景；Constraints 是明确约束；Needs 是带触发条件的跨包边界。REQ.Select/Uses 提供正向关系，BC 默认嵌套在产生它的 DD 下，不另写重复边表。
- Landing 只路由：standard 定义格式/wire，architecture 定义当前机制，design 解释内部取舍，concept 定义概念，status 定义支持/缺口，future 定义后续方向。有链接不证明该决定已落实；映射不到时显式报告缺少落点，不从目录相似推定实现。
- 正文唯一拥有业务事实；Select/Uses 与 reverse-index 只维护导航，不复制结论。分包依据共同裁决边界，不按行数或每个 ID 机械拆文件。
