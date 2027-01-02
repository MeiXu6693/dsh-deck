# 发布与核验

## 分支与渠道

- `main`：唯一的开发和发布分支，也是默认分支。功能、修复、依赖更新和内部联调直接提交到 `main`，不再维护 `dev` 分支。
- 稳定版：标签 `vX.Y.Z`（在 `main` 历史内）。App 走[稳定发布工作流](../../.github/workflows/release.yml)，使用 `release` environment 的正式签名密钥，发布到 GitHub `Latest`。
- 开发版：标签 `vX.Y.Z-dev.N`（在 `main` 历史内）。App 走[开发版发布工作流](../../.github/workflows/dev-release.yml)，公开为 GitHub pre-release；包名 `com.meixu6693.dshdeck.dev`，使用 `dev` environment 的开发签名，不读取正式发布密钥，不进入 `Latest`。插件开发版发布到 npm `dev` dist-tag 和 GitHub pre-release，不更新 npm `latest`。

开发进度的正常提交直接进入 `main`；开发版和稳定版都从 `main` 上的标签发布，渠道只由标签区分。Tag 和 GitHub Release 只在用户明确授权后进行。

## 双 APK

每个标签同时构建常规版 `standard` 和兼容版 `gecko`，同渠道使用相同的包名、证书和 `versionName`。设备只装一个 APK。正式包使用 `com.meixu6693.dshdeck`，与开发包隔离。

| 渠道 | 系统 WebView | 内置 GeckoView |
| --- | --- | --- |
| 稳定 | `Deck-Harness-vX.Y.Z-arm64.apk` | `Deck-Harness-vX.Y.Z-gecko-arm64.apk` |
| 开发 | `DSH-Deck-vX.Y.Z-dev.N-dev-arm64.apk` | `DSH-Deck-vX.Y.Z-dev.N-dev-gecko-arm64.apk` |

基础版本使用正偶数 `versionCode`，兼容版取该值加一。例如 0.1.130 使用 130、131。下一个基础版本将 `versionCode` 至少增加 2，使两个新包都能覆盖上一版。只有同一开发通道、同一变体的较新 `-dev.N` 可等码升级。

检查更新、一键更新和每日检查按已装变体选择唯一的同名附件。只有用户点「下载兼容版」才可选择同版本或更高版本的 Gecko 包。下载和安装前检查渠道与文件名，安装前复核 SHA-256、包名、版本、引擎标记、版本码和签名。无有效摘要的兼容版不可安装。Android 确认覆盖后保留应用数据。网页存储不跨引擎迁移，可能需重新登录。取消时保持原变体。不要卸载或尝试覆盖为同版本的常规版。

## 准备与稳定发布

1. 在 `main` 上准备版本：更新 `app/build.gradle.kts` 的 `versionCode` 和 `versionName`，并填写更新说明 `## v<version>` 段，提交并推送，等 `main` 的 CI 通过后再发版。若要交付 Android Use 组件变更，先按各组件的发布流程生成对应稳定版或开发版。组合包锁定组件版本。App 首装按 APK 通道获取最新组合包，单独发布插件无需更新 App。正式发布 App 时检查[构建基线](../../tools/janux/README.md)不含 Deck 开发依赖。验证已发布的组合包和首次登记结果。未发布的本地归档仅供联调。
2. 稳定版标签对应的 `package.json`/锁文件不得包含 Deck 自己插件的 `-dev` 版本。
3. 在 `main` 上先用[发布助手](../../.dsh/skills/deck-release/scripts/release.sh)的 `--dry-run` 预检，再正式执行：脚本只检查已提交的版本和更新说明，创建并推送 `vX.Y.Z` 标签，等待工作流并核验附件。Git 使用已有认证，GitHub CLI 读取工作流状态。

## 开发机联调

默认在 meixu 编译并签名，Tower 和 GitHub 共用[开发签名脚本](../../tools/maintenance/sign-dev.sh)。从 `main` 构建，先按[构建基线](../../tools/janux/README.md)准备 Janux 和 Android SDK，设置 `ANDROID_HOME`。将 `N` 换成尚未使用的递增序号。设备联调无需打标签或发布。

