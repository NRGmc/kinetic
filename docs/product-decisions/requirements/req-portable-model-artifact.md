# REQ.portable-model-artifact

- Claim: 不适用当前产品：KINETIC 不向玩家提供可导入、导出或分享的独立模型制品或 raw 来源目录；当前只有随模组构建发布的内置模型资源。
- Decision-status: Superseded
- Motivation: [PG.maintainable-open-mainline](../shared.md#pgmaintainable-open-mainline)

以下决策包仅解释仓库中尚未移除的旧实现，不是当前产品义务。

## Select

| 任务涉及 | 决策包 |
|---|---|
| 单文件制品与完整模型定义 | [container-definition](../decisions/container-definition.md) |
| Raw 导出验证、消歧与去除无关文件 | [export-preprocessing](../decisions/export-preprocessing.md) |
| 整体视觉保真、输入兼容与处理成本 | [image-policy](../decisions/image-policy.md) |
| 用户来源只读与缓存处置边界 | [artifact-storage](../decisions/artifact-storage.md) |

## Uses

- [DD.catalog-before-model-body — 按需取得经过验证的目标依赖](../decisions/model-distribution.md#ddcatalog-before-model-body)
- [DD.single-current-catalog — 只发布完整有效内容](../decisions/catalog-publication.md#ddsingle-current-catalog)
