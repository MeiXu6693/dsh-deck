# Developer docs

[简体中文](README.md) | English

Start with the [design principles](architecture.md), [Development Status](development-status.md) and [delivery requirements](delivery.md). Most design notes are in Chinese. See [Contributing](../../.github/CONTRIBUTING.md) for changes and reviews.

The user runs all non-performance tests and decides acceptance. For testing, DSH installs the authorized development package and supplies the [manual checklist](user-acceptance.md). The commands below are for the user.

## Build and check

Run `bash tools/maintenance/verify.sh` from the project root on Linux. The [script](../../tools/maintenance/verify.sh) is shared with [CI](../../.github/workflows/ci.yml). It accepts individual targets such as `docs`, `host`, `jvm`, `cli`, `relay` and `app`. Use JDK 17, Android SDK 36, Python 3.11+, Node 26 and the [relay's Go version](../../companions/relay/go.mod).

The app target builds and audits a separate development APK and compiles instrumentation tests. It leaves connected devices untouched. See [Appine inputs](../../tools/appine/README.md) for the verified native library. The host target uses a disposable DSH Web profile with a test phone endpoint. To check unreleased plugins as well, build a local tarball from the three sibling plugin checkouts and pass `DECK_LOCAL_BUNDLE` as shown in the [Chinese guide](README.md).

## Writing knowledge and skills

| Doc | What it covers |
| --- | --- |
| [knowledge-format.en.md](knowledge-format.en.md) ([简体中文](knowledge-format.md)) | Format of built-in app knowledge (`APP.md`), website knowledge (`SITE.md`) and skills (`SKILL.md`) |
| [skill-scripts.md](skill-scripts.md) | Where scripts that come with knowledge and skills go, and how they run in the sandbox |

## Topic notes and verification records

The following notes cover native tasks, the SDK and separate services. UI paths and device observations apply to their respective modules and versions. See [Development Status](development-status.md) for the scope of DSH Web.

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
