# Using DSH on a phone

[简体中文](features.md) | English

## Phone folders

For a single file, try [sharing](#sharing-and-voice) it with Deck. Grant folder access when you need ongoing access to files on the phone.

1. On Android 11 or later, run locally and open 手机目录 in Deck settings. Grant All files access only for trusted tasks. This system permission covers shared storage. Add the narrowest folder you need from internal shared storage and enable read access first.
2. Open `/workspace/storage` in the DSH workspace picker and follow the phone’s folder structure. Finish running tasks before changing grants because this restarts the local Web host. **The grant covers subfolders and applies to every session in this Deck instance.**
3. Back up originals separately before enabling writes. Edits and deletions affect the originals directly. Workspace snapshots cannot restore them. Disable writes or revoke read access when done. Revocation leaves existing copies intact.

[Troubleshoot folder access](faq.en.md#phone-folder-access)

## Navigate DSH with one hand

With the touch plugin enabled, swipe horizontally in supported tab areas. Content that scrolls sideways can consume the gesture first. When going back, check for an open dialog, sidebar or nested settings page before leaving an editor. Gestures vary by page and plugin version.

## Sharing and voice

Share to Deck from another app. A compatible plugin shows the destination, text, readable files and failed items. Select a conversation and tap 导入. Check the text and attachments in the draft before sending. If files are missing, check whether the source app granted read access. Closing the import dialog discards the batch.

### Hold the floating capsule to speak

Enable the official `dsh-experimental-voice-input-bundle` in local DSH Plugins, select and prepare a recognizer in voice input settings, and grant Deck microphone access. Keep local DSH running. The chat page can be closed. Remote mode never routes recordings to the local host.

Hold the capsule, wait for the recording prompt, then speak. Release to transcribe or slide away and release to cancel. The limit is 60 seconds or less if your chosen speech service imposes a lower limit. That service receives your recording. Review the transcript and destination before sending. Choose among running conversations if several are available. With none running, the preview offers to start a conversation on send. Drafts and attachments stay untouched. If delivery is uncertain, check the conversation before retrying.

### Wake the floating whale

Open **Deck settings → Notifications and background tasks → Voice wake-up**. If the entry is disabled, switch to local DSH, install and enable the official **Voice input** plugin in **Plugins**, then configure your speech recognition model. If the plugin ships with DSH, just enable it and configure the model.

**Phone assistant wake-up** and **Submit voice commands automatically** are off by default and require separate confirmation. **Wake while locked** defaults to on and only takes effect with phone assistant wake-up enabled. Turning it off saves your choice. Phone assistant wake-up requires Deck accessibility and microphone access. Keep the phone assistant’s wake phrase enabled. You can keep your current default digital assistant. If you also use GVoice Air or another assistant switcher, enable forwarding in only one app to avoid duplicate back actions or microphone conflicts.

Say the wake phrase on an unlocked phone. Deck tries to dismiss the assistant and shows the floating whale over your current app. Start speaking when the listening indicator appears. Pause for about 1.4 seconds or tap **Finish** to transcribe. About eight seconds without speech cancels the recording. Cancel, go back or lock the phone to discard a recording in progress.

When automatic submission is off, the whale displays the transcript and only creates a session in the default workspace when you tap **Send**. Enable it in advance to send recognized text straight to a new session in that workspace. Nearby voices and recognition errors can also start tasks. Neither mode inserts text into a running session or switches to another workspace if the default is unavailable. Holding the whale still requires review.

To speak from the lock screen, enable both **Phone assistant wake-up** and **Wake while locked**. Invoke the assistant and wait for the whale to show **Listening**. Your chosen service receives the audio for transcription. Deck keeps the text hidden and leaves unlocking to you. Unlock within 85 seconds of recognition to review the text. With automatic submission enabled, unlocking sends the command immediately, even if someone else spoke. Cancellation, timeout or process termination discards the pending command.

The phone assistant detects the wake phrase. Opening the same window manually or with a power button can also trigger recording. This feature requires local DSH. Forwarding pauses during calls and after explicitly quitting Deck. Some systems hide assistant windows or restrict background recording.

## Volume key screen off

On supported devices, enable Deck’s accessibility service in Android, then turn on 音量键熄屏 in Deck settings. While unlocked, briefly press either volume key to darken the screen and press again to restore it. Some devices use a dim overlay. **The phone remains unlocked.** Lock it before leaving it unattended.

## Try the latest DSH alpha

Finish active tasks and back up important work. In Deck settings, find 诊断与关于 → DSH 运行时. Choose `alpha`, confirm the download and wait for DSH to restart. Select `latest` to return to stable. Channel changes can affect plugins. Rolling back the runtime does not undo changes to your data or actions you have taken.

[Plugin and device limits](dev/development-status.md) · [Phone control](setup-guide.en.md) · [Troubleshooting](faq.en.md)
