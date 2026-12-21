# 应用访问范围

## DSH Web 中的 Android Use

DSH 负责询问、存储和清除 Computer Use 的授权决定。Android 负责提供准确的应用身份，确认当前交互会话和实际目标。两端都通过后才可操作。用户入口见[授权与接管](../modes.md)。

| 检查点 | 实现和约束 |
| --- | --- |
| 发现应用 | [身份解析](../../app/src/main/java/com/meixu6693/dshdeck/harness/AndroidUseConsent.kt)区分 Android 用户、包名与签名证书。拿不到对应用户的签名时只提供临时身份，不能借用另一个用户的签名记住决定。 |
| 会话准入 | [手机服务](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/harness/LocalPhoneMcp.kt)核对签名、会话、回合和调用标识。[回合状态](../../app/src/main/java/com/meixu6693/dshdeck/task/WebPhoneTurns.kt)控制等待、占用与释放。 |
| 读取 | [窗口检查](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/harness/AndroidUseWindowGate.kt)允许重新观察同一应用的新窗口，要求一次观察期间目标保持一致。 |
| 输入 | [实际派发](../../app/src/main/java/com/meixu6693/dshdeck/harness/PhoneDispatch.kt)前校验观察得到的目标仍然有效。跨应用弹窗、用户切换、过期元素和失效坐标都需要停止。 |

用户验收时重点检查同包名不同用户、签名变化、授权撤销、新旧回合交错、窗口变更和输入结果未知。确认无效请求确实没有派发，且未知结果不会自动重试。

## 原生任务工具

[原生访问设置](../../app/src/main/java/com/meixu6693/dshdeck/settings/AppAccessStore.kt)保留按包名限制原生任务工具的规则。它不能替代 DSH 的应用授权，列表中没有某个包也不能作为 Android Use 的许可。系统分享只允许处理用户交给 Deck 的内容，不能授予来源应用的控制权。
