# 手机控制架构（定稿，按实现重写）

> 原始版本随交接包交付、未入版本库；此文件按已落地的实现重写，作为当前契约。
> 任何与代码不一致的地方以代码为准，并回来改这份文档。

## 1. 分层

```
agent（DSH 会话）  ──MCP──▶  Deck App（本地端点 + 幂等表 + 授权）
                                  │
                                  ├─ 无障碍通道：读屏、截图、点击、输入
                                  └─ shell 通道：启动应用、系统命令（Shizuku / 无线 ADB）
```

- agent 永远看不到底层通道，也看不到 `shizuku`/`adb`/`无障碍` 这些词；工具描述、参数、错误文案里都不允许出现。
- App 负责：选通道、授权、排队、断线重试的判定、元素引用与屏幕代数。

## 2. 工具分组

| 能力组 | 包含工具 | 需要的通道 |
|---|---|---|
| OBSERVE | `phone_observe`、`phone_list_elements`、`phone_screenshot`、`phone_list_apps` | 读屏 |
| INPUT | `phone_tap`、`phone_type_text`、`phone_clear_text`、`phone_scroll`、`phone_swipe`、`phone_back` | 读屏 |
| LAUNCH_APP | `phone_launch_app` | shell |
| SYSTEM_COMMAND | `phone_system_command` | shell |

`hand_to_user` 是用户接管，不进能力组。

## 3. 授权

- 维度：能力组 × 目标应用 × Android 用户。
- 来源：Web 会话 / SDK 会话 / 定时任务；定时任务按 taskId 单独记忆。
- 决策：AllowAlways（长期）/ AllowOnce（仅这次，不落盘）/ `Deny` / `Ask`。
- 设置页：4 个能力组开关 + 已授权应用列表（可逐项撤销）。
- Web 会话的 `Ask` 不再挂住模型：工具直接返回
  `{"ok":false,"error":"phone_permission_required","requestKey":42,"rememberable":true,"retry_after_approval":true}`，
  会话卡片点「允许」写入授权，agent 重试即可。
- 待授权结果属于「执行前失败」，**不写幂等表**（否则批准后重试会回放旧失败）。

## 4. 通道选择

- 能力矩阵见 `PhoneChannelCatalog`；就绪状态由三路布尔拼出。
- 读屏优先无障碍；动作优先最近成功的通道。
- 「有路就用」：shell 与无障碍任一就绪即可开始；启动应用与系统命令仍要求 shell。
- 没有可用通道时返回 `phone_setup_required`，附中性文案，不暴露通道名。

## 5. 副屏

- 目标应用跑在虚拟显示上，元素引用形如 `@e12`，附带 snapshotId 与 display generation。
- 每次重建显示 generation 递增；旧引用按 `phone_screen_changed` 拒绝，要求重新观察。

## 6. 并发与会话独占

- 手机同一时刻只归一个 DSH 会话。
- 别的会话正在使用时，新请求**挂起等待、不超时**，同时发抢占提示。
- 换手只有两条路：占用者释放，或用户点「强行接管」。被接管的会话下次请求同样挂起等待。
- 桥接口：`DeckShellBridge.requestPhoneTakeover(sessionId)`。

## 7. 失败语义

- 统一错误码表 `PhoneErrorCodes`；三分类：可自动重试 / 可能已执行 / 执行前失败。
- 幂等表 `PhoneCallLedger`：`callId → 结果`，TTL 10 分钟；只有可缓存的结果才写入。
- 插件侧：每个 tools/call 注入稳定 `callId`，仅对「确认没送到」的传输错误重试（200/600/1500ms，最多 3 次）。

## 8. 协议

- `phone/capabilities` 返回 `schemaVersion` 与工具清单，插件启动时协商。
- 请求签名：`Authorization` 为主凭据；可选 `x-deck-signature = HMAC-SHA256(token, raw body)`。

## 9. 验收

见 `docs/design/specs/2026-12-09-phone-acceptance-checklist.md`：基础链路、授权卡片、会话独占与强行接管、
中断语义、副屏重建、零重复提交。