# DSH handoff — 2026-11-28 (meixu → Redmi)

All work below ran in `~/workspace/DSH Deck` on branch `integration/harness` with the existing dirty
worktree preserved. No commit, push, publication or device data reset was performed. No credential
value was printed or written to evidence.

## Candidate under test

| Item | Value |
|---|---|
| Installed package | `com.meixu6693.dshdeck.harness` |
| Version | versionCode 53 / 0.1.52 (in-place upgrade, same code) |
| APK SHA-256 | `fb22e1a9a9a3fd9ef409283497deb8d15ee22394a498f0421b9cee7f27fc909c` |
| Test APK SHA-256 | `f779095149bbadbae93c55197b9ded9001eaa9a04f26db9a00570cad2dd13b78` |
| APK signer (SHA-256) | `0bebae9ac5a0d43ae5d842ca9e029e8a4d33196f15d2962c37b153fb4e67a242` |
| Installed signer | identical to the candidate |
| Runtime | signed `0.2.2-rc.5` already installed; profile preserved |
| Device | Redmi 24122RKC7C, Android 17 / SDK 37, arm64-v8a |
| `libabwrap.so` | `74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18` (packaged, untracked) |

Both installed APK digests were read back from `/data/app/.../base.apk` and equal the local builds.
The device app data, preferences, provider configuration and default model were preserved
(`deepseek-v4.1-flash`, OpenCode Go).

## Changes in this pass

- `deck-android-sandbox.mjs`: removed the implicit stock-local fallback (host development must opt
  in with `DECK_ANDROID_SANDBOX_ALLOW_LOCAL=1`); send the trusted `workspaceRoot` together with the
  session id.
- `deck-android-subprocess.mjs`: send the executor's working directory (`process.cwd()`) so the
  model's `workdir` and project-relative script references reach Android. Android still re-resolves
  the persisted session cwd and rejects anything outside it.
- `HarnessBashSandbox.kt`: exact `abwrap 3.0.4` version match; functional probe now proves a
  writable project bind and a denying read-only bind with the real argv shape; 14 s cleanup budget
  before the last-resort supervisor kill; close/start race check; live `status()` exposure.
- `HarnessHost.kt` / `HarnessSdkSessionHost.kt`: expose live host, `deck_phone`, `deck_settings`
  and Bash status without starting a host as a side effect.
- `HarnessSettingCatalog.kt`: `tools.approval` now reads the real `ApprovalStore` and opens a native
  approval page; `tools.bash` opens a live Bash diagnostics page; `tools.plugins` reports live
  `deck_settings` readiness; native destinations carry machine-readable ids.
- `HarnessSettingsMcp.kt`: every native entry returns `{native:{id,setting,group,sensitive,action}}`
  with `native_entry_required`; non-preference writes can no longer fall through to
  `invalid_value`; cancellation is checked immediately before/after approval and before a write.
- `LocalPhoneMcp.kt`: a cancel notification that arrives before `tools/call` registers its job is
  remembered (bounded) so the request fails closed instead of running to the timeout.
- `HarnessProductSettings.kt`: live plugin/Bash/readiness rows; native approval page; Bash
  diagnostics; plugin manager entry backed by `PluginRegistry`; model summary falls back to
  “not configured”; `hasMainModel` uses the real `roles.hasMain`.
- `ChatWithDrawer.kt` / `MainActivity.kt`: project action sheet now opens project-scoped Skills.
- Settings/device tests updated for live plugin status and the new native destinations.

## Verification (actual runs, Redmi)

| Check | Result |
|---|---|
| `HarnessSettingsDeviceTest` (11 tests: catalog, search, redaction, deny, approve, repeat, timeout, cancel, concurrent host/local revisions, native/invalid exits) | **OK (11 tests)** |
| `HarnessShareGrantDeviceTest` (2) | **OK (2 tests)** |
| `HarnessSharedSessionDeviceTest` (5) | **OK (5 tests)** |
| `LanguagePromptDeviceTest` (1) | **OK (1 test)** |
| `HarnessHostDeviceTest` (3) | **2 pass, 1 fail** — `coldScheduleResumesWithProjectSkillAndFreshPhoneMcp` dies when DSH first spawns Bash (see blocker) |
| `HarnessAbwrapProbe` (4 isolation probes, aligned probe build) | **OK (4 tests)**; normal APKs restored and digests re-verified |
| Real OpenCode Go `deepseek-v4.1-flash` turn (`HarnessLiveModelDeviceTest`) | **OK (2 tests)** — `FLASH_OK`; model called `deck_settings.search_settings`/`get_setting` and returned the real channel value |
| `HarnessBashDeviceTest` (6 tests) | **blocked**; first case fails when the host process is killed at the Bash spawn (see blocker) |
| `HarnessProductSettingsUiTest` (1 test) | **blocked by device policy**; every Compose `ComponentActivity` test on this HyperOS build hangs because background activity launch is denied (`ActivityTaskManager ... result code=102`, MIUI “Permission Denied Activity”). Reproduced with the pre-existing `RecoverySectionTest` too. |
| Manual production UI pass | Settings home has search + six entries; `channel` search → “Harness 更新通道” in “更新与诊断”; selecting it opens the group with Advanced expanded and the channel row focused (current `latest`); clearing search returns home; Tools → Advanced shows live `审批策略=ask` and `Bash 后端=unavailable`; approval, Bash diagnostics and plugin pages open from their rows. |

Build: `:app:assembleDebug :app:assembleDebugAndroidTest` succeeded with AGP 8.7.3, Gradle 8.11.1,
JDK 17, `/opt/android-sdk`, `-PharnessInstall` and the repository runtime public DER. The Gradle
user home had to be copied into the workspace because the DSH sandbox denies writes under
`~/.cache`; Kotlin fell back to in-process compilation after daemon temp-file denials, and the
build still reported `BUILD SUCCESSFUL`.

## Release blockers

1. **Confined DSH Bash cannot spawn under PRoot on this device.** At the first `bash` tool call the
   DSH host process (`libproot.so` → `node`) is SIGKILLed by PRoot before the connector reaches
   Android: `kill: send 9 to pid <node>`, then `PhantomProcessRecord ... libproot.so died`. No
   `HarnessBashSandbox` request/probe marker is logged, and host stderr is empty. Setting
   `PROOT_NO_SECCOMP=1` did not change it. `libabwrap`/`libdeckrun` themselves pass the four
   isolation probes, so the failure is in DSH's subprocess spawn path
   (`dsh-subprocess-local` fallback → `spawnSubprocess`), not in the Android runner. This blocks
   the Bash integration gate, the Host cold-schedule case, and therefore both release channels.
2. **Compose device tests are not runnable on this HyperOS build** because app-UID background
   activity starts are denied. The new search/focus flow was verified manually on the production
   activity instead.
3. **Definition-only add/rename/move/remove experiment was not executed.** The catalog is a single
   typed list and the device test asserts stable ids/bindings, but no throwaway definition build was
   produced to observe the page/search/MCP deltas.
4. `libabwrap.so` remains an untracked binary (digest above). A clean checkout does not contain it;
   the build script is manual. This must be vendored or built reproducibly before a release.
5. The candidate keeps versionCode 53; a release build still needs the normal version bump.

## Channel eligibility

- `latest`: **not eligible** — strict Bash gate (and the Host cold-schedule case) not passed.
- `alpha`: **not eligible** — same blocker; no signed release catalog was produced.

No release combination was marked verified. The installed app remains the in-place test candidate.
