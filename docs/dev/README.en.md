# Developer docs

[简体中文](README.md) | English

Start with the [design principles](architecture.md), [Development Status](development-status.md) and [delivery requirements](delivery.md). Most design notes are in Chinese. See [Contributing](../../.github/CONTRIBUTING.md) for changes and reviews.

The user runs all non-performance tests and decides acceptance. For testing, DSH installs the authorized development package and supplies the [manual checklist](user-acceptance.md). The commands below are for the user.

## Build and check

Run `bash tools/maintenance/verify.sh` from the repository root. See [CI](../../.github/workflows/ci.yml) for the environment, the [script](../../tools/maintenance/verify.sh) for targets and defaults, and [Appine](../../tools/appine/README.md) for native inputs. To check a local plugin bundle in an isolated Web profile, pass its archive path via `DECK_LOCAL_BUNDLE` to the host target.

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
