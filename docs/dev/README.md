# 开发文档

简体中文 | [English](README.en.md)

先读[设计原则](architecture.md)与 [Development Status](development-status.md)。[交付约定](delivery.md)说明文件范围、模块职责、设备授权和验收证据。[贡献指南](../../.github/CONTRIBUTING.zh-CN.md)说明如何提交更改。

[用户验收清单](user-acceptance.md)提供操作步骤与预期。下列非性能测试命令供用户自行执行，开发助手遵循交付分工。

## 验证入口

在仓库根目录运行 `bash tools/maintenance/verify.sh`。按需传入目标，例如 `bash tools/maintenance/verify.sh docs host`。环境要求和实际调用见 [CI](../../.github/workflows/ci.yml)，目标、默认范围和步骤见[验证脚本](../../tools/maintenance/verify.sh)。原生输入与缓存见 [Appine](../../tools/appine/README.md)。

联调本地插件时，在各插件仓库按其说明验证并打包，将组合包归档的路径通过 `DECK_LOCAL_BUNDLE` 传给 host 目标。使用隔离的 Web 环境，保留设备上的插件选择。

页面和进程故障参阅[宿主恢复](webshell-host-lifecycle.md)。涉及真实设备的项目见[设备验证](../../tools/device-probes/README.md)。

## 写知识和技能

| 文档 | 讲什么 |
| --- | --- |
| [knowledge-format.md](knowledge-format.md)（[English](knowledge-format.en.md)） | 内置 App 知识（`APP.md`）、网站知识（`SITE.md`）和技能（`SKILL.md`）的格式 |
| [skill-scripts.md](skill-scripts.md) | 知识和技能自带的脚本怎么放、在沙箱里怎么运行 |

## 专题说明与验证记录

下列资料涉及原生任务、SDK 和独立服务。有关旧界面或曾经测试过的设备的描述仅适用于相应模块和版本。DSH Web 的可用范围见 [Development Status](development-status.md)。

| 文档 | 讲什么 |
| --- | --- |
| [sms-login.md](sms-login.md) | 用户可控短信验证码登录、权限与隐私边界 |
| [app-access.md](app-access.md) | Android Use 的应用身份、会话和窗口检查，与原生任务规则的边界 |
| [foldables.md](foldables.md) | 折叠屏布局规则、铰链避让、状态连续性与设备验收 |
| [persona.md](persona.md) | 人格（可命名的自定义指令）：提示词位置、存储、对话绑定与安全边界 |
| [account-signin.md](account-signin.md) | 用账号登录模型服务商（不填 Key）的设计，以及明确不做的部分 |
| [chatgpt-signin-check.md](chatgpt-signin-check.md) | 上手机之前，在电脑上用 App 同一套代码走一遍「用 ChatGPT 登录」 |
| [remote-device-access-check.md](remote-device-access-check.md) | 远程亮屏与解锁的验证记录 |
| [personal-agent.md](personal-agent.md) | 长期个人主会话、独立任务委派与结果回流 |
| [remote-mcp.md](remote-mcp.md) | 自托管远程 CLI / MCP 的部署、手机鉴权和断线语义 |
| [teach-deck.md](teach-deck.md) | 人工示范怎样收成待确认的知识型技能 |
| [anywhere.md](anywhere.md) | 只读 Web 控制台的手机端端点：对话与运行状态的契约、安全边界、已知限制与验证 |

## 仓库里别处的开发文档

- [`eval/README.md`](../../eval/README.md)：真机评测。

开发文档目前除知识格式外只有中文版。
