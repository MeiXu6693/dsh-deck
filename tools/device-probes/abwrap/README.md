# libabwrap.so — reproducible build

`app/src/main/jniLibs/arm64-v8a/libabwrap.so` is the confinement runner the
Android Bash backend executes outside PRoot. It is an untracked binary, so a
clean checkout does not contain it. This directory rebuilds it byte-for-byte
and verifies the digest.

## Verified artifact

| Item | Value |
|---|---|
| SHA-256 | `74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18` |
| Size | 371752 bytes |
| Upstream | `https://github.com/dukmu/abwrap-android.git` |
| Revision | `2134e0b1ac571db0bb54b7c6a695686c35d43092` |
| NDK | Android NDK r27d, `Pkg.Revision = 27.3.13750724` |
| Target | `arm64-v8a`, `android-26`, `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` |
| Version string | `abwrap 3.0.4` (checked by `HarnessBashSandbox` and the device test) |

The same digest was read back from the installed APK's `lib/arm64/libabwrap.so`
on the Redmi (`24122RKC7C`, Android 17 / SDK 37), so the build recipe and the
device artifact are the same bytes.

## Build

```bash
ANDROID_NDK_HOME=$HOME/.cache/deck/toolchain/android-ndk-r27d \
DECK_ABWRAP_PROBE_DIR=/tmp/deck-abwrap-build \
  tools/device-probes/abwrap/build-arm64.sh --install
```

The script pins the upstream revision and the NDK revision, builds the
`abwrap` target with Ninja, verifies the SHA-256 above, and only then copies
the library to `app/src/main/jniLibs/arm64-v8a/libabwrap.so`. It fails closed
on any digest mismatch. The probe Java source and the `libabwrap_probe.so`
name used by `probe.init.gradle` are unchanged; the verified library is the
same file under the packaged name.

To prove reproducibility from scratch (two independent build directories):

```bash
ANDROID_NDK_HOME=$HOME/.cache/deck/toolchain/android-ndk-r27d \
  tools/device-probes/abwrap/verify-reproducible.sh
```

## Why the prefix maps are required

The NDK's Release configuration keeps DWARF (`-g`), so the absolute checkout
and build directories are embedded in `.debug_info`, `.debug_line` and
`.debug_str`. A plain build in a different directory produces a different
digest even though the machine code is identical:

| Build directory | Extra flags | SHA-256 |
|---|---|---|
| `$HOME/.cache/deck/abwrap-aligned-20261128` (canonical) | none | `74bb0232…` |
| fresh `/tmp` directory | none | `c93cc26a999697a2a7d07f7738a6dcb7f74ab368d6cd215c0927e8e8e8199850` |
| fresh `/tmp` directory | `-ffile-prefix-map=<checkout>=<canonical checkout>` | `71f5bd04f9c6d031651050a4a6ec4f632b1804938726229dbbb57fdd3e719500` |
| fresh `/tmp` directory | source map **and** `-fdebug-prefix-map=<build>=<canonical build>` | `74bb0232…` |

`DW_AT_comp_dir` is the build directory, not the source directory, so both
maps are needed. The build script applies both, which makes the digest
independent of where it runs while still matching the artifact that was
verified on the device.

Environment used for the verified builds: CMake 4.2.3, Ninja 1.13.2, Clang
18.0.4 from NDK r27d, Linux x86-64 host. The toolchain is the input that
mattered; the CMake/Ninja host versions are recorded because a different
compiler driver changes the output.

## Device-side checks that consume the digest

- `HarnessBashSandbox.probe()` requires `abwrap --version` to print exactly
  `abwrap 3.0.4`.
- `HarnessBashDeviceTest.prepare()` compares
  `libabwrap.so` against the `expectedAbwrapDigest` instrumentation argument
  and re-runs `--version` when the test is started with those arguments.
- `tools/device-probes/run-harness-device-tests.sh` verifies the installed
  native library digest beside the installed APK when
  `DECK_REQUIRE_DSH_SHELL=true`.
