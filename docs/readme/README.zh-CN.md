<!-- translated-from: README.md @ d696981bc4e2 -->
# DSH Deck

**0.1.104 需要全新安装。** 请先备份重要文件，再卸载旧版。卸载会删除应用私有数据。首次打开时选择通道，下载 Debian 13、Node.js 26、DSH 和插件组。

把 [DeepSeek Harness](https://www.npmjs.com/package/@deepseek-ai/dsh)（DSH）装进安卓手机。打开 Deck 就是 DSH 自己的界面。你可以在会话里提问，打开它刚写好的文件，也可以在同一个工作区开终端。如果你平时用手机浏览器连电脑上的 DSH，换成 Deck 后，工作区就在手机上，电脑关机也能用。

[下载 APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) · [使用文档](../README.md) · [English](../../README.md)

## 为什么在手机上用 Deck

- **单手就能来回翻。** 左滑看下一个标签，右滑回上一个，也能用手势打开侧栏。改完设置，按安卓返回键就能回到会话。
- **按一下音量键就能熄屏。** 开启「音量键熄屏」后，按一下音量加或减就能让屏幕暗下来，再按一下就能恢复；长按则照常调节音量。能否真正关屏取决于设备和授权，详情见[音量键熄屏](../features.md#音量键熄屏)。
- **DSH 出了新版，手机也能尝鲜。** Deck 和 DSH 可以分别更新。日常用选稳定版 `latest`。想试新功能，选 `alpha` 就能下载 DSH 官方最新的开发版，不用等 Deck 发新安装包。开发版可能不稳定，随时可以切回 `latest`。

## 在手机上可以做什么

- **把文件分享到会话。** 从浏览器、文件管理器或其他 App 把 PDF 分享给 DSH Deck。选一个工作区，请 DSH 查出关键日期、和已有文件对照，或整理成一份清单。完成后可以在 Deck 里打开结果，也可以分享给其他 App。
- **接着上次的工作做。** 把会话和相关文件留在同一个工作区。用关键词查找之前的结果，或在同一工作区打开终端查看文件、执行命令。
- **操作手机 App。** 启用手机操作后，可以请 DSH 阅读屏幕或在其他 App 里逐步操作。支持后台操作的场景可以使用独立屏幕。

## 安装与首次使用

1. Android 11 或更新版本的 arm64 手机下载 **arm64-v8a** APK。发行页也提供 **universal** APK。手机本地运行 DSH 需要 arm64，手机 App 操作需要 Android 12 或更新版本。
2. 打开 Deck，在「选择 DSH 更新通道」里点 **稳定版 · latest** 或 **开发版 · alpha**。下载完成后进入 DSH，在设置里连接你的模型服务。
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

构建、测试和排查见[开发文档](../dev/README.md)。DSH Deck 基于 [Mika](https://github.com/wangzan101/Mika)，采用 [AGPL-3.0-only](../../LICENSE) 许可证。上游归属和第三方组件见 [NOTICE](../../NOTICE) 与[第三方组件说明](../../licenses/THIRD_PARTY_NOTICES.md)。
