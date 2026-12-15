# Developer docs

[简体中文](README.md) | English

For people who want to read or change the code, or add knowledge. For building and opening PRs, read the [contributing guide](../../.github/CONTRIBUTING.md) first. User docs are [one level up](../README.en.md).

Apart from the knowledge format, the developer docs are in Chinese for now.

See the [task scope and acceptance guide](delivery.md) before editing.

## Build and troubleshoot

You need JDK 17, Android SDK 36 with Build Tools 36.0.0, and Python 3.10+. Set `sdk.dir` in `local.properties` or set `ANDROID_HOME`.

```bash
bash tools/appine/fetch.sh
./gradlew :app:assembleDebug
./gradlew :core:test :core:cliTest :app:testDebugUnitTest
```

Use `./gradlew :app:assemblePerf -PdevInstall` to test on a phone alongside the installed release. Build the official APKs with `./gradlew :app:assembleRelease`. When installing the DSH runtime on the phone, Deck downloads the selected DSH release and the Deck Bridge bundle, including Touch and Phone, from npm. Users can install Mnemon from the DSH Plugins page. The release workflow signs the official APK with the existing key. See the [sandbox build guide](../../tools/sandbox/README.md) for preparing the source archive that accompanies the APKs.

For download, startup and connection failures, see [host startup and recovery](../deck-host-recovery.md) and [ADB logs](adb-logs.md) (Chinese).

## Read first

| Doc | What it covers |
| --- | --- |
| [architecture.md](architecture.md) | The overall structure as the code stands, with class names and file paths: main loop, tools, phone control, browser, sandbox, computer access, knowledge and skills |
| [roadmap.md](roadmap.md) | Done, next, known issues and deferred items |

## Writing knowledge and skills

| Doc | What it covers |
| --- | --- |
| [knowledge-format.en.md](knowledge-format.en.md) ([简体中文](knowledge-format.md)) | Format of built-in app knowledge (`APP.md`), website knowledge (`SITE.md`) and skills (`SKILL.md`) |
| [skill-scripts.md](skill-scripts.md) | Where scripts that come with knowledge and skills go, and how they run in the sandbox |

## Topic notes and verification records

| Doc | What it covers |
| --- | --- |
| [account-signin.md](account-signin.md) | Design of signing in to model providers with an account (no key), and what is deliberately left out |
| [persona.md](persona.md) | Named custom instructions (persona): prompt position, storage, per-chat binding and safety boundaries (Chinese) |
| [chatgpt-signin-check.md](chatgpt-signin-check.md) | Walking through "Sign in with ChatGPT" on a computer with the app's own code, before trying it on a phone |
| [remote-device-access-check.md](remote-device-access-check.md) | Verification record for remote wake and unlock |
| [remote-mcp.md](remote-mcp.md) | Remote CLI / MCP design (Chinese); [English deployment guide](../../companions/relay/README.md) |
| [teach-deck.md](teach-deck.md) | How a demonstration becomes a skill draft waiting for review (Chinese) |

## Developer docs elsewhere in the repo

- [`eval/README.md`](../../eval/README.md): on-device evaluation.
- [`tools/sandbox/README.md`](../../tools/sandbox/README.md): rebuilding the sandbox's native programs and bundled runtime.
