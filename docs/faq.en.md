# Troubleshooting

[简体中文](faq.md) | English

**Why won’t the APK install, or why is there another download?**

Check the CPU architecture and Android version. Deck targets arm64. See `minSdk` in the [build configuration](../app/build.gradle.kts) for the minimum Android API level. The APK includes the launcher components. The Linux environment and DSH install after channel selection. Devices that can install the APK may still lack some phone control capabilities.

**What if a download or upgrade fails?**

Check free space, the phone’s network and the download source, then retry. Keep any working installation. Clearing storage also removes local data. For preview issues see [switching channels](features.en.md#try-the-latest-dsh-alpha).

**What if the screen stays blank on startup?**

If Deck reports that a local, direct or remote page is unavailable, tap **Copy diagnostics** first. This copies only the details shown in the dialog. Use **View page** to keep waiting or inspect the original error. You can also retry manually. Some older WebView engines cannot parse DSH scripts. Retrying repeatedly or clearing app data cannot add support for new syntax.

Include the copied details, phone model and Android version in your report. If there is no dialog, say whether the screen went blank before channel selection, when opening DSH or only inside one feature. A redacted screenshot or an existing feedback ID can help. Omit the session and configuration attachments for startup issues. See “How do I report a problem?” below for a single blank page inside DSH.

**Why can I chat but not control an app?**

Check [helper connectivity and authorization](setup-guide.en.md), model support for the required tools or images and which conversation holds control. Observe a changed window again. If the result is uncertain, [check the actual record](modes.en.md) first.

**Where did my share go?**

Check the selected conversation, file status and draft in the import flow. Send the draft yourself after importing. Installed plugins may lag the source tree. See [Development Status](dev/development-status.md).

**How do I report a problem?**

Use Deck settings → Diagnostics and About → Feedback. For a blank Models page, report before reloading. Review the default selections before submitting. App diagnostics include the WebView provider and version, recent error categories and script positions. You can turn them off. The most recent regular session is selected when available. Choose 更换会话 → 不附会话 to omit its unredacted log.

The DSH configuration summary includes the local Web profile’s complete `cordis.patch.yml` or, for a remote connection, the user settings returned by that host. **Logs and configuration can contain credentials and private addresses.** Choose 取消附加 to remove both the summary and configuration. The developer receives the report only on submission. Private feedback expires after 30 days. Redact sensitive content when using the [public reporting guide](../.github/CONTRIBUTING.md#reporting-issues).

### Phone folder access

Run locally on Android 11 or later. Check All files access in Android and enable reading in [Phone folders](features.en.md#phone-folders). Overlapping grants or a nonempty mount point can block access. Inspect and back up your files before changing grants.

Changing grants restarts the local Web host. Wait for it to start and reopen the file. After an interrupted write, inspect the original on the phone before retrying.
