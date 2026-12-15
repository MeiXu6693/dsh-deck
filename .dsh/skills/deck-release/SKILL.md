---
name: deck-release
description: 按仓库现有 CI 流程给 DSH Deck 打正式版：预检版本号与 CHANGELOG、打 v* 标签、推送、等签名发布工作流完成，并在发布后校验资产命名与 SHA-256。适用于要发新版、确认某版本是否已发布、或 release workflow 失败需要定位时。
whenToUse: 要发 DSH Deck 新版本、要确认某个 v* 标签是否已发布/APP 内更新能否识别、或 Build release APKs 工作流失败需要看是哪一步时。
---

# DSH Deck 发版

- 仓库：`github.com/MeiXu6693/dsh-deck`
- 发布工作流：[`.github/workflows/release.yml`](../../../.github/workflows/release.yml)
- 触发方式（workflow 声明）：`push` 到 `v*` 标签，或 `workflow_dispatch` 并给一个已有标签
- 流程说明文档：[`docs/dev/release.md`](../../../docs/dev/release.md)
- 两个脚本：`.dsh/skills/deck-release/scripts/release.sh`（发版）、`.../scripts/verify-release.sh`（发布后校验）

## 一键发版

```bash
# 1. 在 CHANGELOG.md 写 `## v<版本> — <日期>` 段（可以不提交，发版提交会一起带上）
# 2. 版本号不用手改，脚本会改 app/build.gradle.kts
bash .dsh/skills/deck-release/scripts/release.sh 0.1.92 --dry-run   # 只预检：分支、同步、标签、版本号、CHANGELOG
bash .dsh/skills/deck-release/scripts/release.sh 0.1.92             # 改版本号 -> 提交 -> 打标签 -> 推送 -> 等发布 -> 校验
```

脚本做的事（每步都是 workflow 或仓库里已有的规则，没有额外推测）：

1. 预检：在 `main`、工作区干净（只看已跟踪文件）、与 `origin/main` 一致、`v<版本>` 标签不存在、
   `CHANGELOG.md` 有 `## v<版本>` 段、新版本大于当前 `versionName`；
2. 把 `app/build.gradle.kts` 的 `versionCode` 加一、`versionName` 改成新版本（`CHANGELOG.md` 若还没提交，随这次提交一起带上）；
3. `git commit -m "build(release): v<版本>"`，打 annotated tag；
4. 推送 `main` 和标签：有 `gh auth token` 时用它做一次 Basic 认证的 push（token 只在进程内，不打印、不落盘），
   没有就退回普通 `git push`；
5. 轮询这次提交的 `release.yml` run，成功则调用同一目录下的 `verify-release.sh`，失败则打印失败步骤的 run 链接。

## workflow 的硬性规则（与 `release.yml` 一致）

- 标签格式 `vX.Y.Z`（可带 `-预发布` 后缀），必须落在 `main` 的提交上；
- 该提交的 `ci.yml` 必须是 `completed/success`，最多等 30 分钟；
- 标签去掉 `v` 必须等于 `app/build.gradle.kts` 的 `versionName`；
- 在 `release` environment 里取 secret `DECK_KEYSTORE_B64`（base64 keystore）；
  可选 `DECK_KEYSTORE_PASSWORD` / `DECK_KEY_ALIAS` / `DECK_KEY_PASSWORD`，variable `DECK_CERT_SHA256` 可覆盖期望证书指纹；
- 构建后校验：`apksigner` 的证书 SHA-256 默认必须是 `d4cfd1eda7a057e5d269d399d481d3284efe2c9f98bf37c1e77db594359ca3ec`
  （已发布版本的签名身份），`aapt2` 校验 `versionName` 与包名 `com.meixu6693.dshdeck`；
- 资产命名固定为 `Deck-Harness-<tag>-arm64.apk` 加 `SHA256SUMS`。应用是 Harness 产品
  （`app/build.gradle.kts` 里 `HARNESS_PRODUCT = true`），`Releases.pickAsset()` 只接受
  `Deck-Harness-` 前缀，并按 `ABI_APK_SUFFIX`（`arm64-v8a` → `arm64`）找 `-arm64.apk`；
  名字不对时，设置页更新弹窗显示「无可用安装包」；
- 重跑同一标签时，workflow 先删掉同一 release 里名字不再匹配的 APK 资产，再 `--clobber` 上传。

## 发布后校验

```bash
bash .dsh/skills/deck-release/scripts/verify-release.sh 0.1.91            # 资产命名、大小、SHA256SUMS 与附件 digest 是否一致
bash .dsh/skills/deck-release/scripts/verify-release.sh 0.1.91 --download # 另外下载 APK 复核 sha256（约 185 MiB）
```

## 失败定位

```bash
gh run list --workflow=release.yml --limit 5
gh run view <run-id> --log-failed
```

已实际遇到并修掉的两类失败：

1. **Verify 步骤失败、`signer` 为空**：`apksigner --print-certs` 的输出没有按预期前缀解析。
   现在按大小写无关的 `SHA-256 digest: <64 hex>` 提取，失败会打印 apksigner 原文；
2. **APP 更新提示「无可用安装包」**：资产名不符合 Harness 前缀 / ABI 后缀（发成过 `Deck-0.1.91.apk`）。
   按 `Deck-Harness-<tag>-arm64.apk` 重发即可。

## 安全约定

- 签名密钥只在 `release` environment 的 secret 里；job 权限只有
  `contents: write`、`actions: read`、`id-token: write`、`attestations: write`；
- 密钥解码到 `$RUNNER_TEMP`（0600），`always` 步骤删除；不进产物、不进日志；
- 建议在仓库设置里给 `main` 开分支保护、给 `v*` 标签加 Ruleset 限制创建者——否则能推标签的人就能触发正式签名发布；
- 换签名密钥 = 用户必须卸载重装（Android 覆盖安装要求同一签名），同时要改 `DECK_CERT_SHA256`。

## 边界（代码里没有的能力，不要假设）

- 系统安装器必须用户确认：`app/src/main/java/com/meixu6693/dshdeck/about/ApkUpdater.kt` 的
  `installIntent()` 返回 `ACTION_VIEW` + APK MIME，没有静默覆盖安装；无人值守安装需要另加
  Shizuku/无线调试通道，当前代码没有；
- `release.yml` 只查 `ci.yml` 的成功结果，不重跑测试；CI 红了就不会发布；
- 发布产物未签名与签名两种情况都不会自动回滚，错了按 `docs/dev/release.md` 的回滚办法处理。
