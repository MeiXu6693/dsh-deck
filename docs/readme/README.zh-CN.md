<!-- translated-from: README.md @ 20e22a4ae7a2 -->
<div align="center">

# DSH Deck

**在 Android 手机上运行 DeepSeek Harness 智能体。**

DSH Deck 把 DeepSeek Harness（DSH）运行时装进手机，并给它一部真正的手机：一块看不见的
后台屏、一个浏览器、一个 Linux 沙箱和 MCP 工具。它能打开 App、读屏、点击、输入、上网、
执行命令，把结果交回来，而不是只会聊天。

**Beta** · Android 11+ · 包名 `com.meixu6693.dshdeck` · v0.1.53

[下载 APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) ·
[文档](docs/README.md) ·
[English](../README.md)

</div>

## 它是什么

DSH Deck 是 DeepSeek Harness 的 Android 宿主。仓库里有两个 Gradle 模块：

- `:core` —— 与平台无关的智能体运行时：主循环、上下文构建、工具调度、提示词、知识、
  记忆、安全闸门和运行记录。纯 Kotlin，可以在电脑上用假模型跑单测。
- `:app` —— Android 宿主：界面、前台任务服务、独立虚拟屏、无障碍服务、WebView 外壳、
  自带的 Linux 沙箱、文件存储，以及 `:core` 各能力的 Android 实现。

DSH 运行时随 APK 一起分发，在私有沙箱里启动，不需要另装服务端。你在 App 里看到的是
DSH 本地提供的 Web 界面，由 WebView 承载；同一个运行时通过 MCP 对外提供手机工具。

