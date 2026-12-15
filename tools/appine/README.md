# Deck arm64 runtime

The [versioned inputs](https://github.com/MeiXu6693/dsh-deck/releases/tag/runtime-5a5e5a04d12e) are build dependencies. Install the signed Deck APK from the application release. The APK supplies Appine, Alpine and Node 26. Choose latest or alpha on first launch. Deck fetches the pinned npm CLI, verifies its SHA-512 digest and uses it inside Appine to install the selected DSH release, the Deck plugin bundle, Koffi and pnpm together. Keep Deck in the foreground during installation.

Run these commands from the repository root with JDK 17, Android SDK 36, Python 3.11+, GNU gzip and curl installed.

```sh
bash tools/appine/fetch.sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease
python3 tools/appine/verify-apk.py app/build/outputs/apk/release/*.apk
```

The release task builds an unsigned APK when no signing material is configured. For offline builds use `python3 tools/appine/prepare-runtime.py --inputs DIR` with rootfs.tar.gz and libappine.so. The script verifies input sizes and SHA-256 digests. For the historical base archive, node-image.py removes DSH, the Deck bridge and the npm CLI. Only the resulting verified Node image enters the APK. The Android asset name is rootfs.tgz to prevent automatic decompression.

## Corresponding source

- [Deck source for v0.1.97](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.97), AGPL-3.0-only. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in core/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Alpine package inventory](../../app/src/main/assets/runtime/packages.json) records each origin, version, aports repository and commit. Use `python3 tools/sandbox/runtime-sources.py OUT_DIR` to collect matching recipes, patches and upstream source archives with SHA-512 verification. Use `--only ORIGIN` for one package. The package sources are also available from [Alpine aports](https://github.com/alpinelinux/aports) and [Alpine distfiles](https://distfiles.alpinelinux.org/distfiles/v3.22/).
- The original input recipe in expand-image.py checks the base, locked APKs, Node archive for npm and bridge inputs. Its arguments are the base archive, Alpine cache, Node archive, bridge package and output. See [package notices](../../licenses/THIRD_PARTY_NOTICES.md), [Node.js](https://github.com/nodejs/node/tree/v26.15.0), [Deck bridge](https://github.com/MeiXu6693/dsh-deck-bridge) and [Deck phone](https://github.com/MeiXu6693/dsh-deck-phone).

## Upgrades

Appine uses the private appine-rootfs directory. A base image change invalidates the previous DSH selection. Choose a channel again when prompted. npm downloads a new release into its own directory. Deck switches to it after validation. Upgrades leave legacy rootfs data in place. Tools and configuration installed in the old environment are not automatically imported. An explicit sandbox reset or clearing app data deletes the private sandbox. Keep a separate backup of important files.
