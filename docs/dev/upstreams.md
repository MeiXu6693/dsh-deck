# 上游维护关系

先确定更新的是哪个输入，再找消费它的模块。**构建基线、通道候选、设备实装分开记录。** 开发机上相邻仓库的分支、标签和 npm 通道都不能证明手机装了什么。

在 Deck 根目录运行 `python3 tools/maintenance/upstreams.py`。只需 Python 3.9+，可离线查看安装锁中的直接依赖、Bridge 实际打包的成员、Node 和引擎，以及可比较的源码基线。[检查器](../../tools/maintenance/upstreams.py)复用[运行时校验](../../tools/janux/runtime_contract.py)，检查仓库里的锁、引导输入、来源链接与原样文件。它不下载依赖，也不判断设备兼容性。

## 按更新对象定位

| 上游与引入方式 | 版本或来源依据 | Deck 的维护边界 |
| --- | --- | --- |
| [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) · 本机 npm 安装 | [直接依赖](../../tools/harness/package.json) → [安装锁](../../tools/harness/package-lock.json) → [锁摘要](../../tools/janux/runtime.json) | [DshRegistry](../../app/src/main/java/com/meixu6693/dshdeck/harness/DshRegistry.kt) 按通道解析，[install](../../install/src/main/kotlin/com/meixu6693/dshdeck/harness/DshInstall.kt) 生成计划，app 在候选目录里验证、切换。会话、预设、审批和插件由 DSH 管理。[Web 配置](../../app/src/main/assets/harness/deck-web.yml) 只适配宿主差异。 |
| [Bridge](https://github.com/MeiXu6693/dsh-deck-bridge) · Android Use 组合包 | Bridge 的 [package.json](https://github.com/MeiXu6693/dsh-deck-bridge/blob/main/package.json) 决定成员、精确版本和随包交付范围，[注册补丁](https://github.com/MeiXu6693/dsh-deck-bridge/blob/main/cordis.patch.yml) 决定插入位置和注入。核对目标版本归档中的同名文件 | Bridge 提供手机桥和设置。[Android CUA](https://github.com/MeiXu6693/dsh-cua-android) 随包携带 [DSH 适配声明](https://github.com/MeiXu6693/dsh-cua-android/blob/main/lib/deck-compat.json)，[Touch](https://github.com/MeiXu6693/dsh-deck-touch) 管触控路由。Workflow 等其他成员随 Bridge 变动。[Phone](https://github.com/MeiXu6693/dsh-deck-phone) 是旧的独立工具，不能当作 CUA 补装。 |
| [DS Harness Remote](../../tools/remote-client/README.md) · 编译进 APK 的客户端 | [构建脚本](../../tools/remote-client/build.mjs) 的源码提交和独立的 [npm 锁](../../tools/remote-client/package-lock.json) | 按客户端说明从干净检出重建并一同审查 [app.js](../../app/src/main/assets/remote/app.js) 与 [licenses.txt](../../app/src/main/assets/remote/licenses.txt)。[远程主机](remote-connection.md) 自行更新 Web 和插件。官方 HTTPS 直连、Remote 网关与手机控制能力分别验证。 |
| Mika · 分叉后选择性移植 | [原始版本、提交与许可](../../licenses/THIRD_PARTY_NOTICES.md#mika)，另见 [NOTICE](../../NOTICE) | 从 [capsule](../../app/src/main/java/com/meixu6693/dshdeck/capsule/) 和 [OverlayHost](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/a11y/OverlayHost.kt) 找浮窗。副屏预览与接管由 [PhonePreview](../../app/src/main/java/com/meixu6693/dshdeck/webshell/PhonePreview.kt) 和 Deck 授权逻辑协作。只移植适用的修复，保留 Deck 包名、会话与授权。 |
| GVoice Air · 原样文件和摘取改编 | [固定提交、原件摘要与改动](../../licenses/THIRD_PARTY_NOTICES.md#gvoice-air)，[本地源码](../../app/src/main/java/com/gvoice/air/) | RecorderGuard 原样比对。助手事件只移植到 VoiceInterceptor，设备识别只取 OemProfileRegistry 与 DeviceDetector 的相关部分。[VendorWake](../../app/src/main/java/com/meixu6693/dshdeck/assistant/VendorWake.kt) 管授权、开关和转接。拒绝授权、非目标窗口或取消时不得开始录音或误投。 |
| [Extinguish 对照源码](https://github.com/Moderpach/Extinguish/tree/a6043ee18a8acc94fcee7085b59f61c14717a643) · 做法参考 | [DisplayPowerControl](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/DisplayPowerControl.kt) 的注释。链接是复查起点，原参考版本未知 | 只比较物理显示控制的行为。不要整段同步或作为 APK 依赖。已有助手身份限制、遮罩回退、亮屏及超时恢复见 [VolumeKeyDarkScreenController](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/a11y/VolumeKeyDarkScreenController.kt)。 |
| scrcpy · 局部改编，Shizuku · 可选服务 | [ShellContext 文件头](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/ShellContext.kt) 和 [scrcpy 声明](../../licenses/THIRD_PARTY_NOTICES.md#scrcpy) 未指定原提交。[Shizuku 依赖](../../gradle/libs.versions.toml) 由 Gradle 管理 | 用 Mika 同路径追溯已有改编。更新 API 和 provider 时一起核对，保留用户授权、身份检查及服务不可用时的行为。 |
| Oronix → Janux · 从发布 APK 提取原生引擎 | [运行时清单](../../tools/janux/runtime.json) 固定 Oronix 提交、发布物和 arm64 引擎。[准备脚本](../../tools/janux/prepare_runtime.py) 分别校验 | 只取未改动的 libjanux.so。[janux 模块](../../janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/) 通过 GuestRuntime 接入进程和工作区，[app](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/) 管 Android 存储和引导。 |
| Alpine、Nix、Node、npm 及原生模块 · 设备下载 | [镜像标识](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/BundledRuntime.kt)、[引导根路径](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/JanuxBootstrap.kt)、[闭包](../../app/src/janux/assets/janux/closure.json)、运行时清单、DshInstall 中的 npm 固定值和安装锁 | 按 [Provisioning](../../tools/janux/README.md#provisioning) 联动复核签名、路径、摘要、Node ABI、glibc、Koffi 和 pnpm。运行时下载的包不进 APK。 |
| Bubblewrap · 固定源码与补丁 | [交叉构建输入](../../tools/janux/build-bwrap.sh) 和 [设备补丁](../../tools/janux/android-devices.patch) | [从源码重建](../../tools/janux/README.md#bubblewrap)后成对更新 bwrap 和运行时清单。验证私有共享内存、只读根、设备限制和已授权写入。 |
| 其他库与资源 | [Gradle 目录](../../gradle/libs.versions.toml) 及各模块构建文件、[Relay](../../companions/relay/go.mod) 与 [go.sum](../../companions/relay/go.sum)、[DSH 图标和动画](../../licenses/THIRD_PARTY_NOTICES.md#deepseek-harness-artwork)、[CA 包头部来源](../../app/src/main/assets/harness/ca-certificates.pem) | 按各自包管理器或资源来源升级。独立复查资源转换、许可和打包范围。Gradle 依赖方向见[编译边界](delivery.md#编译边界)。 |

## 比较源码

在仓库外准备含基线和候选提交的上游 Git 仓库。把下面的 HEAD 换成已获取的标签、分支或提交即可。比较只读取 Git 对象，忽略工作树，不会切分支或把上游文件写入 Deck。浅克隆若缺少基线，先按清单里的完整提交补齐。

```sh
python3 tools/maintenance/upstreams.py --compare gvoice ../GVoice-Air HEAD
python3 tools/maintenance/upstreams.py --compare mika ../Mika HEAD
```

也可指定 `extinguish`、`janux`（传 Oronix 仓库）、`bubblewrap` 或 `remote`。输出是基线、解析后的候选提交、路径对应及变更文件。用输出的两个完整提交在上游执行 `git diff BASE CANDIDATE -- PATH` 逐项审查。移动会显示为删除与新增。范围外的新增能力、调用者和构建条件仍需人工确认，尤其是 Mika 的其他模块和 GVoice 的服务拆分。无差异只说明列出的范围未变。

- **分叉与参考**。Mika 的分叉起点保持不动。移植时在提交中写清上游提交、采用的路径、保留的 Deck 差异和验证结果。下次用该路径上次审过的提交缩小差异范围。复测[浮窗贴边](user-acceptance.md#鲸鱼和副屏贴边)与接管。Extinguish 的参考链接只在重新比对后推进，复查[息屏规则](../../app/src/test/java/com/meixu6693/dshdeck/cap/phone/a11y/VolumeKeyDarkScreenRulesTest.kt)。需要引入代码时先单独复核来源和许可。
- **选取源码**。更新 GVoice 时先对比原件和改编来源，再从候选提交取原件、复核摘要。更新改编文件头、[声明](../../licenses/THIRD_PARTY_NOTICES.md)、NOTICE 与[应用内许可](../../app/src/main/java/com/meixu6693/dshdeck/about/ui/LicensesScreen.kt)。若开始修改原样文件，须将它改列为改编并调整对应校验。重跑比较并复测[语音与取消](user-acceptance.md#语音输入和唤醒确认)。
- **引擎和生成物**。按 [Janux 升级约定](../../tools/janux/README.md#engine-upgrades) 同步发布物、引擎和源码链接。旧摘要仅在确认存储兼容后加到 `previousStoreWriters`，未知来源或有待恢复工作区时停止替换。升级后验证旧会话、工具和目录可用。回退也要确认旧引擎能读新写入的数据，禁止用清数据模拟升级成功。

每次只提交同一上游变更及其适配、声明和测试。审查后再次运行检查器。源码移植或客户端重建出错时一起回退这笔提交，保留用户配置和授权。

## 更新 DSH 和组合包

1. 分别记录本地 DSH 的 `latest` 或 `alpha`、APK 首装 Bridge 的 `latest` 或 `dev` 解析到的精确版本及摘要。已有用户查实际 Web profile 的来源、开关和版本，保留卸载、停用和自定义来源。远程按该主机的实装与能力核对。
2. 按 [DSH 升级检查](../../.dsh/skills/deck-dsh-upgrade/SKILL.md) 核对 npm 发布物、共享服务、导出和补丁。先查上游公开扩展点。能由上游接管的能力，在已支持的旧版仍可用的前提下移除对应补丁。不得仅凭 peer 范围或版本号放行。
3. 调整提供方时先更新其兼容声明及测试，再由 Bridge 锁定并打包。用真实归档复查成员、注册、总开关装卸和[兼容检查](android-use-compatibility.md#运行环境兼容性)。布局或所需能力改变时，先验证老组合包和新组合包，再交付能识别它们的宿主。额外成员不应变成 Deck 的第二份固定清单。
4. 仅在更新构建基线时改直接依赖，按 [Janux 安装锁说明](../../tools/janux/README.md) 重建锁及摘要，审查差异。按[开发入口](README.md#验证入口)用 host 验证锁定组合和候选归档，按改动补跑 jvm、app 与[设备验收](user-acceptance.md)。[正式发布](release.md)前排除 Deck 开发版依赖。
5. DSH 候选失败应保留旧选择。插件管理器直接更改活动 profile，更新后完整重启并复核来源和功能。出现异常先确认实装与回执，必要时在插件管理器恢复已验证版本。APK 回退不会还原插件，不能假设多项更新能一起撤销。

新增来源时把维护入口、局部差异、失败处理和对应测试补到本页。需要按 Git 路径追踪的来源再补检查器中的映射。保持来源链接指向完整提交，版本、摘要和成员以实际消费它们的清单为准。单次检查结果留在交付记录里。
