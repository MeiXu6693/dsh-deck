# Install Deck with a desktop assistant

[简体中文](install-with-agent.md) | English

Use this guide when the user has authorized installation of the release APK on one specified Android device. The user can also download the APK from [Releases](https://github.com/MeiXu6693/dsh-deck/releases/latest) and follow the [setup guide](README.en.md).

## Verify the target and APK

1. Check debugging authorization and select the exact serial supplied by the user. Check the device against the APK's minimum SDK and `arm64-v8a` requirement. If ADB is unavailable, stop after checking the APK.
2. Obtain the unique `Deck-Harness-<tag>-arm64.apk` and `SHA256SUMS` from the same release. Compare the filename and full SHA-256 digest. See the [release workflow](../.github/workflows/release.yml) for the artifact contract.
3. Verify the signature with [apksigner](https://developer.android.com/tools/apksigner) and compare the signer against a trusted release identity. The [build configuration](../app/build.gradle.kts) contains the default certificate fingerprint. Check the package name `com.meixu6693.dshdeck`, version and ABI. Keep development and test builds separate.

```sh
apksigner verify --print-certs "$APK"
aapt2 dump badging "$APK"
```

## Install and hand over

After verifying the target, authorization and APK, use [ADB](https://developer.android.com/tools/adb) on that device. For an existing installation, confirm the upgrade is intended. Stop on a signer conflict, downgrade or insufficient storage. Preserve user data, the existing installation and system security settings.

```sh
adb -s "$ANDROID_SERIAL" install -r "$APK"
adb -s "$ANDROID_SERIAL" shell pm path com.meixu6693.dshdeck
```

Have the user open Deck, choose a channel, wait for the environment to finish installing and enter DSH Web. The user selects the model and grants any required permissions. [Phone control](setup-guide.en.md) is optional. Keep credentials, pairing codes, device identifiers and private conversations out of the report.

Report package verification, installation, first launch and feature checks separately. Mark any unobserved step as unverified.
