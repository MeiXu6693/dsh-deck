# Janux runtime inputs

Deck uses Janux on arm64 for every build. The standard development package uses its own `.dev` application ID and a separate private store. The [runtime manifest](runtime.json) pins the bootstrap inputs and the npm lock digest. When changing the install baseline, run `python3 tools/janux/lock.py --write` at the repository root and review the lock and digest together. The release baseline uses published stable Deck packages.

## Build and verify

From the repository root with the [Android prerequisites](../../docs/dev/README.en.md) installed, run

```sh
python3 tools/janux/prepare_runtime.py
./gradlew -PdevInstall -PunsignedDevBuild :app:assembleStandardDebug :app:assembleGeckoDebug
for engine in standard gecko; do
    python3 tools/janux/verify-apk.py --engine "$engine" app/build/outputs/apk/"$engine"/debug/*.apk
done
```

Use JDK 17, SDK Platform 37.2 and Build Tools 36.0.0. Both APKs use the same arm64 Janux inputs. Only the Gecko flavor adds Mozilla's arm64 libraries and `omni.ja`. Verify their hashes against the pinned AAR before updating [the engine manifest](gecko-arm64.sha256).

Preparation verifies the release APK and the extracted executable against [runtime.json](runtime.json). It stages only `libjanux.so` in `artifacts/janux/`. Set `DECK_JANUX_INPUTS` to an offline directory containing that library to avoid network access. Use `--check` to verify inputs without modifying them. For the separate lab package, pass `-PjanuxLab=artifacts/janux/libjanux.so` to a versioned unsigned development perf build and use `sign-dev.sh --janux`. See [development signing](../../docs/dev/release.md).

The [engine source](https://github.com/Era-Nova/oronix/tree/3d300c51b19eaae5e7b8c0e9148001d78add10c5/janux) matches Oronix 0.7.1. The selected ABI, library and bootstrap assets are checked at packaging. Release builds and regular development builds use the same checks. WebView inspection is available in debug builds and the versioned Dev perf package. The lab perf package and release keep it disabled.

Janux 0.7.1 uses the caller’s UID and environment by default. [JanuxRuntime](../../janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/JanuxRuntime.kt) passes `--fake-root` for the existing virtual root account and supplies only the guest environment. A failed change of working directory still aborts the command. Check the [Oronix build rules](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/Makefile) and [embedded execution policy](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/app/jni/janux/oronix_exec_policy.c) along with the engine.

## Engine upgrades

Update the Oronix release, source commit and arm64 executable pins in [runtime.json](runtime.json) together. After checking store compatibility, retain the outgoing executable's SHA-256 in `previousStoreWriters` alongside earlier compatible writers. Update the source links here and in the [third-party notices](../../licenses/THIRD_PARTY_NOTICES.md). The app reads the release information and compatible writers from this recipe at build time.

An engine-only upgrade keeps the installed Alpine/Nix image, installation receipt and generation unchanged. Check that the existing DSH home, workspace and locally installed tools survive an in-place upgrade. Historical digests identify completed stores only. Packaging and new installations require the current executable. An unknown writer blocks reuse and replacement of the existing store.

## Provisioning

The first local setup downloads Alpine 3.21 and installs signed packages. The [closure manifest](../../app/src/janux/assets/janux/closure.json) contains the original signed Nix metadata plus the SHA-256 of each compressed archive. Android ranks mirrors once when a batch needs network access and downloads up to two distinct archives at a time. It tries the other routes, including cache.nixos.org, if a path is missing or fails verification. Downloads use the shared proxy, progress and resume logic.

One writer streams each archive to a temporary file and checks its length and SHA-256 before publishing it. Nix checks signatures and unpacked contents before activation. Alpine and Nix downloads remain available for retry through the final runtime checks. Deck clears the cache after it records a successful installation. No Nix archives or npm packages go into the APK.

### Nix configuration

Deck excludes `NIX_*` variables from the initial guest environment. Deck follows [Oronix](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/app/java/today/honkai/oronix/core/MirrorLogic.java#L576-L607) and keeps [Nix settings](../../janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/JanuxNixConfig.kt) in `/etc/nix/nix.conf` inside Linux. Bootstrap uses only the verified local cache. Once the tools pass their checks, Deck enables nix-command and flakes, adds TUNA and USTC alongside the official binary cache, and sets download timeouts and retries. Signature checks remain enabled. The registry, flake inputs and nixpkgs index sources stay unchanged.

Put local overrides in `/etc/nix/nix.local.conf`. Deck's default configuration includes this optional file last. On the first launch of an existing store, Deck upgrades only its original, unmodified 0644 configuration. A missing, linked or customized system file stays as the user left it. Users managing their own system file control which files it includes.

Update the Nix roots in JanuxBootstrap and the closure together. Resolve every referenced path, retain each signed narinfo verbatim, check its FileHash and FileSize, sort by store path and refresh the closure digest. Keep Node, ABI and npm metadata in sync with [runtime.json](runtime.json) and [the npm lock](../harness/package-lock.json).

## Bubblewrap

The checked-in arm64 bootstrap executable is built from [Bubblewrap 0.13.1](https://github.com/containers/bubblewrap/tree/362936aea0d5c6e70f7af75d2d44b5a914cb4ba2) with [Deck's Android device changes](android-devices.patch). Export the exact commit using `git archive --format=tar --prefix=src/ 362936aea0d5c6e70f7af75d2d44b5a914cb4ba2 | gzip -n > bwrap-0131.tar.gz`. Put the archive alongside the signed Alpine 3.21 aarch64 packages listed in [build-bwrap.sh](build-bwrap.sh). Verify the packages with Alpine's keys. Run `bash tools/janux/build-bwrap.sh "$INPUTS" "$OUTPUT"` with Ubuntu’s aarch64-linux-gnu GCC 15.2.0-16ubuntu1cross1 and binutils 2.46-3ubuntu2. Compare the output with the pinned digest before replacing the executable. See [third-party notices](../../licenses/THIRD_PARTY_NOTICES.md).

During bootstrap Deck creates the guest `/dev/shm` mountpoint before the first recursive read-only bind. The Android patch mounts a private tmpfs there on each invocation.

On first use of a compatible existing store, [Janux](../../janux/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/JanuxDefaults.kt) replaces the previous Bubblewrap 0.12.0 executable shipped by Deck only if its path, mode, size and SHA-256 match. It checks the APK asset and rechecks the original before an atomic rename. Missing files, links and custom binaries are left alone. The store generation and user files stay in place.
