# 点击风控策略

## 事实
- 语义点击（`ACTION_CLICK`）走 View 的点击路径，不产生触摸事件。
- 坐标点击走注入（`dispatchGesture` / 注入 MotionEvent / `input tap`），受保护 App 可从 in-app 侧识别，客户端无法可靠绕过。

## 策略
| 包 | 策略 |
|---|---|
| 社交主 App、支付/银行/券商、政务实名（见 `ClickPolicy.riskApps`） | Handoff（交还用户） |
| 其他 | PacedTouch（语义优先，坐标时拟人节奏） |
| 用户在应用详情里覆盖 | 以覆盖为准 |

## 动作流程
1. 点前 `ClickPolicy.strategyFor(pkg)`：Handoff 直接返回 `risk_requires_handoff`，由工具层转 `hand_to_user`。
2. PacedTouch：能语义点击就语义（记录 `via=node`）；否则 paced touch（`via=touch`）。
3. 点后读页面文本，命中 `ClickPolicy.riskKeywords` → 返回 `risk_detected` 并停止自动操作。

## 审计
`ClickPolicy.lastVia`（node/touch）、`lastRisk`（关键词或 `risk_app:<pkg>`），经桥 `getClickPolicy()` 暴露。

## 不做
设备指纹伪造、Root 注入对抗、把 `input tap` 设回默认。