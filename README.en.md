# DSH Deck

[简体中文](README.md) · **English**

Run [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) (DSH) on Android. Open a workspace, install plugins, and run terminal commands on your phone without keeping a computer online.

**[Download the Android APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)** · [User guide](docs/README.en.md) · [FAQ](docs/faq.en.md) · [Development status](docs/dev/development-status.md)

![Deck opens DSH and shows plugins for subagents, the terminal, and Computer Use](docs/readme/deck.gif)

## What can you do with Deck?

- **Use DSH plugins directly.** Manage tools from subagents to the interactive terminal in the DSH plugin browser. [Update the DSH runtime](docs/features.en.md) independently of the app or switch to the preview channel to try new features.
- **Share files into an existing conversation.** Choose Deck in the Android share menu, pick a conversation, and review the text and attachments in your draft before sending.
- **Keep your main screen free.** Android Use connects the official DSH Computer Use tool to Android. Authorize an app and DSH can operate it on a virtual display. You can [take over](docs/modes.en.md) when needed.

## Press a volume key while the terminal keeps working

Start a GitHub sign-in in the interactive terminal and complete the authorization yourself. Press a volume key to darken the screen while the command finishes. Press it again to see `Authentication complete.` in the same terminal.

![A gh auth login session continues as the phone turns sideways to show the volume key, then the screen returns with a successful sign-in](docs/readme/volume.gif)

> The animation illustrates the screen toggle. On supported devices, enable Deck’s accessibility service and [volume key screen off](docs/features.en.md). Some devices use a dim overlay. **Your phone stays unlocked.** Lock it before leaving it unattended.

## Get started

1. **Install the [APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)** on an arm64 Android phone. Stay online and choose stable (`latest`) or preview (`alpha`) on first launch. Deck then downloads the Linux environment and DSH.
2. **[Connect a model provider](docs/models.en.md)** and select a workspace. Share a document without sensitive information and ask, “Which decisions are still open in this document?”
3. **Enable phone control only if you need it.** Chat and the terminal work without it. To operate other apps, read the [privacy notes](docs/disclaimer.en.md), follow the [phone setup guide](docs/setup-guide.en.md), and confirm the target app and permissions.

Back up important files before clearing app data or uninstalling Deck.

## Contribute

[Developer guide](docs/dev/README.en.md) · [Design principles](docs/dev/architecture.md) · [App and site knowledge](core/src/main/resources/knowledge) · [Skills](core/src/main/resources/skills)

DSH Deck is based on [Mika](https://github.com/wangzan101/Mika) and licensed under [AGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) and [third-party notices](licenses/THIRD_PARTY_NOTICES.md).
