# Troubleshooting

[简体中文](faq.md) | English

**Why won’t the APK install, or why is there another download?**

Check the CPU architecture and Android version. Deck targets arm64. See `minSdk` in the [build configuration](../app/build.gradle.kts) for the minimum Android API level. The APK includes the launcher components. The Linux environment and DSH install after channel selection. Devices that can install the APK may still lack some phone control capabilities.

**What if a download or upgrade fails?**

Check free space, the phone’s network and the download source, then retry. Keep any working installation. Clearing storage also removes local data. For preview issues see [switching channels](features.en.md#try-the-latest-dsh-alpha).

**Why can I chat but not control an app?**

Check [helper connectivity and authorization](setup-guide.en.md), model support for the required tools or images and which conversation holds control. Observe a changed window again. If the result is uncertain, [check the actual record](modes.en.md) first.

**Where did my share go?**

Check the selected conversation, file status and draft in the import flow. Send the draft yourself after importing. Installed plugins may lag the source tree. See [Development Status](dev/development-status.md).

**How do I report a problem?**

Include Android, APK, DSH and plugin versions, steps to reproduce and the expected and actual results. Redact sensitive content using the [reporting guide](../.github/CONTRIBUTING.md#reporting-issues).

### Phone folder access

Check the helper connection and [folder grant](features.en.md#phone-folders). Enable reading after adding a folder. If a previous grant covered only the top level, review the subfolders before granting access again. An existing nonempty folder at the mount point can block access. Inspect and back it up first.

After a disconnect, avoid creating a folder at the mount point. Reconnect, check permission sync and reopen the file. If a write was interrupted, inspect the original on the phone before retrying.
