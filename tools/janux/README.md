# Janux runtime inputs

Deck uses Janux on arm64 for every build. The standard development package uses its own `.dev` application ID and a separate private store. The [runtime manifest](runtime.json) pins the bootstrap inputs and the npm lock digest. When changing the install baseline, run `python3 tools/janux/lock.py --write` at the repository root and review the lock and digest together. The release baseline uses published stable Deck packages.

## Build and verify

From the repository root with the [Android prerequisites](../../docs/dev/README.en.md) installed, run

```sh
python3 tools/janux/prepare_runtime.py
./gradlew -PdevInstall -PunsignedDevBuild :app:assembleDebug
python3 tools/janux/verify-apk.py app/build/outputs/apk/debug/app-debug-unsigned.apk
```

Preparation verifies the release APK and the extracted executable against [runtime.json](runtime.json). It stages only `libjanux.so` in `artifacts/janux/`. Set `DECK_JANUX_INPUTS` to an offline directory containing that library to avoid network access. Use `--check` to verify inputs without modifying them. For the separate lab package, pass `-PjanuxLab=artifacts/janux/libjanux.so` to a versioned unsigned development perf build and use `sign-dev.sh --janux`. See [development signing](../../docs/dev/release.md).

The [engine source](https://github.com/Era-Nova/oronix/tree/37aebb101d30d3eb3bad75fc04be830e75681bae/janux) matches Oronix 0.5.10. The selected ABI, library and bootstrap assets are checked at packaging. Release builds and regular development builds use the same checks. WebView inspection is available in debug builds and the versioned Dev perf package. The lab perf package and release keep it disabled.

## Provisioning

The first local setup downloads Alpine 3.21 and installs signed packages. The [closure manifest](../../app/src/janux/assets/janux/closure.json) contains the original signed Nix metadata plus the SHA-256 of each compressed archive. Android ranks the Nix binary cache mirrors once per download batch. It tries the other routes, including cache.nixos.org, if a path is missing or fails verification. Downloads use the shared proxy, progress and resume logic. Nix checks signatures and unpacked contents before activation. A failed download retains completed parts for retry. No Nix archives or npm packages go into the APK.

For subsequent Nix commands, Janux adds the TUNA and USTC binary caches through `NIX_CONFIG`. Nix retains the upstream cache, signature checks, registry and flake inputs. This does not replace nixpkgs index downloads.

Update the Nix roots in JanuxBootstrap and the closure together. Resolve every referenced path, retain each signed narinfo verbatim, check its FileHash and FileSize, sort by store path and refresh the closure digest. Keep Node, ABI and npm metadata in sync with [runtime.json](runtime.json) and [the npm lock](../harness/package-lock.json).

## Bubblewrap

The checked-in arm64 bootstrap executable is built from [Bubblewrap 0.12.0](https://github.com/containers/bubblewrap/tree/2a76602a8c71f36c1527cf9fc3417d9149822e0c) with [Deck's Android device changes](android-devices.patch). Export the exact commit using `git archive --format=tar --prefix=src/ 2a76602a8c71f36c1527cf9fc3417d9149822e0c | gzip -n > bwrap-0120.tar.gz`. Put the archive alongside the signed Alpine 3.21 aarch64 packages listed in [build-bwrap.sh](build-bwrap.sh). Verify the packages with Alpine's keys. Run `bash tools/janux/build-bwrap.sh "$INPUTS" "$OUTPUT"` with aarch64-linux-gnu GCC 15.2.0 and binutils 2.46. Compare the output with the pinned digest before replacing the executable. See [third-party notices](../../licenses/THIRD_PARTY_NOTICES.md).
