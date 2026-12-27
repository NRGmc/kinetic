# play-dead

- Requirement: [REQ.render-model-consistently](../requirements/req-render-model-consistently.md#reqrender-model-consistently)
- Select: 玩家装死 / 装死布娃娃（服务端权威玩法状态与受击形状）
- Needs:
  - [CON.client-input-untrusted](../shared.md#conclient-input-untrusted)
  - [CON.normal-use-isolation](../shared.md#connormal-use-isolation)
  - [DD.rendering-only-replacement](visual-gameplay-boundary.md#ddrendering-only-replacement)（本功能是其中明确的人工例外）
- Landing:
  - [architecture](../../architecture/integration/ragdoll.md)
  - [status](../../status/support-and-verification.md)

## DD.play-dead-is-server-authoritative

- Claim: 玩家装死是独立于真实死亡的**服务端权威玩法状态**。默认所有玩家都不允许装死；只有被 `/kinetic playdead allow` 显式授权（OP 权限等级 2）的玩家才能通过热键进入。权限持久化，但装死阶段、切换冷却不持久化；撤权、死亡、登出与换维度必须立即结束装死。
- Rationale: 装死要影响其他玩家、伤害与投射物命中，不能只做本地客户端表现，也不能信任客户端上报的骨骼或“我死了”状态。服务端统一保存权限、阶段与冷却，客户端只发送绝对进入/退出意图，服务端再校验存活、旁观、载具、睡眠、攀爬、飞行、游泳、落地与内置模型条件。该决定由 2026-12-26 用户明确要求，属于既有视觉范围之外的人工裁决例外。

### BC.play-dead-permission-and-switch

- Claim: 权限默认 false，缺失 NBT 键也为 false；克隆只复制权限，不复制阶段和冷却。进入、自然起身、重复请求与冷却拒绝都按服务端当前状态幂等处理；撤权时正在装死的玩家进入恢复而不必等冷却。客户端不得乐观切换或自行持久化位置/阶段。

### BC.play-dead-ragdoll-is-server-authoritative

- Claim: 装死布娃娃的 15 段刚体由服务端使用可选 Zarith/Jolt 模拟（与死亡布娃娃同一解剖表），服务端把刚体位姿广播给追踪者；客户端不运行第二套命中物理，也不上传骨骼。没有服务端 Jolt 时功能拒绝进入并保留站立命中盒，不得伪造布娃娃状态。
- Claim: 恢复由服务端按固定 tick 播放分阶段起身（躺→坐→蹲→站，30 tick，按倒地朝向选择自然方向），恢复期间继续使用装死命中形状与同一份动作锁；起身动画完整结束后才广播 `ALIVE`、清除会话并恢复正常活体渲染与控制权。服务端不修改原版玩家 AABB、Pose、血量或物品栏。

### BC.play-dead-locks-actions-but-not-damage

- Claim: 装死与起身动画期间服务端拒绝移动位移、跳跃、攻击、使用物品、交互、丢弃/换手、容器操作、挖掘进度和来自非 KINETIC 命名空间的自定义 C2S 负载；客户端相应清零移动输入并取消攻击/使用预测，锁定鼠标转向与原版按键/界面打开（保留 Esc 暂停菜单与装死热键）。TaCZ 的开火/换弹/近战请求以及已预约的近战/换弹 tick 同样被拦截。
- Claim: 本功能不得取消 `LivingAttackEvent`、`LivingHurtEvent`、`LivingDamageEvent`、`LivingKnockBackEvent`、`LivingFallEvent`，不得每 tick 清空外部速度、把玩家设成死亡/旁观/睡眠或清空生命值。TaCZ 弹道、爆炸伤害与击退、近战与摔落伤害必须继续走原版结算。

#### BC.play-dead-camera-follows-server-head

- Claim: 本地玩家装死与起身期间，相机绑定到服务端权威布娃娃的头部刚体（位置、朝向与侧倾随物理翻倒/坐起），不使用玩家实体视角；鼠标转向、攻击/使用、丢弃/换手、容器/背包/聊天等界面在锁定期间被拦截，第一人称手臂不渲染。真实相机（RealCamera）在此时让位，不按活体模型覆盖。控制权只有在起身动画完成、客户端收到 `ALIVE` 后恢复。热键（Alt+G）与 Esc 暂停菜单保留。
- Claim: 装死/起身期间本地屏幕显示 HUD 字幕“按 <热键> 站起”，热键名取当前按键绑定，玩家可在 Minecraft 按键配置里更改；起身动画进行中显示“正在起身中”。
- Rationale: 用户 2026-12-27 明确要求装死时相机绑定头部且玩家暂时失去控制权，起身动画完成后才恢复，防止玩家在起身途中自行触发动作；随后要求增加可按当前热键显示的站起提示。该决定扩展了既有行动锁与表现，不改变伤害/击退结算。

## BC.play-dead-hit-shape-is-rigid-body-obb

- Claim: 装死玩家的直接投射物命中形状使用服务端当前 15 个布娃娃刚体的 OBB（头刚体为 HEAD，其余为 BODY）；实时查询、TaCZ 延迟历史、LR 与通用 ProjectileUtil 共用同一查询层。布娃娃静止后仍提供最后一个权威姿态，不得因没有新物理步而回退 AABB。GD656Peek 侧倾在装死期间忽略；TaCZ 枪械动画不叠加。
- Claim: 候选搜索余量扩大到能覆盖躺姿越出原版 AABB 的四肢与头部；模型范围仍只支持内置 `2_steve`/`1_alex`。其他模型不得进入装死。

## 人工接受范围

- 本次允许状态改变玩家行动能力（禁止移动/攻击/交互），但仍保留全部伤害与击退；该例外只针对装死功能。
- 未验证边界：真实 Minecraft 客户端、GPU、Windows、局域网/专用服务器双端联机、键位/相机/动画观感与网络延迟；当前只完成离线单元测试、JVM 专用服务器自检与协议快照检查，装死相机与起身动画仅通过源码护栏测试和离线帧可视化检查。服务端未安装 Zarith 时只验证了默认拒绝/权限与降级路径，未验证真实布娃娃。
