# Using DSH on a phone

[简体中文](features.md) | English

## Phone folders

For a single file, try [sharing](#sharing-and-voice) it with Deck. Grant folder access when you need ongoing access to files on the phone.

1. Connect the [phone helper](setup-guide.en.md). Find 手机目录 in Deck settings, add the narrowest folder you need from internal shared storage and enable read access first.
2. Open `/workspace/storage` in the DSH workspace picker and follow the phone’s folder structure. **The grant covers subfolders and applies to every session in this Deck instance.**
3. Back up originals separately before enabling writes. Edits and deletions affect the originals directly. Workspace snapshots cannot restore them. Disable writes or revoke read access when done. Revocation leaves existing copies intact.

[Troubleshoot folder access](faq.en.md#phone-folder-access)

## Navigate DSH with one hand

With the touch plugin enabled, swipe horizontally in supported tab areas. Content that scrolls sideways can consume the gesture first. When going back, check for an open dialog, sidebar or nested settings page before leaving an editor. Gestures vary by page and plugin version.

## Sharing and voice

Share to Deck from another app. A compatible plugin shows the destination, text, readable files and failed items. Select a conversation and tap 导入. Check the text and attachments in the draft before sending. If files are missing, check whether the source app granted read access. Closing the import dialog discards the batch.

### Hold the floating capsule to speak

Enable the official `dsh-experimental-voice-input-bundle` in local DSH Plugins, select and prepare a recognizer in voice input settings, and grant Deck microphone access. Keep local DSH running. The chat page can be closed. Remote mode never routes recordings to the local host.

Hold the capsule, wait for the recording prompt, then speak. Release to transcribe or slide away and release to cancel. The limit is 60 seconds or less if your chosen speech service imposes a lower limit. That service receives your recording. Review the transcript and destination before sending. Choose among running conversations if several are available. With none running, the preview offers to start a conversation on send. Drafts and attachments stay untouched. If delivery is uncertain, check the conversation before retrying.

### Open Deck with the phone assistant

In **Deck settings → Notifications and background tasks**, enable the phone assistant wake-up switch. Confirm on the phone and grant microphone access. Long-pressing the Deck launcher icon and choosing **Voice wake-up** controls the same switch. Enable Deck accessibility, prepare speech recognition as described above, and leave your phone assistant’s wake phrase enabled. You can keep your current default digital assistant.

On an unlocked phone, Deck tries to dismiss the assistant window and open your last Deck location. **Local Deck starts recording automatically when the listening panel appears.** Speak when the waveform appears. Pause for about 1.4 seconds or tap **Finish** to transcribe. About eight seconds without speech cancels the recording. Cancel, go back, lock the phone or leave Deck to discard a recording in progress. Review the text and destination before sending. In remote mode, the shortcut only opens Deck.

Deck recognizes the assistant window. The phone assistant listens for the wake phrase. A power button shortcut or manual launch can open the same window. Detection depends on the device and OS. Forwarding pauses while locked, during calls and after explicitly quitting Deck. If you previously enabled launch-only forwarding, enable the switch again to consent to recording.

## Volume key screen off

On supported devices, enable Deck’s accessibility service in Android, then turn on 音量键熄屏 in Deck settings. While unlocked, briefly press either volume key to darken the screen and press again to restore it. Some devices use a dim overlay. **The phone remains unlocked.** Lock it before leaving it unattended.

## Try the latest DSH alpha

Finish active tasks and back up important work. In Deck settings, find 诊断与关于 → DSH 运行时. Choose `alpha`, confirm the download and wait for DSH to restart. Select `latest` to return to stable. Channel changes can affect plugins. Rolling back the runtime does not undo changes to your data or actions you have taken.

[Plugin and device limits](dev/development-status.md) · [Phone control](setup-guide.en.md) · [Troubleshooting](faq.en.md)
