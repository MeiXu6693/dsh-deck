# 发版（全自动签名 + 发布）

推一个 `v*` 标签，或者手动 dispatch 一个已有标签，剩下全自动：等 CI、签名、校验、建 Release、传 APK。

## 流程

1. **触发**：`.github/workflows/release.yml`，`push: tags: ["v*"]` 或 `workflow_dispatch`（输入已有标签）。
2. **门禁**（任何一条不满足就失败，不发布）：
   - 标签必须落在 `main` 上（`git merge-base --is-ancestor HEAD origin/main`）；
   - 该提交的 `ci.yml` 必须已经 `completed/success`（最多等 30 分钟）；
   - 标签版本必须等于 `app/build.gradle.kts` 的 `versionName`（`v0.1.91` ↔ `0.1.91`）。
3. **签名**：把 `release` environment 里的 `DECK_KEYSTORE_B64` 解码到 `$RUNNER_TEMP/deck.keystore`（0600），
   通过 `DECK_ANDROID_KEYSTORE` 交给 Gradle；`app/build.gradle.kts` 会核对证书指纹，签完 `apksigner` 再核一遍。
4. **校验**：`apksigner` 的证书 SHA-256、`aapt2` 的 `versionName`、包名 `com.meixu6693.dshdeck`。
5. **发布**：APK 命名成 `Deck-Harness-<tag>-arm64.apk`（应用内更新只认 `Deck-Harness-` 前缀，
   并且 `ABI_APK_SUFFIX` 把 `arm64-v8a` 映射成 `-arm64.apk`；名字不对就会显示「无可用安装包」），附 `SHA256SUMS`；
   同时用 `actions/attest-build-provenance` 生成构建来源证明；`gh release create`（已存在时 `--clobber` 覆盖上传）。
6. **收尾**：`if: always()` 删除临时密钥。

## 需要配置的东西

| 类型 | 名字 | 说明 |
|---|---|---|
| Secret（`release` environment） | `DECK_KEYSTORE_B64` | 已存在（2026-12-02 创建）。base64 的 keystore，证书必须是 `d4cfd1ed…`（已发布版本的签名身份） |
| Secret（可选） | `DECK_KEYSTORE_PASSWORD` / `DECK_KEY_ALIAS` / `DECK_KEY_PASSWORD` | 换专用发布密钥时才需要；缺省沿用 debug 的 `android` / `androiddebugkey` |
| Variable（可选） | `DECK_CERT_SHA256` | 换签名密钥时改成新证书的 SHA-256（不改会直接被 Gradle 校验拦住） |

## 安全约定

- 密钥放在 `release` environment 里，别的 workflow 读不到；`release.yml` 的 job 只有
  `contents: write` / `actions: read` / `id-token: write` / `attestations: write`，其余只读。
- 密钥只写进 `$RUNNER_TEMP`、`chmod 600`，构建完在 `always` 步骤删除；不进产物、不进日志（GitHub 会打码 secret）。
- 能推 `v*` 标签的人才触发签名发布，建议在仓库 Rulesets 里给 `v*` 标签加规则（限制创建者），
  并给 `main` 开分支保护，避免「一次误推 = 一个正式包」。
- 换签名密钥 = App 签名身份变了：老用户必须**卸载重装**才能装上新包。要换的话，
  新密钥、新指纹变量、以及商店/关于页的说明要一起改。

## 回滚

- 发错了：删掉 GitHub Release 和标签，修好后重新推同名标签（或 dispatch 同一标签）。
- 只想重传资产：`gh release upload <tag> <apk> --clobber`，或重跑 workflow（已存在 release 时走 `--clobber`）。
- 签名密钥泄露：立刻在 GitHub 删 secret、作废旧 key；新的签名身份意味着所有用户要卸载重装，按事故处理。
