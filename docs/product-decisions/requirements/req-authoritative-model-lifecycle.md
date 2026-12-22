# REQ.authoritative-model-lifecycle

- Claim: 内置玩家模型在启动、构建资源缺失或加载失败时，模型使用者必须得到完整可用的内置模型，或进入约定的降级表现。
- Decision-status: Complete
- Motivation: [PG.model-replacement](../shared.md#pgmodel-replacement)
- Constraints: [CON.default-failure-exception](../shared.md#condefault-failure-exception); [CON.normal-use-isolation](../shared.md#connormal-use-isolation)

## Select

| 任务涉及 | 决策包 |
|---|---|
| 分类降级、默认启动基线与恢复机会 | [model-fallback](../decisions/model-fallback.md) |