DSH Deck 是 [Mika](https://github.com/wangzan101/Mika)（Apache-2.0）的重命名分支，
上游归属见 [NOTICE](../NOTICE)。

## 能做什么

- **不用逐个适配就能操作 App。** 智能体在一块隐藏的后台屏上读无障碍树、点击、输入、
  滚动和等待，你照常用手机。多个任务可以并行；两个任务要用同一个 App 时，后来的会等
  前一个用完，不会互相抢。
- **无障碍树表达不了的界面也能处理。** 随 APK 自带的文字识别用来读自己画界面的 App；
  配了能看图的模型时，还能在截图上找按钮和输入框。
- **上网。** 内置基于 WebView 的后台浏览器，像用户一样点击、输入，保持登录，读页面
  正文，支持下载和上传。
- **跑 Linux 沙箱。** 自带 arm64 rootfs，在 App 内提供 bash、文件工具和装包能力；
  沙箱由小型原生启动器 `libdeckrun.so` 和 PRoot 支撑。
- **MCP 双向接入。** App 对外提供 MCP 服务（标识 `dsh-deck-mcp`），电脑端客户端可以
  接入；也可以把外部 MCP 服务挂成智能体的工具。
- **用你已有的模型。** 内置多家服务商预设，也可选「自定义」接任意 OpenAI 兼容、
  Anthropic、Gemini 或 OpenAI Responses 接口；支持 ChatGPT、xAI/Grok、OpenRouter
  账号登录。
- **记忆、定时与语音。** 对话记忆、可复用知识与技能、定时/条件任务、主动提醒、
  TTS/ASR、AI 接打电话（OpenAI Realtime）和通话后摘要。
- **自带 DSH 客户端插件。** `dsh-deck-bridge`（App 设置分区）、`dsh-deck-touch`
  （滑动/返回导航），以及 `dsh-auto-approve`、`dsh-mnemon`、
  `dsh-client-auto-continue`、`@deepseek-ai/dsh-timeline`。

<details>
<summary>已经写了使用知识的 App 和网站（没写到的照样能用）</summary>

<!-- generated:knowledge:start -->
<!-- 这一段由 ./gradlew updateReadme 生成，不要手改 -->
| 类别 | 内置 |
|---|---|
| **App** | 阿里巴巴、支付宝、Amazon、Android 设置、百度、百家号、哔哩哔哩、BOSS直聘、ChatGPT、Chrome、得到、大众点评、Discord、抖音、飞书、GitHub、Gmail、Google Calendar、Google Maps、Instagram、京东、即刻、快手、领英、美团、美团外卖、Netflix、拼多多、QQ、QQ邮箱、QQ音乐、Reddit、Slack、Spotify、淘宝、Telegram、TikTok、今日头条、Uber、Uber Eats、微信、微博、WhatsApp、X、闲鱼、小黑盒、小红书、YouTube、知乎 |
| **网站** | 铁路12306、1688、Amazon、百度搜索、哔哩哔哩、Google Calendar、携程旅行、大众点评、豆瓣、抖音、GitHub、Instagram、京东、Gmail、Google Maps、美团、淘宝网、Telegram、百度贴吧、百度热搜、微博、搜狗微信、WhatsApp、小红书、小宇宙、QQ音乐、YouTube、知乎、BOSS直聘 |
| **通用做法**（技能） | 改 DSH Deck 自己的设置、把内容整理成文字、处理 PDF 文档、查清一件事、消息与邮件、写技能 |
<!-- generated:knowledge:end -->

</details>

<details>
<summary>支持的模型服务商</summary>

<!-- generated:providers:start -->
<!-- 这一段由 ./gradlew updateReadme 生成，不要手改 -->
内置 DeepSeek、通义千问、Kimi、智谱、智谱 Coding Plan、硅基流动、火山方舟、MiniMax、阶跃星辰、腾讯混元、百度千帆、OpenRouter、OpenDesign Go、OpenCode Go、Anthropic、Gemini、OpenAI、xAI、Mistral、Groq、Cloudflare Workers AI、Ollama、LM Studio 等服务商预设；其他服务商选「自定义」，OpenAI 兼容、Anthropic、Gemini、OpenAI Responses 接口都能接。
<!-- generated:providers:end -->

</details>

每一项的细节、确认规则和限制见[功能详细说明](docs/features.md)、
[询问与自主](docs/modes.md)和[常见问题](docs/faq.md)。

## 安装

1. 从 [Releases](https://github.com/MeiXu6693/dsh-deck/releases) 下载 APK：
   - `DSH-Deck-*-universal.apk` —— 通用 sideload 包。
   - `DSH-Deck-*-arm64-v8a.apk` —— 仅 arm64，体积更小。
2. 安装到 Android 11+ 手机。沙箱和原生启动器只有 arm64 版本，模拟器和 32 位设备
   可以聊天，但不能使用沙箱。
3. 当前包用维护者的 debug key 签名，供 sideload 使用，不是 Play Store 版本；
   后续更新必须保持同一签名。

旧的 Mika 包（`com.wangzan101.mika`）可以和 DSH Deck 并存，但两边的应用数据不互通。

## 首次使用

- 授予**无障碍**权限（操作手机必需）、通知权限；想用悬浮胶囊时再授予「显示在其他
  应用上层」。
- 在**设置 › 模型**里添加模型：选预设并粘贴 Key，或用账号登录。Key 加密保存在本机。
- 可选：配对 **Shizuku** 或无线调试，获得 shell 级能力（启动 App、授权、读系统状态）。
  只用无障碍也能操作手机。
- 手机端的逐步设置见[设置手机操作](docs/setup-guide.md)；哪些数据会离开手机见
  [免责声明与数据隐私](docs/disclaimer.md)。

## 从源码构建

需要 JDK 17、Android SDK 36、Android NDK（编译沙箱启动器）和 Python 3.10+（工具与
CLI 测试）。在 `local.properties` 里设置 `sdk.dir`，或设置 `ANDROID_HOME`。

```bash
./gradlew :app:assembleDebug        # 调试包
./gradlew :app:assemblePerf         # 优化、debug 签名，用来看流畅度
./gradlew :core:test :app:testDebugUnitTest
python3 -m unittest discover -s tools/i18n -v
```

release 构建目前跳过 Android Lint（`lintVital` 在 `HarnessPhoneRecovery.kt` 的
Kotlin FIR 声明上崩溃，是 lint 的 bug，不是编译错误）：

```bash
./gradlew :app:assembleRelease -x lintVitalRelease -x lintVitalAnalyzeRelease
```

预编译的运行环境（`app/src/main/assets/runtime/rootfs.tar.xz`）和原生库都在仓库里；
重新生成的办法见 [`tools/sandbox/README.md`](../tools/sandbox/README.md)。

## 仓库结构

| 路径 | 内容 |
|---|---|
| `app/`、`core/` | 两个 Gradle 模块 |
| `companions/` | 电脑端配套：`deck` CLI 与 Agent 技能、`deck-feishu` 飞书连接器、`relay` Go 网关 |
| `plugins/` | App 插件系统的示例插件 |
| `tools/` | 构建、沙箱运行环境、翻译检查和真机探针脚本 |
| `eval/` | 真机评测题 |
| `docs/` | 用户与开发文档（主要是中文；英文文档是 `*.en.md`） |
| `openspec/` | 设计与变更记录 |

## 安全与隐私

DSH Deck 能操作手机界面、在沙箱里执行命令，并访问模型服务和 MCP 服务。把模型输出、
网页、App 内容和第三方 MCP 工具都当作不可信输入。不可逆操作会走确认闸，但那只是
安全网，不是安全边界。

- 服务商 Key 加密保存在本机；诊断导出会遮蔽已知密钥。
- MCP 服务需要每台设备独立的令牌，默认只监听本机。
- 安全问题请按 [SECURITY.md](../SECURITY.md) 私下报告，不要开公开 issue。

## 现状与限制

- **Beta。** 接口、设置和存储格式都可能变。
- 启动图标和启动图仍是上游美术资源。
- `libdeckrun.so` 目前是上游预编译二进制改名，后续会从 `deckrun.c` 重新编译。
- README 目前只有英文和简体中文两份。
- 仓库以快照形式发布；完整开发历史保留在维护者本地仓库和上游 Mika 仓库。
- CI 目前有已知的红项（Android 单测漂移、未翻译字符串），与更名分开跟踪。

## 参与贡献

欢迎 bug 报告、App/网站使用知识和代码。先读[贡献指南](../.github/CONTRIBUTING.zh-CN.md)，
开发文档在 [docs/dev/](../docs/dev/README.md)。

## 许可证与归属

[Apache-2.0](../LICENSE)。DSH Deck 基于 wangzan101 的 Mika；见 [NOTICE](../NOTICE)
和[第三方组件说明](../licenses/THIRD_PARTY_NOTICES.md)。
