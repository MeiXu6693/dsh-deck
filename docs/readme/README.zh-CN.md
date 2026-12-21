# DSH Deck

在 arm64 安卓手机上运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)。Deck 打开 DSH 自带的 Web 界面，接入安卓文件、系统分享和可选的手机操作能力。

[下载 APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) · [使用指南](../README.md) · [English](../../README.md) · [Development Status](../dev/development-status.md)

## 开始使用

1. 安装 arm64 APK，联网打开 Deck。选择稳定通道 `latest` 或预览通道 `alpha` 后，Deck 才会下载 Linux 环境和 DSH。
2. 在 DSH 中配置模型服务商，选择工作区。可以直接开始会话，也可以从其他应用分享文件。发送前检查目标工作区和敏感内容。
3. 需要操作其他应用时，按[手机设置指南](../setup-guide.md)授予必要权限并确认目标应用。遇到动作结果不明的情况，先查看屏幕。

DSH 自行管理会话与插件。清除应用数据或卸载前，请先备份重要内容。授权前请阅读[数据与隐私说明](../disclaimer.md)。

## 参与开发

先读[设计原则](../dev/architecture.md)和[开发入口](../dev/README.md)。项目维护的[应用与网站知识](../../core/src/main/resources/knowledge)和[技能](../../core/src/main/resources/skills)可直接从源码查阅。可用模型以当前 DSH 的配置界面为准。

DSH Deck 基于 [Mika](https://github.com/wangzan101/Mika)，遵循 [AGPL-3.0-only](../../LICENSE)。另见 [NOTICE](../../NOTICE) 和[第三方声明](../../licenses/THIRD_PARTY_NOTICES.md)。
