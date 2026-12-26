# Permissions, handoff and checking results

[简体中文](modes.md) | English

Several checks apply to phone actions. System permissions let the helper connect. DSH policy governs the tools a conversation can request. App authorization governs which app it may read or control. Review each request carefully. Broad grants may allow further actions without another prompt.

## Before a task

State the target and where to stop. Try “Open the order page, check the total and stop before submitting.” Review account changes, payments, public posts and deletions yourself. Instructions alone cannot guarantee that a model will follow a boundary.

## During a task

- If another conversation is using the device, check its work first. Letting a waiting conversation take over affects the original task. A canceled request cannot take over.
- Take control for credentials, verification or a dialog from another app. Inspect the screen before returning control to the original conversation.
- If an action times out or its result is uncertain, check the actual record first. For example, after a disconnection during a send, check the recipient and message history. Repeating the action could send a second copy.

## Withdraw access

- **Stop now.** Cancel the task, then disable Computer Use. Revoke Android permissions if needed. Saved app decisions persist when the plugin is disabled.
- **Ask again next time.** In Computer Use, find saved application permissions and reset the decision for that app. A session that already has access may continue.

[Phone setup](setup-guide.en.md) · [Data and privacy](disclaimer.en.md)
