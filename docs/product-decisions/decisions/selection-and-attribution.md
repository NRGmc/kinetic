# selection-and-attribution

- Requirement: [REQ.render-model-consistently](../requirements/req-render-model-consistently.md#reqrender-model-consistently)
- Select: 内置宽/细玩家模型按皮肤自动适配
- Landing:
  - [architecture](../../architecture/client-presentation/README.md)

## DD.visual-model-selection

- Claim: 内置宽/细玩家模型由客户端按玩家皮肤自动选择：普通（宽手臂）使用 `2_steve`，slim 使用 `1_alex`。不提供玩家模型列表、浏览、预览或手动切换入口，也不接受远端或自定义模型选择。
- Rationale: 所有者决策（2026-11-30）：模型列表、预览与手动切换界面已整体删除。当前产品只保留两个内置玩家模型；皮肤适配必须保留，因为服务端无法读取 1.20.1 的皮肤模型名。

### BC.selection-is-automatic-or-server-driven

- Claim: 客户端只在“本地是内置默认模型且皮肤要求另一种手臂”时发送一次自动选择，目标仍是本地 `2_steve` / `1_alex`；不提供浏览、翻页、预览或手动切换入口，不枚举可选模型列表，也不因打开界面加载模型内容。

## DD.visible-creator-attribution

- Disposition: superseded — 当前产品不包含自定义模型导入、分享或署名保护；本决策仅用于解释仓库中尚未移除的旧实现。
- Claim: 模型的来源创作者信息必须随模型向玩家展示，并在模组可影响的处理和呈现范围内保持不被篡改或丢失。
- Rationale: 自定义内容来自独立创作者，模型分享和选择不能切断作品与创作者之间的关联；只有显示入口而处理过程中允许署名被覆盖，仍会使作品失去归属。保护已有声明可以复用模型信息的保留与传递，不要求制作组承担作者身份认证或模组外部文件的防篡改保证。

### BC.attribution-travels-with-model

- Claim: 对输入中已有的来源创作者署名，模组控制的导入、转换、加载、导出、分享和任何玩家可见展示必须保留其归属含义，不得擅自改写、替换、丢弃或让无关设置与内容覆盖；内部表示变化不能成为丢失署名的理由。

### BC.attribution-protection-has-an-input-boundary

- Claim: 署名保护以模组取得的输入声明为边界，不认证声明者身份或作品权属，也不保证阻止外部工具修改文件。输入已缺失或在模组外部被篡改时，不承诺恢复真实署名，不得以猜测作者或改署制作组来补齐信息。
