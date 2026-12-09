# 手机控制权状态机（PhoneControl）

单一真相源：`core/.../cap/phone/grant/PhoneControl.kt`。通知、副屏浮窗、插件卡片只读 `snapshot()`、只调 `PhoneControlCommands`。

## 词表
| 概念 | 叫法 |
| --- | --- |
| 设备执行权 | `lease`（owner / depth / turn / paused） |
| 排队 | `waiting`（有序，先来先得，永不超时） |
| 运行闸门 | `runGate`：Automatic / Requesting / Manual |
| 用户接管 | `handoff`：null / waiting / handedOver(problem?) |
| 会话标识 | `wire` = `${hostId}.${sessionId}` |

## 派生值
```
automatic = runGate == Automatic && handoff?.phase != handedOver
paused    = handoff?.phase == handedOver
```

## 规则
1. **逻辑互斥 + 身份保留**：handoff 处于 handedOver 时 `lease.paused=true`，任何人（含 owner）claim/turn 都拿不到；交还成功后原 owner 直接恢复，不重新排队。
2. **runGate 非 Automatic**（Requesting/Manual）时同样不可 claim。
3. **抢占**：`preempt(by)` 立刻改 owner，只放行 by 的等待门；原占用者下一次 claim 转等待，不打断进行中的动作。
4. **交还失败**：`failHandoff(problem)` 保持 handedOver，只记原因，按钮保持可点（重试 = 再发一次交还）。
5. **等待**：`await()` 永不超时，每轮等待调 `prompt()` 让界面亮出「强行接管」。
6. **不持久化**：进程重启后状态清空。

## 命令（UI 只调这些）
`PhoneControlCommands.preempt / openHandoff / returnHandoff / retryHandoff / skipHandoff / snapshotJson`

## 快照 JSON（getPhoneLease）
```json
{
  "ok": true,
  "owner": "sessionA", "ownerWire": "host.sessionA", "paused": false,
  "waiting": [{ "wire": "host.sessionB", "session": "sessionB" }],
  "runGate": "automatic", "automatic": true,
  "handoff": { "key": "42", "session": "sessionA", "callId": "",
               "phase": "handedover", "since": 0, "problem": "move-back-failed" },
  // 兼容旧插件：manual/takeover 由新字段派生
  "manual": "automatic", "takeover": "handedover"
}
```