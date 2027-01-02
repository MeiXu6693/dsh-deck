---
name: deck-release
description: 在已获发布授权时，检查 DSH Deck 的 main 分支版本、开发预发布或稳定发布工作流、签名和 APK 附件。
---

# DSH Deck 发布

用户只要 dev 包或安装到手机时，走[开发包交付](../deck-android-dev/SKILL.md)，不创建标签或 Release。公开发布先读[交付约定](../../../docs/dev/delivery.md)和[发布说明](../../../docs/dev/release.md)，核对目标仓库、`main` 提交、版本和对应渠道的发布授权。使用已有 Git 与 GitHub CLI 身份，不输出凭据。

- **开发预发布**由 `vX.Y.Z-dev.N` 标签触发 [dev-release.yml](../../../.github/workflows/dev-release.yml)。GitHub 的 `dev` 环境与本地共用[开发签名脚本](../../../tools/maintenance/sign-dev.sh)、开发证书和轮换证明。只发布为 pre-release，不更新 Latest。
- **稳定发布**需要用户明确授权。先确认工作树干净、版本号和更新说明就绪，再用 `bash .dsh/skills/deck-release/scripts/release.sh <version> --dry-run` 预检。正式执行时移除 `--dry-run`。由 `vX.Y.Z` 标签触发 [release.yml](../../../.github/workflows/release.yml)，仅使用 GitHub 的 `release` 环境进行正式签名。

每个标签按[双 APK 规则](../../../docs/dev/release.md#双-apk)一起发布常规版和兼容版，核对同渠道签名、相邻版本码和两条摘要。[稳定版发布后检查](scripts/verify-release.sh)可独立核对两个附件与摘要。工作流没完成、未通过签名检查、附件不可用、用户设备未验证时，分别说明状态。不得重写已发布标签。
