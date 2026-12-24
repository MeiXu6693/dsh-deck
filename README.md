# DSH Deck

**简体中文** · [English](README.en.md)

把 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（DSH）装进 Android 手机。直接在手机上开工作区、装插件、跑终端，无需让电脑一直开着。

**[下载 Android APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)** · [使用指南](docs/README.md) · [常见问题](docs/faq.md) · [开发进度](docs/dev/development-status.md)

![点击 Deck 图标进入 DSH，展开子智能体、终端和自动电脑操作等插件](docs/readme/deck.gif)

## 在手机上用 DSH，能做什么？

- **直接用 DSH 插件。** 在熟悉的插件页管理工具，从子智能体到交互终端。DSH 运行时可以[独立更新](docs/features.md)，也可以切换到预览通道试用新功能。
- **把文件送进指定会话。** 从 Android 分享菜单选择 Deck，挑选要接着聊的会话。先核对草稿里的文字和附件，再决定是否发送。
- **让 DSH 在副屏操作应用。** 通过 Android Use 接入官方 Computer Use 工具。授权后，DSH 可以在副屏操作指定应用，主屏留给你。需要时可以[接管操作](docs/modes.md)。

## 交互终端里跑任务，按一下音量键熄屏

在终端发起 GitHub 登录，完成本人授权后，按音量键熄屏，让任务继续运行。再按一下亮屏，就能在原来的终端里看到 `Authentication complete.`。

![交互终端运行 gh auth login，手机侧转展示音量键，熄屏后再次亮屏查看登录成功结果](docs/readme/volume.gif)

> 动图中的熄屏过程为示意。支持的设备需先开启 Deck 无障碍服务和[音量键熄屏](docs/features.md)。部分设备通过遮罩变暗，**手机仍处于解锁状态**，离开前请主动锁屏。

## 第一次使用

1. **安装。** 在 arm64 Android 手机上安装 [APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)。首次启动保持联网，选择稳定通道 `latest` 或预览通道 `alpha`，Deck 会下载 Linux 环境和 DSH。
2. **开始对话。** [连接模型服务](docs/models.md)，选择工作区。试着分享一份不含敏感信息的文档，问一句「帮我找出这份文档里还没定下来的事」。
3. **按需开启手机控制。** 只用会话和终端可以跳过。需要操作其他应用时，先读[数据与隐私说明](docs/disclaimer.md)，再按[手机设置指南](docs/setup-guide.md)连接助手，确认目标应用和授权范围。

清除应用数据或卸载前，请先备份重要文件。

## 参与开发

[开发指南](docs/dev/README.md) · [设计原则](docs/dev/architecture.md) · [应用与网站知识](core/src/main/resources/knowledge) · [技能](core/src/main/resources/skills)

DSH Deck 基于 [Mika](https://github.com/wangzan101/Mika)，遵循 [AGPL-3.0-only](LICENSE)。另见 [NOTICE](NOTICE) 和[第三方声明](licenses/THIRD_PARTY_NOTICES.md)。