```bash
python3 tools/janux/prepare_runtime.py
./gradlew -PdevInstall -PunsignedDevBuild -PdeckShrink=true -PdevVersionSuffix=-dev.N :app:assembleStandardPerf :app:assembleGeckoPerf
for engine in standard gecko; do
    bash tools/maintenance/sign-dev.sh app/build/outputs/apk/"$engine"/perf/*.apk "../deck-dev-$engine.apk"
done
```

本地开发密钥保存在构建用户的 `~/.local/share/deck/dev-signing/`，可用 `DECK_DEV_SIGNING_DIR` 指定目录。目录仅限该用户访问，包含 `deck-dev.p12` 和 `password`。GitHub 的 `dev` 环境使用 `DECK_DEV_V2_KEYSTORE_B64`、`DECK_DEV_V2_PASSWORD` 两个 secret 和 `DECK_DEV_V2_CERT_SHA256` 变量。需要云端联调时在 `main` 手动运行开发版工作流，填入未发布的 `vX.Y.Z-dev.N` 并勾选 `device_only`。

用 `apksigner verify --print-certs <APK>` 核对开发包 `com.meixu6693.dshdeck.dev` 的证书 SHA-256。当前指纹为 `71c3cc4dc4f7b6943cafd8c0397f79db21472438d2e1c3120970164bb2717314`。仓库中的 `deck-dev.lineage` 只含公开证书和轮换证明，允许从旧指纹 `b3a4695e1acd351d6e4596fe0b6341632624ea766555df261f08d1f13c375a30` 保留数据升级。升级后无法用旧签名直接覆盖，回退代码也需用新签名重新构建。

在已获授权的设备上，核对包名和开发证书后使用 `adb -s <设备> install -r <APK>` 覆盖安装。遇到签名冲突时保留原安装和数据。

## 开发版公开发布

1. 在 `main` 上保持 `versionName` 为下一个稳定版本号，准备开发构建；无需为每个开发标签再改版本号。
2. 在 `main` 上创建并推送 `vX.Y.Z-dev.N` 标签。`dev-release.yml` 校验标签在 `main` 历史内后，按上述联调流程构建并签名，再核对包名、版本和开发证书。
3. 开发版 APK 与摘要由[开发版工作流](../../.github/workflows/dev-release.yml)发布为 GitHub pre-release。正式版更新检查读取 `/releases/latest`，不会把 pre-release 当作稳定更新。
4. 插件在 `main` 上推送 `vX.Y.Z-dev.N` 标签即可发布到 npm `dev` 和 GitHub pre-release；稳定版从 `main` 上的 `vX.Y.Z` 标签发布到 `latest`。

## 签名与核验

正式构建与 Dev 构建均传入 `-PdeckShrink=true`，启用 R8 和资源压缩。[双包校验](../../tools/maintenance/verify-apk-pair.sh)限制常规版为 30,000,000 字节、兼容版为 130,000,000 字节。超限时先检查压缩参数和 APK 内的 DEX、资源与原生库。升级 Gecko 时一起核对版本目录、引擎文件摘要、第三方声明和设备回归。Gecko 安全更新需要重新发包。

稳定工作流要求标签对应的提交在 `main` 历史内且 CI 成功，标签严格为 `vX.Y.Z`。签名输入只在 `release` environment 配置，不能写入源码、日志、说明或测试数据。由发布工作流核对签名证书、对齐、包名、版本、调试标志、运行时内容与 ABI，再生成构建证明和发布附件。

每个标签交付两个 APK 和一份 `SHA256SUMS`。用[稳定版发布检查脚本](../../.dsh/skills/deck-release/scripts/verify-release.sh)对照两个 GitHub 附件的摘要，使用 `--download` 可另行复核下载的字节。开发版需单独核对 pre-release 状态、附件、开发证书与摘要。下载摘要、构建证明、签名证书和系统安装结果各自提供不同证据。

## 保留与失败处理

每个仓库的 GitHub Releases 只保留最新一个稳定版；发布新的稳定版后清理旧稳定 Release 和 Tag。追溯旧源码使用 commit SHA，文档不再链接会被清理的 Tag。npm 历史版本保持不可变。构建输入相关的 `runtime-*` 预发布不属于可清理的版本，构建清单仍依赖它。

查看失败阶段和公开状态。可修复的基础设施故障可以重跑相同提交的工作流。已公开的代码或版本有误时，用递增版本发布更正，保留既有标签和变更记录。升级、手机控制和已有工作区是否可用仍需[设备验证](../../tools/device-probes/README.md)。
