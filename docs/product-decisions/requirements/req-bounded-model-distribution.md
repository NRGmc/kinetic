# REQ.bounded-model-distribution

- Claim: 联机环境中，玩家能看到自己与附近其他玩家的内置模型动画表现，并以可承受的资源成本尽力同步动画状态；模型选择、下载、目录、授权和分发不属于当前产品。
- Decision-status: Complete
- Motivation: [PG.shared-multiplayer-presentation](../shared.md#pgshared-multiplayer-presentation)
- Constraints: [CON.client-input-untrusted](../shared.md#conclient-input-untrusted); [CON.normal-use-isolation](../shared.md#connormal-use-isolation)

## Select

| 任务涉及 | 决策包 |
|---|---|
| 会话归属与迟到结果 | [session-isolation](../decisions/session-isolation.md) |
| 观察者状态取得、best-effort、游戏事实与本地输入 | [player-state-sync](../decisions/player-state-sync.md) |
| roaming 累积状态、kinetic.sync 瞬时事件 | [script-sync](../decisions/script-sync.md) |
| unstable/stable 协议兼容边界与 Minecraft 连接保留 | [session-failure](../decisions/session-failure.md) |

## Uses

- [DD.local-player-controls-presentation — 观察者控制本机呈现](../decisions/local-presentation-control.md#ddlocal-player-controls-presentation)
