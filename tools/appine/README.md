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

1. Start with a clean installation. Deck 0.1.104 does not import previous distributions. Back up important files before uninstalling. Uninstalling erases app-private data.
2. After channel selection, probe the pinned upstream URL and its HTTPS mirrors in parallel, then fetch the pinned Debian 13 ARM64 rootfs from debuerreotype and Node 26 from nodejs.org. Verify both lengths and SHA-256 digests before use. Validate the Node archive against the signed upstream SHASUMS256.txt before changing the recipe. Use a new generation when changing runtime inputs.
3. The bundled init script runs in a temporary Appine store. The bootstrap CA bundle contains Android public system roots. APT pairs each Debian mirror with its security archive. Probe both before ranking. Exit 75 retries the download on the next mirror before offline installation. APT uses HTTPS and the Debian archive keyring. Exit 65 signals an APT or CA setup failure. Reject any missing required tool or incorrect Node version, ABI, architecture or glibc. Run the bubblewrap isolation probe before activation.
4. Install npm, DSH, the Deck plugin group, Koffi and pnpm after channel selection. Keep npm lifecycle scripts disabled. Load the upstream Linux arm64 Koffi binary before activating the selection. Never rebuild native dependencies automatically. Check actual terminal spawn, resize, output and exit status through DSH.
5. Test interrupted downloads, low disk, retry, Web startup, workspace boundaries and restart without reinstall. A failed channel update must preserve the active selection.

## Corresponding source

- [Deck source for v0.1.104](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.104), AGPL-3.0-only. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in appine/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Debian sources](https://sources.debian.org/) and the guest's `dpkg-query -W` output identify installed releases. Each package's copyright file is under `/usr/share/doc/`.
- [Node.js source](https://github.com/nodejs/node/tree/v26.15.0) and [upstream download checksums](https://nodejs.org/dist/v26.15.0/SHASUMS256.txt).
