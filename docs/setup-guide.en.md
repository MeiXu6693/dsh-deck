# Set up phone control

[简体中文](setup-guide.md) | English

Enable these permissions only when DSH needs to inspect or interact with other apps. Check that [chat works](models.en.md) first. The phone helper and accessibility service can access sensitive content. Review [data and privacy](disclaimer.en.md) before enabling them.

## Connect

1. In Deck settings (Deck 设置), check that DSH is running. Open Phone connection (手机连接), enable Phone control (手机控制) and review the outstanding system permissions. Follow the Android prompts and return to Deck.
2. Select 手机操作 to connect automatically. If no helper is available, expand Connection methods (连接方式) and choose one.
   - If Shizuku is installed, start its service, return to Deck, tap Shizuku and verify the requesting app before granting access.
   - If your device offers wireless debugging, allow Deck notifications first. Tap 无线调试, follow the system prompts on a trusted Wi-Fi network and choose “Pair device with pairing code”. If detection fails, enter the current code in Deck’s pairing notification. Keep it out of chat.
3. Check the connection in Deck settings. Enable Computer Use (自动电脑操作) and let DSH apply the configuration before starting a task.
4. Start with an app that contains no sensitive data. Try “Open Calculator and tell me which buttons you see. Don’t press any.” Check the app and scope of the approval prompt. Grant only what this test needs.

## Troubleshooting

- If Deck settings or Computer Use is missing, check whether the required plugins are installed, enabled and loaded. Plugins and the APK update separately.
- If the helper disconnects, check for a system restart, a stopped service or revoked permissions. For wireless pairing, check notifications and keep the system pairing page open.
- If the connection works but the app does not respond, check app authorization, the active conversation and the secondary display. Some apps restrict secondary displays or screenshots. Inspect a blank screen, a dialog from a different app or an ambiguous target manually.
- When finished, stop the task, switch off phone control and revoke any Android permissions or debugging services you no longer need.

[Permissions and handoff](modes.en.md) · [Current limits](dev/development-status.md) · [User guide](README.en.md)
