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

1. An existing Debian environment from 0.1.105 can be reused. Older distributions require a clean installation. Back up important files before uninstalling. Uninstalling erases app-private data.
2. After channel selection, probe the pinned upstream URL and its HTTPS mirrors in parallel, then fetch the pinned Debian 13 ARM64 rootfs from debuerreotype and Node 26 from nodejs.org. The [SWR mirror in cn-north-4](https://docker.aityp.com/image/docker.io/debian%3Atrixie-20261123?platform=linux%2Farm64) serves the [official Debian 13.8 arm64 tar](https://github.com/debuerreotype/docker-debian-artifacts/tree/657d5664bd8e7d6833fa48225b8110774cc17666/trixie/oci) with different gzip compression. The [毫秒镜像 (1ms)](https://1ms.run/) registry uses anonymous pull access to the exact same library/debian layer by digest. Time the redirected data transfer, including authorization. CDN routing depends on the client network. Verify both lengths and SHA-256 digests before use. Validate the Node archive against the signed upstream SHASUMS256.txt before changing the recipe. When updating a snapshot, compare both decompressed streams byte for byte and check the tar SHA-256 against the upstream image config diff_id. Keep separate compressed hashes and partial files. The previous digest identifies installed 0.1.105 stores only. Change the generation for incompatible environments.
3. The bundled init script runs in a temporary Appine store and exposes the fixed `plan`, `fetch` and `finish` phases. The bootstrap CA bundle contains Android public system roots. APT pairs each Debian mirror with its security archive; probe both index endpoints before ordering the fallback list. The plan phase runs the signed `apt-get update` and `--print-uris` with the same install arguments, and the host accepts only relative `debian/pool/...` or `debian-security/pool/...` package paths. A real arm64/all package from that plan is then probed across the mirrors with Range reads bounded to 512 KiB per source, 2 MiB in total and a 5 s wall clock; responses must have a valid status, range, length and Debian `!<arch>` header, and redirects or HTML are rejected. Promising mirrors rank by measured payload rate.
4. Fetch runs only `apt-get --download-only` under a guest-side one-second monitor of the current plan's archive and partial sizes. After a ten-second warm-up, two consecutive non-overlapping ten-second windows below 128 KiB/s request a bounded mirror switch (at most three, each candidate at most once); healthy windows clear the slow count and 30 s without progress is stalled. Complete archives stay in `/var/cache/apt/archives` for APT to verify and reuse; partial files are never spliced across mirrors, and the guest waits for its own download child to exit before returning. Exit 75 is a retryable download failure with reason `slow`, `stalled` or `network`; exit 65 is a distinct configuration, signature, integrity, disk or install failure. Only after download completion does `finish` run the offline install, Node version/ABI/architecture/glibc checks, required tools, Python modules and bubblewrap isolation probe before activation.
5. Progress travels as one ASCII `DECK_APT_PROGRESS` event per line with stage, plan bytes, package counts and window rate, plus `DECK_APT_RETRY` and `DECK_APT_FAIL` events. Unknown total is `-1` so the UI never invents a percentage; host ignores unknown and malformed lines and requires exact completion milestones. APT still uses HTTPS and the Debian archive keyring and never enables npm lifecycle scripts.
4. Install npm, DSH, the Deck plugin group, Koffi and pnpm after channel selection. Keep npm lifecycle scripts disabled. Load the upstream Linux arm64 Koffi binary before activating the selection. Never rebuild native dependencies automatically. Check actual terminal spawn, resize, output and exit status through DSH.
5. Test interrupted downloads, low disk, retry, Web startup, workspace boundaries and restart without reinstall. A failed channel update must preserve the active selection.

## Corresponding source

- [Deck source for v0.1.106](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.106), AGPL-3.0-only. Earlier releases and third-party components retain their original terms.
- [Appine upstream source, Cargo lock and build scripts](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a), AGPL-3.0-or-later. The public JNI binding is in appine/src/main/java/io/github/mthli/appine. No local changes to Appine native code.
- [Debian sources](https://sources.debian.org/) and the guest's `dpkg-query -W` output identify installed releases. Each package's copyright file is under `/usr/share/doc/`.
- [Node.js source](https://github.com/nodejs/node/tree/v26.15.0) and [upstream download checksums](https://nodejs.org/dist/v26.15.0/SHASUMS256.txt).
