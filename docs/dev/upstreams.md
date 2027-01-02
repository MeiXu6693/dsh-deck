# 上游维护关系

这份指南按功能追踪上游项目。会话与手机操作看 DSH 和 Bridge，语音唤醒看 GVoice Air，物理息屏看 Extinguish，本机沙箱看 Oronix 的 Janux，远程连接看 DS Harness Remote。通用依赖沿用各模块的清单、锁和构建检查。

**构建基线、通道候选、设备实装分开记录。** 在 Deck 根目录运行 `python3 tools/maintenance/upstreams.py`，可离线查看 DSH 和 Bridge 的锁定版本、随包成员、Janux 引擎摘要与来源提交。相邻仓库的分支和通道标签不能证明设备实装版本。

[检查器](../../tools/maintenance/upstreams.py)的清单和源码比较只需 Python 3.9+，复用[运行时校验](../../tools/janux/runtime_contract.py)，核对完整的锁、引导输入、来源链接和原样文件。两者都不下载依赖。联网入口分为[功能上游巡检](#功能上游巡检)和 [WebView 回归](#webview-回归)。只有后者会运行 DSH。

## 按更新对象定位

| 上游与引入方式 | 版本或来源依据 | Deck 的维护边界 |
| --- | --- | --- |
| [Mozilla GeckoView](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview-arm64-v8a/) · 仅兼容版随包分发 | [版本目录](../../gradle/libs.versions.toml)、[原生库与资源摘要](../../tools/janux/gecko-arm64.sha256)、[源码及许可](../../licenses/THIRD_PARTY_NOTICES.md#mozilla-geckoview) | 发版前人工核对 [Mozilla 安全公告](https://www.mozilla.org/security/advisories/)。升级时更新三个输入，复测本机、直连、远程和覆盖安装。系统组件更新不会修补 APK 内的引擎。 |
| [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) · 本机按通道安装 | [直接依赖](../../tools/harness/package.json) → [安装锁](../../tools/harness/package-lock.json) → [锁摘要](../../tools/janux/runtime.json) | [DshRegistry](../../app/src/main/java/com/meixu6693/dshdeck/harness/DshRegistry.kt) 按通道解析，[install](../../install/src/main/kotlin/com/meixu6693/dshdeck/harness/DshInstall.kt) 生成计划，app 在候选目录里验证、切换。会话、预设、审批和插件由 DSH 管理。[Web 配置](../../app/src/main/assets/harness/deck-web.yml) 只适配宿主差异。 |
| [Bridge](https://github.com/MeiXu6693/dsh-deck-bridge) · Android Use 组合包 | Bridge 的 [package.json](https://github.com/MeiXu6693/dsh-deck-bridge/blob/main/package.json) 决定成员、精确版本和随包交付范围，[注册补丁](https://github.com/MeiXu6693/dsh-deck-bridge/blob/main/cordis.patch.yml) 决定插入位置和注入。核对目标版本归档中的同名文件 | Bridge 提供手机桥和设置。[Android CUA](https://github.com/MeiXu6693/dsh-cua-android) 随包携带 [DSH 适配声明](https://github.com/MeiXu6693/dsh-cua-android/blob/main/lib/deck-compat.json)，[Touch](https://github.com/MeiXu6693/dsh-deck-touch) 管触控路由。Workflow 等其他成员随 Bridge 变动。 |
| GVoice Air · 原样文件和摘取改编 | [固定提交、原件摘要与改动](../../licenses/THIRD_PARTY_NOTICES.md#gvoice-air)，[本地源码](../../app/src/main/java/com/gvoice/air/) | RecorderGuard 原样比对。助手事件只移植到 VoiceInterceptor，设备识别只取 OemProfileRegistry 与 DeviceDetector 的相关部分。[VendorWake](../../app/src/main/java/com/meixu6693/dshdeck/assistant/VendorWake.kt) 管授权、开关和转接。拒绝授权、非目标窗口或取消时不得开始录音或误投。 |
| [Extinguish 对照源码](https://github.com/Moderpach/Extinguish/tree/a6043ee18a8acc94fcee7085b59f61c14717a643) · 做法参考 | [DisplayPowerControl](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/DisplayPowerControl.kt) 的注释。链接是复查起点，原参考版本未知 | 只比较物理显示控制的行为。不要整段同步或作为 APK 依赖。已有助手身份限制、遮罩回退、亮屏及超时恢复见 [VolumeKeyDarkScreenController](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/a11y/VolumeKeyDarkScreenController.kt)。 |
| Oronix → Janux · 从发布 APK 提取原生引擎 | [运行时清单](../../tools/janux/runtime.json) 固定 Oronix 提交、发布物和 arm64 引擎。[准备脚本](../../tools/janux/prepare_runtime.py) 分别校验 | 只取未改动的 libjanux.so。[janux 模块](../../janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/) 通过 GuestRuntime 接入进程和工作区，[app](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/) 管 Android 存储和引导。 |
| [DS Harness Remote](../../tools/remote-client/README.md) · 编译进 APK 的客户端 | [构建脚本](../../tools/remote-client/build.mjs) 的源码提交和独立的[安装锁](../../tools/remote-client/package-lock.json) | 按客户端说明从干净检出重建并一同审查 [app.js](../../app/src/main/assets/remote/app.js) 与 [licenses.txt](../../app/src/main/assets/remote/licenses.txt)。[远程主机](remote-connection.md) 自行更新 Web 和插件。官方 HTTPS 直连、Remote 网关与手机控制能力分别验证。 |

另有两处局部适配，随对应功能复查。

- 手机 Shell 的 [ShellContext](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/ShellContext.kt) 局部改编自 [scrcpy](../../licenses/THIRD_PARTY_NOTICES.md#scrcpy)，原提交未知。下次移植时记录采用的提交。验证 Shizuku 授权、身份检查和服务不可用时的行为。
- Janux 沙箱使用 [Bubblewrap 的固定源码](../../tools/janux/build-bwrap.sh)与 [Android 设备补丁](../../tools/janux/android-devices.patch)。改动隔离行为时[重建](../../tools/janux/README.md#bubblewrap)并同步摘要，验证共享内存、只读根、设备限制和已授权写入。

## 功能上游巡检

[Feature upstreams](../../.github/workflows/upstreams.yml) 每天读一次公开默认分支，按下表挑选 Deck 回归。推送到 main 的巡检工具、来源依据或构建输入有相关改动，以及手动运行时，都执行全组。工作流只读，结果在 Actions 摘要及附件。新差异用警告提示维护者。不会自动合并代码、更新锁、安装 APK 或向用户发消息。Bridge、Android Use 设置页、Touch 等自维护插件不在巡检范围内。

| 关系 | 自动发现和处理 | 采用前还要确认 |
| --- | --- | --- |
| Oronix → Janux | 查看引擎、构建及发布配置和最新正式发布。核对固定版标签与 APK 身份，新版本只在内存校验 APK、arm64 引擎结构并计算两个摘要。运行 Janux 的执行、存储和恢复测试 | 追到编译参数、执行策略和发布来源。按下文做旧工作区升级与回退验证 |
| Bubblewrap | 在临时 Git 索引试应用 Deck 补丁，冲突报错。复用 Janux 测试 | 单独重建并核对沙箱权限与发布摘要 |
| GVoice Air | 比对四处选取的路径及许可，区分 RecorderGuard 原件与助手事件、OEM 识别改编。检查录音、手势和取消规则 | 按原件和改编分别复核，验证设备授权、非目标窗口和误触 |
| DS Harness Remote | 比对客户端涉及的路径。检查直接引用的上游文件是否存在，标出变化。只跑本地控制器启动、主机选择和配对状态测试 | 从可信检出重建并审查协议、客户端及许可 |
| scrcpy | 查看上下文相关的两处来源，检查本地服务授权、断连与显示标志规则 | 仅复查 ShellContext 的局部适配和身份边界 |
| Extinguish | 只看物理显示相关路径是否变化，复查 Deck 音量键、超时恢复和显示唤醒规则 | 设备上验证助手身份、物理息屏、遮罩回退和重新亮屏，不同步实现 |
| Mika | 从公开说明增删行和新版本说明中识别四项交互线索。按命中项检查 Deck 的手势与可见性、旋转与坐标、预览隐藏、唤醒与取消规则。新发布未命中时复查四项 | 人工判断设计变化和适用性，独立实现并做体验验收 |

[Mika](../../licenses/THIRD_PARTY_NOTICES.md#交互设计参考)仅作悬浮窗、副屏、手机预览和智慧助手的交互设计参考。四项功能由 Deck 独立维护。巡检只比较公开说明、设计文档和发布说明，不读取实现内容，不生成移植建议。以 [Mika v0.1.74](https://github.com/wangzan101/Mika/tree/98de0e8cab4f82479c3b82aec7d604ac1a6be97f) 和 [scrcpy v5.2](https://github.com/Genymobile/scrcpy/tree/ac19d5fc07d4fa6c14afd90c9f882952f7a5b59b) 为本轮复查起点。两处提交只用于观察后续变化，不能据此推断最初参考或改编版本。Extinguish 仍只对照息屏行为。

本地使用 Python 3.9+、Git 和已登录的 GitHub CLI。第一步生成 `build/upstreams/report.md` 和 `report.json`，第二步按该报告执行并更新结果。默认只跑有差异或异常的组。全量复核时在第一条命令前加 `DECK_UPSTREAM_MODE=full`。Remote 需要 Node 26，Janux 和 Android 需要 JDK 17 和仓库的 Gradle 环境，Android 还需要 SDK 平台 37.2、Build Tools 36.0.0 和已固定的运行时。候选代码不参与编译和执行。

```sh
python3 tools/maintenance/upstreams.py --watch
python3 tools/maintenance/upstreams.py --watch test
```

- 发现栏的 `CURRENT` 仅表示当前选取范围未见差异。`REVIEW` 需查看来源链接、变更样例和处理提示，设计关键词可能误报或漏报。没有异常时两者均返回 0。采纳时按下文同步真实使用的输入，参考起点只在重新对照后推进。
- 回归栏的 `PENDING` 等待第二步。`PASS` 表示对应 Deck 分组通过，不能证明候选已集成或设备行为符合预期。`SKIPPED` 表示没有命中。`REUSED` 仅用于日检，复用同一范围、差异内容、发布身份及检查规则上次通过的结果，仍保留复核提示。缓存失效会重新检查。
- `FAIL` 返回 1，复核同版本发布物变化、引擎结构、补丁冲突或本地测试失败。`BLOCKED` 返回 2，先检查网络、标签、路径和工具链。单项获取失败时仍可执行其他已选中的组。失败不会写入成功记录。

## 比较源码

在仓库外准备含基线和候选提交的上游 Git 仓库。把下面的 HEAD 换成已获取的标签、分支或提交即可。比较只读取 Git 对象，忽略工作树，不会切分支或把上游文件写入 Deck。浅克隆若缺少基线，先按清单里的完整提交补齐。

```sh
python3 tools/maintenance/upstreams.py --compare gvoice ../GVoice-Air HEAD
python3 tools/maintenance/upstreams.py --compare janux ../oronix HEAD
```

Janux 使用 Oronix 仓库。另可指定 `extinguish`、`remote`，或在复核沙箱补丁时指定 `bubblewrap`。输出是基线、解析后的候选提交、路径对应及变更文件。用输出的两个完整提交在上游执行 `git diff BASE CANDIDATE -- PATH` 逐项审查。移动会显示为删除与新增。范围外的新增能力、调用者和构建条件仍需人工确认，尤其要留意 GVoice 的服务拆分。无差异只说明列出的范围未变。

- **做法参考**。Extinguish 的参考链接只在重新比对后推进，复查[息屏规则](../../app/src/test/java/com/meixu6693/dshdeck/cap/phone/a11y/VolumeKeyDarkScreenRulesTest.kt)。需要引入代码时先单独复核来源和许可。
- **选取源码**。更新 GVoice 时先对比原件和改编来源，再从候选提交取原件、复核摘要。更新改编文件头、[声明](../../licenses/THIRD_PARTY_NOTICES.md)、NOTICE 与[应用内许可](../../app/src/main/java/com/meixu6693/dshdeck/about/ui/LicensesScreen.kt)。若开始修改原样文件，须将它改列为改编并调整对应校验。重跑比较并复测[语音与取消](user-acceptance.md#语音输入和唤醒确认)。
- **原生引擎**。从 Oronix 发布工作流追到根目录 `Makefile` 中构建 `libjanux.so` 的命令。除 `janux/` 外，还要核对编译参数及其引入的代码，例如 Oronix 在[引擎目录之外引入的执行策略](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/app/jni/janux/oronix_exec_policy.c)。按 [Janux 升级约定](../../tools/janux/README.md#engine-upgrades) 同步发布物、引擎和源码链接。
- **引擎升级与回退**。旧摘要仅在确认存储兼容后加到 `previousStoreWriters`，未知来源或有待恢复工作区时停止替换。升级后验证旧会话、工具和目录可用。回退也要确认旧引擎能读新写入的数据，禁止用清数据模拟升级成功。

每次只提交同一上游变更及其适配、声明和测试。审查后再次运行检查器。源码移植或客户端重建出错时一起回退这笔提交，保留用户配置和授权。

## 更新 DSH 和组合包

DSH 0.4.1-alpha.1 的审批服务在启动时使用 `systemPrompt`，干净配置下可能先于它启动，连带使权限预设不可用。Web、SDK 和 ACP 的宿主补丁只为 `approval` 补充这一依赖。更新时比较三种模式应用补丁前后的 `--dump-config`，确认审批策略和权限预设不变。待所有支持版本在没有该依赖补丁时都能启动 `approval` 和 `permissionPresets`，并通过授权、拒绝及撤销回归后，一起移除三处声明并更新断言。

1. 分别记录本地 DSH 的 `latest` 或 `alpha`、APK 首装 Bridge 的 `latest` 或 `dev` 解析到的精确版本及摘要。已有用户查实际 Web profile 的来源、开关和版本，保留卸载、停用和自定义来源。远程按该主机的实装与能力核对。
2. 按 [DSH 升级检查](../../.dsh/skills/deck-dsh-upgrade/SKILL.md) 核对发布物、共享服务、导出和补丁，查看对应候选的 [WebView 回归](#webview-回归)报告。先查上游公开扩展点。能由上游接管的能力，在已支持的旧版仍可用的前提下移除对应补丁。不得仅凭 peer 范围或版本号放行。
3. 调整提供方时先更新其兼容声明及测试，再由 Bridge 锁定并打包。注册位置、入口和注入方式由插件包维护，在 Bridge 仓库测试。用真实归档在 Deck 验证首次登记、[兼容预检](android-use-compatibility.md#运行环境兼容性)、Web 启动、总开关和接管。只有公开的宿主能力或兼容契约变化时，才需要相应修改 Deck。
4. 仅在更新构建基线时改直接依赖，按 [Janux 安装锁说明](../../tools/janux/README.md) 重建锁及摘要，审查差异。按[开发入口](README.md#验证入口)用 host 验证锁定组合和候选归档，按改动补跑 jvm、app 与[设备验收](user-acceptance.md)。[正式发布](release.md)前排除 Deck 开发版依赖。
5. DSH 候选失败应保留旧选择。插件管理器直接更改活动 profile，更新后完整重启并复核来源和功能。出现异常先确认实装与回执，必要时在插件管理器恢复已验证版本。APK 回退不会还原插件，不能假设多项更新能一起撤销。

新增功能来源时把维护入口、局部差异、失败处理和对应测试补到本页。需要按 Git 路径追踪的来源再补检查器中的映射。保持来源链接指向完整提交，版本、摘要和成员以实际消费它们的清单为准。单次检查结果留在交付记录里。

## WebView 回归

[DSH WebView 工作流](../../.github/workflows/webview.yml)每天分别解析 `latest` 和 `alpha`。即使通道版本号相同，也会重新生成临时安装锁。只有锁摘要、检查工具和兼容资源均与上次成功记录一致，定时任务才跳过浏览器。缓存失效时重跑。推送到 main 的安装锁、兼容脚本或检查工具变化会触发锁定版回归。手动运行可指定通道、`locked` 或精确版本，始终实跑。

所有模式都只安装上游 DSH 及其依赖。通道和精确版本独立解析。`locked` 先校验仓库安装锁，在副本上用 npm 离线移除其他安装项，检查保留项的版本和摘要不变。报告的安装锁摘要取自实际用于检查的临时锁。Bridge、Android Use 设置页、Touch 等自维护插件不参与这套回归。

优先在 Actions 的「DSH WebView」查看摘要和附件。也可在干净的 Linux x64 环境使用 Node 26、npm、libnss3、libfontconfig1 和中文字体，从仓库根目录运行。命令会在临时目录安装并执行所选版本，仅对可信发布物本地运行。固定的[浏览器工具](../../tools/maintenance/webview/package.json)独立于 APK 安装锁。首次下载较大，本地反复运行可用 `NPM_CONFIG_CACHE` 指定独立 npm 缓存目录，压缩包仍须通过安装锁的完整性校验。更新工具时保留缺少标准库方法、仅支持部分 CSS 锚点、仍按旧规则解析资源地址的样本，最后一个内核作为原生对照。

```sh
# 仓库安装锁，等价于 --webview locked
bash tools/maintenance/verify.sh webview
# 独立解析上游，可把 alpha 改为 latest 或目标精确版本
python3 tools/maintenance/upstreams.py --webview alpha
```

[检查器](../../tools/maintenance/webview/check.mjs)禁用 npm 安装脚本并核对完整性。CI 在无外网、只读挂载的容器内串行启动[浏览器和 DSH](../../tools/maintenance/webview/probe.mjs)。每个内核使用独立临时目录、回环服务和[合成会话](../../tools/maintenance/webview/seed.mjs)，不配置模型、不发送提问。沿用本机 Web 配置的 `followBrowserNetwork: false`，防止浏览器离线状态中断回环连接。仅在临时 profile 设置 `credentialOnboarding: false`，关闭自动凭据引导，直接检查打开模型页时的加载行为。

检查加载真实 DSH 发布物和仓库的文档启动、安全区脚本。验证双向业务帧、会话列表、重载后选中的会话和正文、两种菜单几何位置、模型表单、设备列表及 Markdown 文件预览，同时检查已有原生实现保持不变。此处不加载手机插件，不能代替 host 组合检查、登录与 Android 真机验收。

本地结果在 `build/webview/report.md` 和 `build/webview/report.json`。报告只保留版本、摘要、检查项、能力名、错误分类、状态码和计数等诊断信息，不保存截图、页面正文、启动地址或原始日志。常规 CI 只增加[离线断言](../../tools/maintenance/webview/webview.test.mjs)。浏览器回归失败会在独立工作流中标红，按 GitHub Actions 通知设置提醒维护者，不向应用用户发消息，不改变发布门槛。

- `PASS` 表示全部内核通过，`UNCHANGED` 表示日检复用上次成功记录。均返回 0。
- `FAIL` 返回 1。先看原生对照。若同步失败，核对上游入口、语义标签和测试数据。旧内核单独失败时，按[诊断提示](../../tools/maintenance/webview/diagnose.mjs)复核调用点。缺少但未用到的 API 不触发补丁。脚本无法解析时应由 DSH 调整构建或升级内核。
- `BLOCKED` 返回 2。检查 npm 解析、摘要、运行环境或临时宿主，恢复后重新运行。失败和未执行的矩阵不记为通过。

仍需宿主补偿时，按[既有能力开关](webshell-insets.md#旧版-webview)逐项处理，补[缺失与原生保护断言](../../tools/harness/test-dsh-compat.mjs)并复跑。仅在已确认缺失时启用，保留原生行为。上游已解决时先停用对应项验证。工作流不写回代码、通道或用户配置。
