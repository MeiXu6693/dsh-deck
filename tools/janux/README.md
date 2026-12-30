# Janux runtime inputs

Deck builds one arm64 engine per APK. The default for debug, perf, logs and release is Janux. Normal development builds retain the `.dev` ID and release builds retain the standard ID. The device keeps each engine's data in its own store. Switching from Appine requires first-time setup. Existing Appine workspaces and DSH home remain in the Appine store. Fresh installs can only use Janux. A valid Appine store and receipt in the same app enable a switch in the local location picker and before initial setup. The first switch back downloads the pinned Appine JNI library to private storage. The default APK still ships only Janux. A separate [Appine build](../appine/README.md) remains available for development.

## Build and verify

From the repository root with the [Android prerequisites](../../docs/dev/README.en.md) installed, run

```sh
python3 tools/janux/prepare_runtime.py
./gradlew -PdevInstall -PunsignedDevBuild :app:assembleDebug
python3 tools/appine/verify-apk.py app/build/outputs/apk/debug/app-debug-unsigned.apk
```

Preparation verifies the release APK and the extracted executable against [runtime.json](runtime.json). It stages only `libjanux.so` in `artifacts/janux/`. Set `DECK_JANUX_INPUTS` to an offline directory containing that library to avoid network access. Use `--check` to verify inputs without modifying them. For the separate lab package, pass `-PjanuxLab=artifacts/janux/libjanux.so` to a versioned unsigned development perf build and use `sign-dev.sh --janux`. See [development signing](../../docs/dev/release.md).

The [engine source](https://github.com/Era-Nova/oronix/tree/1d89abd96c4bd931348b448226e7b8740b982e3c/janux) matches Oronix 0.7.0. The selected ABI, library and bootstrap assets are checked at packaging. Release builds and regular development builds use the same checks. WebView inspection requires a debug build. Signed perf and release builds keep it disabled, including the lab package.

## Engine upgrades

Update the Oronix release, source commit and arm64 executable pins in [runtime.json](runtime.json) together. After checking store compatibility, retain the outgoing executable's SHA-256 in `previousStoreWriters` alongside earlier compatible writers. Update the source links here and in the [third-party notices](../../licenses/THIRD_PARTY_NOTICES.md). The app reads the release information and compatible writers from this recipe at build time.

An engine-only upgrade keeps the installed Alpine/Nix image, installation receipt and generation unchanged. Check that the existing DSH home, workspace and locally installed tools survive an in-place upgrade. Historical digests identify completed stores only. Packaging and new installations require the current executable. An unknown writer blocks reuse and replacement of the existing store.

## Provisioning

The first local setup downloads Alpine 3.21 and installs signed packages. The [closure manifest](../../app/src/janux/assets/janux/closure.json) contains the original signed Nix metadata plus the SHA-256 of each compressed archive. Android ranks mirrors once when a batch needs network access and downloads up to two distinct archives at a time. It tries the other routes, including cache.nixos.org, if a path is missing or fails verification. Downloads use the shared proxy, progress and resume logic.

One writer streams each archive to a temporary file and checks its length and SHA-256 before publishing it. Nix checks signatures and unpacked contents before activation. Alpine and Nix downloads remain available for retry through the final runtime checks. Deck clears the cache after it records a successful installation. No Nix archives or npm packages go into the APK.

### Nix configuration

Janux filters inherited `NIX_*` variables at startup. Deck follows [Oronix](https://github.com/Era-Nova/oronix/blob/1d89abd96c4bd931348b448226e7b8740b982e3c/app/java/today/honkai/oronix/core/MirrorLogic.java#L576-L607) and keeps [Nix settings](../../appine/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/JanuxNixConfig.kt) in `/etc/nix/nix.conf` inside Linux. Bootstrap uses only the verified local cache. Once the tools pass their checks, Deck enables nix-command and flakes, adds TUNA and USTC alongside the official binary cache, and sets download timeouts and retries. Signature checks remain enabled. The registry, flake inputs and nixpkgs index sources stay unchanged.

Put local overrides in `/etc/nix/nix.local.conf`. Deck's default configuration includes this optional file last. On the first launch of an existing store, Deck upgrades only its original, unmodified 0644 configuration. A missing, linked or customized system file stays as the user left it. Users managing their own system file control which files it includes.

Update the Nix roots in JanuxBootstrap and the closure together. Resolve every referenced path, retain each signed narinfo verbatim, check its FileHash and FileSize, sort by store path and refresh the closure digest. Keep Node, ABI and npm metadata in sync with the [shared recipe](../appine/README.md).

## Bubblewrap

The checked-in arm64 bootstrap executable is built from [Bubblewrap 0.12.0](https://github.com/containers/bubblewrap/tree/2a76602a8c71f36c1527cf9fc3417d9149822e0c) with [Deck's Android device changes](android-devices.patch). Export the exact commit using `git archive --format=tar --prefix=src/ 2a76602a8c71f36c1527cf9fc3417d9149822e0c | gzip -n > bwrap-0120.tar.gz`. Put the archive alongside the signed Alpine 3.21 aarch64 packages listed in [build-bwrap.sh](build-bwrap.sh). Verify the packages with Alpine's keys. Run `bash tools/janux/build-bwrap.sh "$INPUTS" "$OUTPUT"` with aarch64-linux-gnu GCC 15.2.0 and binutils 2.46. Compare the output with the pinned digest before replacing the executable. See [third-party notices](../../licenses/THIRD_PARTY_NOTICES.md).
