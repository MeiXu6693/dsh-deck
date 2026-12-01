<!-- translated-from: README.md @ c8e1e5be811b -->
# DSH Deck

在安卓手机上运行 [DeepSeek Harness](https://www.npmjs.com/package/@deepseek-ai/dsh)。DSH 在手机本地运行，你可以用 Deck 管理它的会话、文件和终端。

[下载 APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) · [使用文档](../README.md) · [English](../../README.md)

## 在手机上可以做什么

- **把文件分享到会话。** 从浏览器、文件管理器或其他 App 把 PDF 分享给 DSH Deck。选一个工作区，请 DSH 查出关键日期、和已有文件对照，或整理成一份清单。完成后可以在 Deck 里打开结果，也可以分享给其他 App。
- **接着上次的工作做。** 把会话和相关文件留在同一个工作区。用关键词查找之前的结果，或在同一工作区打开终端查看文件、执行命令。
- **操作手机 App。** 启用手机操作后，可以请 DSH 阅读屏幕或在其他 App 里逐步操作。支持后台操作的场景可以使用独立屏幕。

## 安装与首次使用

1. Android 11 或更新版本的 arm64 手机下载 **arm64-v8a** APK。发行页也提供 **universal** APK。手机本地运行 DSH 需要 arm64，手机 App 操作需要 Android 12 或更新版本。
2. 打开 Deck，下载默认的 **Latest** DSH 运行环境。首启会从 npm 一并安装 Bridge 和 Touch 的 `latest` 版本。进入 DSH 后，在设置里连接你的模型服务。
3. 新开一个会话，或从其他 App 的系统分享菜单选 **DSH Deck**。需要 DSH 在手机 App 里点击和输入时，再按设置指南启用手机操作。

[手机操作设置](../setup-guide.md) · [隐私说明](../disclaimer.md) · [电脑端 CLI 与 MCP](../computer.md)

<details>
<summary>内置 App 与网站使用知识</summary>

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
<summary>模型服务商预设</summary>

<!-- generated:providers:start -->
<!-- 这一段由 ./gradlew updateReadme 生成，不要手改 -->
内置 DeepSeek、通义千问、Kimi、智谱、智谱 Coding Plan、硅基流动、火山方舟、MiniMax、阶跃星辰、腾讯混元、百度千帆、OpenRouter、OpenDesign Go、OpenCode Go、Anthropic、Gemini、OpenAI、xAI、Mistral、Groq、Cloudflare Workers AI、Ollama、LM Studio 等服务商预设；其他服务商选「自定义」，OpenAI 兼容、Anthropic、Gemini、OpenAI Responses 接口都能接。
<!-- generated:providers:end -->

</details>

## 开发与许可证

构建、测试和排查见[开发文档](../dev/README.md)。DSH Deck 基于 [Mika](https://github.com/wangzan101/Mika)，采用 [Apache-2.0](../../LICENSE) 许可证。上游归属和第三方组件见 [NOTICE](../../NOTICE) 与[第三方组件说明](../../licenses/THIRD_PARTY_NOTICES.md)。
