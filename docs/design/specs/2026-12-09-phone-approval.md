# 手机控制授权：MCP 阻塞式设计

## 结论

授权由 **MCP 服务器自己**完成：工具调用内检测未授权 → 发起请求 → **阻塞这次调用** → 用户在会话卡片里选择 → 同一次调用继续或返回拒绝。Agent 全程看不到授权流程，也不需要重试。

## 四种来源，一条路径

| 来源 | 判定 | 行为 |
|---|---|---|
| 设置里已允许（AllowAlways / AllowOnce） | `PhoneGrantStore.decide` | 直接执行，不弹卡 |
| 本会话白名单 | `PhoneControlSettings.sessionAllowed(session)` | 直接执行，不弹卡 |
| 需要询问（Ask） | `PhoneApprovalQueue.request` | 弹会话卡片并阻塞 |
| 明确拒绝（Deny） | 只有设置里持久拒绝 | 直接返回 `phone_permission_denied` |

Web 会话不再有任何原生确认路径：启动应用、系统命令、恢复确认、无能力组的工具，全部走会话卡片。SDK 会话保留原生确认（没有 Web UI）。

## 三个选项

| 选项 | 语义 | 实现 |
|---|---|---|
| 允许一次 | 只放行这一次调用 | 不写任何授权 |
| 本次会话都允许 | 本会话内所有手机操作放行 | `allowSession(session)` |
| 拒绝 | 只拒绝这一次，下次重新询问 | `declineOnce(key)` |

## 超时

- MCP 调用超时 17 分钟（`deck-phone-sessions.mjs` 把校验后的 config 直接交给客户端；`{ ...config }` 展开会丢字段，退化成 120 秒）
- 授权等待 15 分钟，超时按拒绝返回
- 冷启动首次调用的探活预算 12 秒，超时返回 phone_unavailable_for_session 错误码并提示重试

## 卡片

复用 DSH 原生审批卡：`dsh-client-ui-approval` 的 `conversation.approval.card` 工厂 + `conversation.input.dock` 插槽。插件只提供数据（标题、正文、三个回调），不自建样式。

## 相关提交

- `631fee3ff` 阻塞式授权骨架
- `8c46fb5fa` MCP 客户端直接传配置、授权等待 15 分钟
- `4d7047c60` 本次会话都允许改为按会话 id 白名单
- `e8cfdb24a` 冷启动预绑定与快速失败
- bridge `d0a1975` 授权卡片改用原生审批卡