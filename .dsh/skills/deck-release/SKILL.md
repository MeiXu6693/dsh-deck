---
name: deck-release
description: 在已获发布授权时，检查 dev/main 分支版本、稳定/开发发布工作流和 APK 资产。
---

# DSH Deck 发布

先读[交付约定](../../../docs/dev/delivery.md)和[发布说明](../../../docs/dev/release.md)。开发在 `dev`，稳定发布从 `main` 上的 `vX.Y.Z` 标签产生；开发版是 `dev` 上的 `vX.Y.Z-dev.N` 标签，只发布为 pre-release。发布需要用户明确指定版本并授权推送和发布。普通代码交付停在本地验证和提交。

预检使用 `bash .dsh/skills/deck-release/scripts/release.sh <version> --dry-run`。只有获授权的正式发布才可移除 `--dry-run`。脚本要求当前在 `main`，版本号和更新说明已先在 `dev` 准备好并合入。核对目标仓库与版本、工作树和变更说明。使用现有 Git 与 GitHub CLI 身份，不输出凭据。

发版和签名只走 GitHub Actions 自动构建：本地不制作签名发布包、不自行签名、不本地发布。稳定版由 `main` 上的 `vX.Y.Z` 标签触发 `release.yml`，使用 `release` environment 的正式签名密钥；开发版由 `dev` 上的 `vX.Y.Z-dev.N` 标签触发 `dev-release.yml`，使用 `dev` environment 的开发签名密钥并只发 pre-release。签名密钥只存在于 GitHub secrets；本地 debug keystore 不是发布签名，不能覆盖已发布的开发或正式包。

[发布后检查](scripts/verify-release.sh)可独立核对附件与摘要。工作流没完成、未通过签名检查、附件不可用、用户设备未验证时，分别说明状态。不得重写已发布标签。
