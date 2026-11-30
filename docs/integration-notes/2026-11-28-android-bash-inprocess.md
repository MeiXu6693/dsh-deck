# DSH Bash on Redmi — in-process Android transport (2026-11-28)

This note replaces the blocked `dsh-subprocess-local` spawn path described in
`2026-11-28-dsh-handoff.md`. It is a work-in-progress record until the device
runs below are pasted in; nothing here is a release approval by itself.

## Failure being removed

The real DSH session runs inside PRoot on the phone. The confined Bash
executor (`deck-android-bash.mjs`, a `SandboxBashExecutor`) delegated to
`executeArgv`, which calls `ctx.subprocess.spawn` with the connector argv
`[process.execPath, deck-android-subprocess.mjs, request]`. At the first Bash
call PRoot terminated the DSH tracee (`libproot.so` → `node`), the Android
side never received a request, and stderr was empty. `PROOT_NO_SECCOMP=1` did
not change it. The abwrap/deckrun isolation probes themselves passed.

## Replacement

`DeckAndroidBashExecutor.execute(spec)` no longer spawns anything:

1. Refuse `danger-full-access` and any non-confined policy (unchanged).
2. Arm the same `deadline(spec.signal, spec.timeoutMs, "BASH_TIMEOUT")`
   classification the local executor uses.
3. Call `this.confine(spec.command, policy, signal)`. The
   `deck-android-sandbox` provider validates `bash -c` and returns the JSON
   request plus the socket path in a `deck` field (the spawn-shaped `argv` is
   still populated for the seam contract).
4. `buildRequest` adds the executor's cwd and only the trusted `DSH_*` facts
   (`spec.dshEnv` + `spec.env`, `^DSH_[A-Z0-9_]{1,80}$`, ≤4096 bytes, ≤32
   entries). Credentials and ambient variables never pass. The 512 KiB
   request bound is enforced before connecting.
5. `DeckSandboxChannel` connects to `/opt/deck-config/sandbox.sock` in the DSH
   process and speaks the existing protocol: one JSON header line, then `I`/`C`
   inward and `R`/`O`/`D`/`X`/`F` outward.
6. The returned handle implements the `ShellProcess` shape the bash tool and
   the job registry consume: `status`, `exitCode`, `signal`, `observed.*`
   (non-consuming `readFrom(byte)`), `readOutput()` (consuming, stdout then one
   `[stderr]` section), `done` (never rejects), `kill()`, and `result()` with
   `timedOut`/`aborted`/`timeoutMs`/bounded `stdout`/`stderr` and
   `sandbox {mode, denied, enforcement}`.

`kill()` and caller cancellation close the socket; Android's stdin pump sees
EOF and runs the same `stop(process)` path (SIGTERM, then the 14 s
last-resort budget), so the command tree is still reaped outside PRoot. An `F`
frame, socket error, or early close becomes `SandboxUnavailableError` after the
`abwrap: ` / `deckrun: ` runner-failure rule, never a silent local run.

## Semantics preserved

- abwrap + libre deckrun still execute outside PRoot; the DSH host only
  forwards bytes.
- read-only / workspace-write come from the resolved DSH policy and are
  re-validated by Android against the persisted session cwd.
- Credential environment: only `DSH_*` entries reach Android.
- Network off, timeout kill, cancellation cleanup, and fail-closed behavior
  are unchanged on the Android side.
- The request's `cwd` now comes from the executor instead of the connector's
  `process.cwd()`, which is the same value the connector forwarded but without
  a child process.

## Files

- `app/src/main/assets/harness/deck-android-bash.mjs` (rewritten executor)
- `app/src/main/assets/harness/deck-android-subprocess.mjs` (channel + CLI)
- `app/src/main/assets/harness/deck-android-sandbox.mjs` (`deck` transport)
- `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessBashSandbox.kt` (doc only)
- `app/src/androidTest/java/com/meixu6693/dshdeck/harness/HarnessBashDeviceTest.kt` (env comment only)

## Host-side protocol tests (no device)

`/tmp/deck-proot/channel-test.mjs`: 15/15 passed (byte-split frames and oversized-frame rejection included).
`/tmp/deck-proot/executor-test.mjs`: 29/29 passed.

Covered: header round trip, cwd/`DSH_*` filtering, env credential rejection,
stdout/stderr ordering across split frames, stdin before/after ready, `F`
fail-closed, socket failure, timeout, caller abort, `kill`, denial
classification, incremental `readOutput`, non-consuming `observed`,
`danger-full-access` refusal, missing policy, preparation timeout, and the
`ctx.subprocess.spawn` never being called.

## libabwrap reproducibility

`app/src/main/jniLibs/arm64-v8a/libabwrap.so` was not reproducible from a
clean checkout because NDK Release keeps DWARF and the absolute source and
build directories are embedded in `.debug_info`/`.debug_line`/`.debug_str`.
Measured:

| Build directory | Extra flags | SHA-256 |
|---|---|---|
| canonical `~/.cache/deck/abwrap-aligned-20261128` | none | `74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18` |
| fresh `/tmp` | none | `c93cc26a999697a2a7d07f7738a6dcb7f74ab368d6cd215c0927e8e8e8199850` |
| fresh `/tmp` | source `-ffile-prefix-map` only | `71f5bd04f9c6d031651050a4a6ec4f632b1804938726229dbbb57fdd3e719500` |
| fresh `/tmp` | source map + `-fdebug-prefix-map` for the build dir | `74bb0232…` |

`DW_AT_comp_dir` is the build directory, so both maps are required.
`tools/device-probes/abwrap/build-arm64.sh` now applies both maps, pins the
upstream revision `2134e0b1ac571db0bb54b7c6a695686c35d43092` and NDK
`27.3.13750724`, verifies the digest, and only copies into `jniLibs` with
`--install`. `verify-reproducible.sh` builds twice in separate temporary
directories and requires both to equal `74bb…`.

## Device-test design

- `HarnessBashDeviceTest` (6 deterministic cases) runs a scripted model
  against the real SDK host, real bash tool, real abwrap/deckrun. The timeout
  case now writes `timeout-started.txt` before `sleep 12` with a 4000 ms
  deadline, so a first-call capability probe cannot make the cleanup assertion
  pass vacuously.
- `HarnessBashDeviceTest#liveOpenCodeGoSessionRunsConfinedBash` is gated by
  `-e liveModel true`. It opens a real `HarnessSdkSessionHost` session with the
  app's configured OpenCode Go `deepseek-v4.1-flash` provider and asks the model
  to run four confined commands: read a project Skill reference through a
  relative path, write and read a workspace file, read a symlink that escapes
  the project, and count credential-shaped environment variables. It asserts
  the markers in the model's answer and the file on disk.
- `HarnessHostDeviceTest` cold schedule resumes the project session and must
  exercise the same bash tool (`-e requireDshShell true`).

Device evidence is collected by the host script `/tmp/deck-bash-verify/run.sh`:
it verifies the installed, candidate app and test APK signer with `apksigner`,
installs with `install -r`, reads back the installed digest, records the
preserved provider/channel/runtime selection, runs the suites under
`/tmp/deck-device.lock`, and captures logcat key lines plus leftover runner
processes.

## Device runs

_To be completed after the shared worktree builds again. Current blocker is
unrelated to this work: `HarnessSettingsMcp.kt` / `HarnessPluginCatalog.kt` /
`HarnessProviderCatalog.kt` are mid-edit by another agent._

