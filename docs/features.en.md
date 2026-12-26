# Using DSH on a phone

[简体中文](features.md) | English

## Phone folders

For a single file, try [sharing](#sharing-and-voice) it with Deck. Grant folder access when you need ongoing access to files on the phone.

1. Connect the [phone helper](setup-guide.en.md). Find 手机目录 in Deck settings, add the narrowest folder you need from internal shared storage and enable read access first.
2. Open `/workspace/手机存储` in the DSH workspace picker and follow the phone’s folder structure. **The grant covers subfolders and applies to every session in this Deck instance.**
3. Back up originals separately before enabling writes. Edits and deletions affect the originals directly. Workspace snapshots cannot restore them. Disable writes or revoke read access when done. Revocation leaves existing copies intact.

[Troubleshoot folder access](faq.en.md#phone-folder-access)

## Navigate DSH with one hand

With the touch plugin enabled, swipe horizontally in supported tab areas. Content that scrolls sideways can consume the gesture first. When going back, check for an open dialog, sidebar or nested settings page before leaving an editor. Gestures vary by page and plugin version.

## Sharing and voice

Share to Deck from another app. A compatible plugin shows the destination, text, readable files and failed items. Select a conversation and tap 导入. Check the text and attachments in the draft before sending. If files are missing, check whether the source app granted read access. Closing the import dialog discards the batch.

Voice input requires a supported speech service and microphone permission. Before recording in the floating control, check the target conversation. Review the transcript and choose send or cancel. If the conversation is unavailable or another task has started, return to it to check progress.

## Customize a home screen shortcut

Send an image to an agent with [Android terminal access](setup-guide.en.md) and ask it to “use this picture for a Deck shortcut called abc.” You can also change just the name or color, or restore the defaults. Keep Deck in the foreground and confirm the first pin request. Images are center-cropped to a square.

The pinned shortcut survives in-place updates and deletion of the source image. The app drawer still shows Deck. To remove the shortcut, long-press it on the home screen. Some launchers crop or badge icons, or do not support pinning.

## Volume key screen off

On supported devices, enable Deck’s accessibility service in Android, then turn on 音量键熄屏 in Deck settings. While unlocked, briefly press either volume key to darken the screen and press again to restore it. Some devices use a dim overlay. **The phone remains unlocked.** Lock it before leaving it unattended.

## Try the latest DSH alpha

Finish active tasks and back up important work. In Deck settings, find 诊断与关于 → DSH 运行时. Choose `alpha`, confirm the download and wait for DSH to restart. Select `latest` to return to stable. Channel changes can affect plugins. Rolling back the runtime does not undo changes to your data or actions you have taken.

[Plugin and device limits](dev/development-status.md) · [Phone control](setup-guide.en.md) · [Troubleshooting](faq.en.md)
