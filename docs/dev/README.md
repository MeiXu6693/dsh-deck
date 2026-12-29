# 开发文档

简体中文 | [English](README.en.md)

先读[设计原则](architecture.md)与 [Development Status](development-status.md)。[交付约定](delivery.md)说明文件范围、模块职责、设备授权和验收证据。[贡献指南](../../.github/CONTRIBUTING.zh-CN.md)说明如何提交更改。

[用户验收清单](user-acceptance.md)提供操作步骤与预期。下列非性能测试命令供用户自行执行，开发助手遵循交付分工。

## 验证入口

在仓库根目录运行 `bash tools/maintenance/verify.sh`。按需传入目标，例如 `bash tools/maintenance/verify.sh docs host`。环境要求和实际调用见 [CI](../../.github/workflows/ci.yml)，目标、默认范围和步骤见[验证脚本](../../tools/maintenance/verify.sh)。原生输入与缓存见 [Janux](../../tools/janux/README.md)。

联调本地插件时，在各插件仓库按其说明验证并打包，将组合包归档的路径通过 `DECK_LOCAL_BUNDLE` 传给 host 目标。使用隔离的 Web 环境，保留设备上的插件选择。

页面和进程故障参阅[宿主恢复](webshell-host-lifecycle.md)。涉及真实设备的项目见[设备验证](../../tools/device-probes/README.md)。

## 写知识和技能

| 文档 | 讲什么 |
| --- | --- |
| [knowledge-format.md](knowledge-format.md)（[English](knowledge-format.en.md)） | 内置 App 知识（`APP.md`）、网站知识（`SITE.md`）和技能（`SKILL.md`）的格式 |
| [skill-scripts.md](skill-scripts.md) | 知识和技能自带的脚本怎么放、在沙箱里怎么运行 |

## 按功能查找

用户在 [DSH Web 中连接模型服务](../models.md)，并在会话里选择可用模型。Deck 负责本机运行环境、设备连接、系统授权和窗口。模型选项、插件开关和会话审批由所连接的 DSH 提供。

| 功能 | 文档 |
| --- | --- |
| 手机操作 | [Android Use 与组合包](android-use-compatibility.md)、[应用授权](app-access.md) |
| 运行位置 | [连接远程 DSH](remote-connection.md)、[宿主与页面恢复](webshell-host-lifecycle.md) |
| 界面 | [触摸导航](deck-touch.md)、[窗口与折叠屏](foldables.md)、[系统栏与键盘](webshell-insets.md) |
| 诊断与交付 | [日志](adb-logs.md)、[设备验收](user-acceptance.md)、[发布](release.md) |

## 独立工具

[远程任务 CLI / MCP](remote-mcp.md)、[只读控制台](anywhere.md)、[桌面登录检查](chatgpt-signin-check.md)和[设备评测](../../eval/README.md)各自使用独立的入口。它们的检查结果只适用于对应工具。
