# 发布 APK

打 `v*` tag 会触发 [Release APK](../../.github/workflows/release.yml) 自动构建**已签名**的发布包并建立 GitHub Release。只有两个 APK 和校验和，不上传源码包。

## 发版前

1. `app/build.gradle.kts` 的 `versionCode` 加 1，`versionName` 写成 tag 去掉 `v` 的部分（例如 `0.1.58`）。CI 会核对两者与 tag 一致，不一致直接失败。
2. 写发布说明 `docs/releases/vX.Y.Z.md`，内容写用户能感知的变化，一条一句；没有这个文件时 release 说明为空。CI 会在说明前面自动加上「下载哪个」一节（`.github/release-download.md`），所以这里不用再写选包说明。
3. 本地构建一次并试用：`./gradlew :app:assembleRelease`（或 `TASKS=:app:assembleRelease bash tools/harness/build-android-candidate.sh`）。

## 发版

```bash
git push origin main
git push origin v0.1.58      # 推送 tag 即触发自动发布
```

流水线做的事：从 secret 还原签名密钥 → `:app:assembleRelease`（带 `-PharnessRuntimePublicKey`）→ 校验证书指纹与版本号 → 生成 `Deck-Harness-vX.Y.Z.apk`、`Deck-Harness-vX.Y.Z-arm64.apk`、`SHA256SUMS` → 建/更新 release 并标为 latest。

## 签名

- 发布包必须用与已安装版本相同的密钥签名，证书 SHA-256 是 `d4cfd1…ca3ec`；`app/build.gradle.kts` 在设置了 `DECK_ANDROID_KEYSTORE` 时会校验指纹，密钥不对构建直接失败。
- CI 从仓库 secret `DECK_KEYSTORE_B64`（keystore 文件的 base64）还原到 `$RUNNER_TEMP`；debug key 的 store 密码和 key 密码都是 `android`，别名 `androiddebugkey`。
- 换密钥等于换发行方：老用户无法覆盖安装，不要换。

## 手动触发

Actions → **Release APK** → Run workflow，填已有 tag：

- `publish=false`（默认）：只构建并校验签名，产物作为 workflow artifact 下载，不动 release。
- `publish=true`：等价于推 tag，会创建或更新 release 并上传资产。

## 失败与兜底

- 上传失败或超时：重跑 workflow 即可，上传用 `--clobber` 覆盖同名资产。
- 本机兜底：`TASKS=:app:assembleRelease bash tools/harness/build-android-candidate.sh` 出包，校验签名后 `gh release upload <tag> ... --clobber` 补传，资产命名与发布说明保持一致。
- GitHub 给任何 release 自动附带 Source code zip/tar.gz 是平台行为，删不掉，也不需要删。
