# Deck arm64 runtime

The [versioned inputs](https://github.com/MeiXu6693/dsh-deck/releases/tag/runtime-5a5e5a04d12e) supply libappine.so only. The Android app reads [the single recipe](../../app/src/main/assets/appine/MANIFEST.json) and [init.sh](../../app/src/main/assets/appine/init.sh) after channel selection. Neither a composite image nor an npm package is shipped.

Run these commands from the repository root with JDK 17, Android SDK 36, Python 3.11+, GNU gzip and curl installed.

```sh
bash tools/appine/fetch.sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease
python3 tools/appine/verify-apk.py app/build/outputs/apk/release/*.apk
```

The release task builds an unsigned APK when no signing material is configured. For offline builds use `python3 tools/appine/prepare-runtime.py --inputs DIR` with the verified libappine.so. Move any obsolete assets/appine/rootfs.tgz outside the checkout before building. The input check rejects stale files.

## First setup contract

1. Inputs are an arm64 device, network permission in Deck, sufficient private storage and a user-selected DSH channel. Resolve the channel, then retrieve the exact minirootfs over HTTPS. The recipe mirrors are probed from the device with a small Range request and ordered by measured speed, with failed mirrors tried last. Verify the minirootfs length and SHA-256 before calling Appine importRootfs on a temporary store.
2. The script runs under /bin/sh in that store. Its first argument is a versioned repository URL. The remaining arguments are apk package constraints from the APK. Keep TLS and apk signature verification enabled. Exit 65 means apk failed. Other nonzero exits stop installation. Success requires DECK_ALPINE_OK, DECK_BWRAP_OK from the bare-Bubblewrap read-only probe, and a separate Node 26 ABI 147 self-test. Download mirrors and proxies are passed only to the first-run installers; they are not written into the user's normal guest shell or npm configuration.
3. Activate the store only after verification. Download and verify npm, then install DSH, the Deck plugin bundle, Koffi and pnpm. A valid 0.1.97 store retains its existing DSH selection. Changing a recipe requires a new activity identifier and a compatibility decision. Repository patch versions can move. Record the actual versions during device acceptance.
4. Verify no runtime download before selection, failure and retry, tools and plugin loading, DSH Web, cold startup and restart without reinstalling. Preserve the old store on failure. Never substitute a previous APK or skip the APK audit.

## Native Node addons

A fresh DSH installation or version change runs `deck-native-addons.cjs` after npm and before selection. The installer keeps `--ignore-scripts`. It checks installed lockfile entries for a root binding.gyp and glibc binaries in prebuilds/linux-arm64. Packages with a musl alternative or existing Release build are skipped. Binary-only addons, other layouts and plugins installed separately by the user fall outside this step.

When needed, the installer obtains make, g++ and Node 26 headers from the signed Alpine repositories. These tools stay in the store. The bundled npm CLI supplies node-gyp. Bubblewrap runs the build with a separate network namespace, read-only dependencies and a disposable copy of the package. The verified build/Release output takes priority over the unmodified prebuild in loaders such as node-pty. A failed build prevents activation. The same-version shortcut is unchanged, so replacing just the APK leaves previously installed native modules intact.

Run `node --test tools/harness/test-native-addons.mjs` for selection cases. After a clean install use `dshInteractiveTerminalOpensWritesResizesAndExits` for a real terminal round trip. Loading the module alone cannot detect lazy symbol resolution failures during spawn.

## Corresponding source

- [Deck source for v0.1.101](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.101), AGPL-3.0-only. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in appine/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Alpine package inventory](../../app/src/main/assets/runtime/packages.json) records each origin, version, aports repository and commit. Use `python3 tools/sandbox/runtime-sources.py OUT_DIR` to collect matching recipes, patches and upstream source archives with SHA-512 verification. Use `--only ORIGIN` for one package. The package sources are also available from [Alpine aports](https://github.com/alpinelinux/aports) and [Alpine distfiles](https://distfiles.alpinelinux.org/distfiles/v3.22/).
- That inventory applies to 0.1.97 stores. For new installs, inspect apk info -v and the installed database in Appine. Look up the installed versions in [Alpine 3.25 package sources](https://gitlab.alpinelinux.org/alpine/aports/-/tree/3.25-stable) and [distfiles](https://distfiles.alpinelinux.org/distfiles/v3.25/). See [package notices](../../licenses/THIRD_PARTY_NOTICES.md), [Node.js](https://github.com/nodejs/node/tree/v26.x) and [Deck bridge](https://github.com/MeiXu6693/dsh-deck-bridge).

Resetting the private sandbox removes its files. Back up important files before resetting.
