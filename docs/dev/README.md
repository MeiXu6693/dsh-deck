# 开发文档

简体中文 | [English](README.en.md)

先读[设计原则](architecture.md)与 [Development Status](development-status.md)。[交付约定](delivery.md)说明文件范围、模块职责、设备授权和验收证据。[贡献指南](../../.github/CONTRIBUTING.zh-CN.md)说明如何提交更改。

[用户验收清单](user-acceptance.md)提供操作步骤与预期。下列非性能测试命令供用户自行执行，开发助手遵循交付分工。

## 验证入口

从仓库根目录运行。完整验证在 Linux 上使用 JDK 17、Android SDK 36、Python 3.11+、Node 26 和 [Go 模块](../../companions/relay/go.mod)要求的 Go 版本。原生库来源、校验与缓存见 [Appine](../../tools/appine/README.md)。

```bash
bash tools/maintenance/verify.sh
```

[验证脚本](../../tools/maintenance/verify.sh)与 [CI](../../.github/workflows/ci.yml) 共用同一组命令。可按改动传入一个或多个目标，例如 `bash tools/maintenance/verify.sh docs host`。

| 目标 | 观察结果 |
| --- | --- |
| `docs` | 检查文档中的链接、文件、类与工具名 |
| `jvm` | 维护工具、JVM 模块、接口边界及文档回归 |
| `host` | 核对依赖锁，在临时目录安装并运行真实 DSH Web，使用模拟手机端检查提供方注册 |
| `cli`、`relay` | 分别运行 CLI 契约、翻译检查和网关集成 |
| `app` | 准备原生输入，运行 Android 单元测试，编译开发包和仪器测试包，审计 APK |

验证脚本不连接设备。`DECK_APPINE_INPUTS` 可指定已下载的原生库目录。若修改了插件，在相邻仓库运行各自的 `npm test`，再从 Deck 根目录验证本地组合包。下列命令只创建临时测试包。

```bash
work=$(mktemp -d)
bash ../dsh-deck-bridge/tools/pack-local.sh "$work/bridge.tgz"
DECK_LOCAL_BUNDLE="$work/bridge.tgz" bash tools/maintenance/verify.sh host
```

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
