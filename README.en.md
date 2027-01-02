# DSH Deck

[简体中文](README.md) · **English**

**Let AI use Android apps on a virtual display while you keep your main screen free. Take over right in the preview.**

Deck runs [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) in a **Linux sandbox** on your Android phone. You can run scripts in your workspace without a computer, root access, or permission to control your phone. Grant access to phone folders and apps separately when you need them.

**[Download the Android APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)** · [Get started](#get-started) · [User guide](docs/README.en.md) · [FAQ](docs/faq.en.md)

## Take control in a floating window, then hand it back

Keep replying to messages while the agent looks up directions in a map app on the virtual display. Two places have the same name. You know which one you want.

1. Expand the floating window. **Your first tap inside the preview takes control** and pauses the agent. It won’t select a place.
2. Scroll and pick the right destination in the preview, then hand control back. The agent can continue from the current screen.
3. For sign-ins or verification, [take over on the main screen](docs/modes.en.md) from a notification or the conversation. Hand it back when you’re done.

[Connect the phone helper and authorize the app](docs/setup-guide.en.md) to use the virtual display. Some apps restrict secondary displays or screenshots. Messages sent and orders placed on the virtual display are real.

## Run scripts on your phone and connect just the folder you need

Deck keeps Linux and your workspace in private app storage. The agent can run Python, build spreadsheets, and process images there. Your downloads and photo library stay outside the sandbox by default.

Suppose you get new registration lists every week. Save them in a Registrations folder inside Downloads. Connect the phone helper and grant read access to just that folder in [Phone folders](docs/features.en.md#phone-folders). Other folders in Downloads stay outside the sandbox.

> Combine the CSV files in this folder, sort by registration date, flag duplicates, and save the summary in my workspace.

Next week, drop the new files into the same folder and ask for a fresh summary. The sandbox sees the same files as your phone. Back up important files before enabling writes. **Edits and deletions affect the originals.** Folder access includes subfolders and applies to all conversations in this installation.

> **Sandbox boundaries**
>
> The optional Android terminal runs outside the sandbox. You can leave it off for everyday file tasks. Scripts run locally, but your model provider may receive file contents, tool output, or screenshots. Read the [privacy notes](docs/disclaimer.en.md) before sharing sensitive data.

## Let a task run with the screen dark

On supported phones, press a volume key to darken the screen during a long task. Press it again to check progress. Enable Deck’s accessibility service and [the volume key shortcut](docs/features.en.md#volume-key-screen-off) first.

**Your phone stays unlocked.** Some devices use a dim overlay. Lock your phone before leaving it unattended.

![A terminal task continues while the screen goes dark, then the result appears when the screen comes back. The screen toggle is illustrated.](docs/readme/volume.gif)

## Get started

1. [Install the standard APK](https://github.com/MeiXu6693/dsh-deck/releases/latest) on an arm64 Android phone. Choose the stable channel on first launch and stay online while Deck downloads Linux and DSH.
2. [Connect a model provider](docs/models.en.md) and choose a workspace. Try sharing a file without sensitive information from Android to Deck. Review the draft before sending.
3. To operate other apps, follow the [phone control guide](docs/setup-guide.en.md). See [mobile controls](docs/features.en.md) for one-handed navigation and voice input.

<details>
<summary>If Deck reports an outdated WebView: download the compatibility edition</summary>

Download the standard edition above by default. Only if Deck reports an outdated system WebView, save your work and tap **Download compatibility edition**. The compatibility edition (`-gecko-arm64.apk`) includes its own browser engine. Confirm the update in Android to keep your Deck data. You may need to sign in to websites again. Future updates will use the same edition.

</details>

<details>
<summary>Watch Deck open from the Android home screen</summary>

![Launching Deck and exploring the mobile interface](docs/readme/deck.gif)

</details>

Back up important files before uninstalling Deck or clearing app data.

---

[Contribute](docs/dev/README.en.md) · [Design principles](docs/dev/architecture.md) · [Development status](docs/dev/development-status.md)

DSH Deck is licensed under [MPL-2.0](LICENSE). [Notices](NOTICE) · [Third-party licenses](licenses/THIRD_PARTY_NOTICES.md)
