# Deck arm64 runtime

The [versioned inputs](https://github.com/MeiXu6693/dsh-deck/releases/tag/runtime-5a5e5a04d12e) are build dependencies. Install the signed Deck APK from the application release. The APK works without a separate runtime download.

Run these commands from the repository root with JDK 17, Android SDK 36, Python 3.11+ and curl installed.

```sh
bash tools/appine/fetch.sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease
python3 tools/appine/verify-apk.py app/build/outputs/apk/release/*.apk
```

The release task builds an unsigned APK when no signing material is configured. For offline builds use `python3 tools/appine/prepare-runtime.py --inputs DIR` with rootfs.tar.gz, libappine.so and the repository's pnpm.zip. The script checks the size, SHA-256 and dependency manifests. The Android asset name is rootfs.tgz to prevent automatic decompression.

## Corresponding source

- [Deck source for v0.1.96](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.96), AGPL-3.0-only. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in core/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Alpine package inventory](../../app/src/main/assets/runtime/packages.json) records each origin, version, aports repository and commit. Use `python3 tools/sandbox/runtime-sources.py OUT_DIR` to collect matching recipes, patches and upstream source archives with SHA-512 verification. Use `--only ORIGIN` for one package. The package sources are also available from [Alpine aports](https://github.com/alpinelinux/aports) and [Alpine distfiles](https://distfiles.alpinelinux.org/distfiles/v3.22/).
- The offline image recipe in expand-image.py checks the base, locked APKs, Node archive for npm and bridge inputs. Its arguments are the base archive, Alpine cache, Node archive, bridge package and output. See [package notices](../../licenses/THIRD_PARTY_NOTICES.md), [DSH dependency lock](../harness/package-lock.json), [Node.js](https://github.com/nodejs/node/tree/v26.15.0), [Deck bridge](https://github.com/MeiXu6693/dsh-deck-bridge) and [Deck phone](https://github.com/MeiXu6693/dsh-deck-phone).

## Upgrades

Appine uses the private appine-rootfs directory. Upgrades leave legacy rootfs data in place. Tools and configuration installed in the old environment are not automatically imported. An explicit sandbox reset or clearing app data deletes the private sandbox. Keep a separate backup of important files.
