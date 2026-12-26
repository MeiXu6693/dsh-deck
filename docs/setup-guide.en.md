# Set up phone control

[简体中文](setup-guide.md) | English

Enable these permissions only when DSH needs to inspect or interact with other apps. Check that [chat works](models.en.md) first. The phone helper and accessibility service can access sensitive content. Review [data and privacy](disclaimer.en.md) before enabling them.

## Connect

1. In DSH, open the Computer Use plugin (自动电脑操作). Find Android device permissions and check whether a helper is connected. If you want to operate apps, enable Computer Use and wait for the change to take effect.
2. If disconnected, choose a connection method and review the Android prompts.
   - If Shizuku is installed, start its service, return to Deck, tap Shizuku and verify the requesting app before granting access.
   - If your device offers wireless debugging, allow Deck notifications first. Tap 无线调试, follow the system prompts on a trusted Wi-Fi network and choose “Pair device with pairing code”. If detection fails, enter the current code in Deck’s pairing notification. Keep it out of chat.
3. Return to the plugin and check the connection. A connected helper does not grant access to individual apps. You can leave the Android terminal off.
4. Start with an app that contains no sensitive data. Try “Open Calculator and tell me which buttons you see. Don’t press any.” Check the app and scope of the approval prompt. Grant only what this test needs.

## Troubleshooting

- If Android device permissions are missing, check whether the required plugins are installed, enabled and loaded. Plugins and the APK update separately.
- If the helper disconnects, check for a system restart, a stopped service or revoked permissions. For wireless pairing, check notifications and keep the system pairing page open.
- If the connection works but the app does not respond, check app authorization, the active conversation and the secondary display. Some apps restrict secondary displays or screenshots. Inspect a blank screen, a dialog from a different app or an ambiguous target manually.
- When finished, stop the task, disable Computer Use and revoke any Android permissions or debugging services you no longer need.

[Permissions and handoff](modes.en.md) · [Current limits](dev/development-status.md) · [User guide](README.en.md)
