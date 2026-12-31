# Developer docs

[简体中文](README.md) | English

Start with the [design principles](architecture.md), [Development Status](development-status.md) and [delivery requirements](delivery.md). Most design notes are in Chinese. See [Contributing](../../.github/CONTRIBUTING.md) for changes and reviews.

The user runs all non-performance tests and decides acceptance. For testing, DSH installs the authorized development package and supplies the [manual checklist](user-acceptance.md). The commands below are for the user.

## Build and check

Before upgrading DSH, Janux or another feature component, use the [upstream maintenance guide](upstreams.md) to identify the baseline and compare the affected sources.

Run `bash tools/maintenance/verify.sh` from the repository root. See [CI](../../.github/workflows/ci.yml) for the environment, the [script](../../tools/maintenance/verify.sh) for targets and defaults, and [Janux](../../tools/janux/README.md) for native inputs. To check a local plugin bundle in an isolated Web profile, pass its archive path via `DECK_LOCAL_BUNDLE` to the host target.

## Find a feature

Users [connect a provider in DSH Web](../models.en.md) and select an available model in the conversation. Deck manages the local runtime, device connections, Android permissions and windows. The connected DSH instance supplies model options, plugin controls and conversation approvals.

| Feature | References |
| --- | --- |
| Phone control | [Android Use and the bundle](android-use-compatibility.md), [app access](app-access.md) |
| Runtime location | [Remote DSH](remote-connection.md), [host and page recovery](webshell-host-lifecycle.md) |
| Interface | [Touch navigation](deck-touch.md), [foldables](foldables.md), [window insets](webshell-insets.md) |
| Acceptance and delivery | [device acceptance](user-acceptance.md), [releases](release.md) |
