---
name: deck-android-dev
description: 构建、签名和交付 DSH Deck 的 dev APK。用于 meixu 或 Tower 本地编译、开发签名核对、ADB 保留数据覆盖安装和设备联调。
---

# Android 开发包交接

按[交付分工](../../../docs/dev/delivery.md)执行用户要求的步骤。开发版联调默认在 meixu 本地完成，Tower 可作备用。无需打标签、发布或等待云端 APK。仅在用户指定云端联调时使用 `main` 上开发工作流的 `device_only` 模式。公开发布见[发布技能](../deck-release/SKILL.md)。

## 提交署名

在 MeiXu6693 的 Deck App、配套插件和服务仓库中，代用户创建的新提交统一使用 `MeiXu6693 <35057911+MeiXu6693@users.noreply.github.com>`。提交前用 `git var GIT_AUTHOR_IDENT` 与 `git var GIT_COMMITTER_IDENT` 核对两项身份，必要时只在当前仓库设定 `user.name` 和 `user.email`。提交后用 `git log -1 --format='%an <%ae> | %cn <%ce>'` 复核。不要用 Codex、构建机用户名或临时邮箱署名。移植他人补丁时保留原作者。

## 构建和签名

1. 在 Deck 仓库根目录核对 `main` 的目标提交、基础版本和下一个未使用的开发序号。联调包没有标签，核对已交付版本和目标机现有版本，避免重号。
2. 按[开发机联调](../../../docs/dev/release.md#开发机联调)准备已校验的 Janux 输入和 Android SDK，复用构建缓存。组装启用压缩、不可调试的 `.dev` 未签名 perf APK。按已装变体选择 `standard` 或 `gecko`，每个变体核对一个本次产物。首次安装默认使用常规版。
3. 用本地与 GitHub 共用的 [sign-dev.sh](../../../tools/maintenance/sign-dev.sh) 签名，保留仓库中的证书轮换证明。密钥位置、证书指纹和命令见上面的联调说明。缺少密钥或校验失败时停止，不临时生成密钥、不用 debug 或正式签名替代。不得打印或提交密钥、口令。

## 设备交付

- 只交付 APK 时，到签名核验为止。已有覆盖安装授权时，核对 `adb devices -l` 中的指定设备、包名 `com.meixu6693.dshdeck.dev`、版本、开发证书和文件摘要，直接用 `adb -s <设备> install -r <已签名APK>`。设备不可用或目标不明确时保留产物。
- 核对安装回执和设备上的版本。签名冲突时保留原安装和数据，不卸载、不清数据。回退代码也要用当前开发签名重新构建。
- 从 0.1.125-dev.21 起，标准 Dev 默认开启 WebView CDP。正式版关闭，已签名的 Dev APK 保持不可调试。网页联调优先通过已授权的 ADB 使用 [WebView 调试](../deck-webview-debug/SKILL.md)。确认开发包和进程再连接，不在 Agent 操作主屏或用户接管时切走前台。APK 仍用 ADB 安装。
- 仅在已有对应授权时启动应用或继续 ADB 调试。覆盖 APK 不会替换已安装的插件或运行时，更新它们须在授权范围内。分开记录构建、签名、安装和[用户验收](../../../docs/dev/user-acceptance.md)结果。
