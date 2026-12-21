# DSH Deck

Run [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) on an arm64 Android phone. Deck opens DSH’s Web interface and connects it to Android files, sharing and optional app control.

[Download an APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) · [简体中文](docs/readme/README.zh-CN.md) · [User guide](docs/README.en.md) · [Development Status](docs/dev/development-status.md)

## Get started

1. Install the arm64 APK. Open Deck with a network connection and choose the stable `latest` channel or the preview `alpha` channel. Deck downloads the Linux environment and DSH after you choose.
2. In DSH, configure a model provider and open a workspace. Share a file from Android or start a conversation there. Check the destination and any sensitive data before sending.
3. For actions in other apps, follow the [phone setup guide](docs/setup-guide.en.md). Grant the required permissions and confirm the target app. If an action has an uncertain result, inspect the screen before continuing.

DSH manages its own conversations and plugins. Back up important files before clearing storage or uninstalling. Read the [privacy notes](docs/disclaimer.en.md) before granting access.

## Contribute

Start with the [developer guide](docs/dev/README.en.md) and [design principles](docs/dev/architecture.md). The repository contains [app and site knowledge](core/src/main/resources/knowledge) and [skills](core/src/main/resources/skills). Available model integrations depend on the installed DSH version and configuration.

DSH Deck is based on [Mika](https://github.com/wangzan101/Mika) and licensed under [AGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) and [third-party notices](licenses/THIRD_PARTY_NOTICES.md).
