# Changelog

## v0.1.55

- 系统分享的文件进入选定会话的输入框草稿。修复 Android 附件保存失败。
- Load updated Deck plugins from the DSH web profile after a restart.
- Edit or export the DSH configuration from the Bridge settings dialog.
- Enable volume-key screen-off during DSH web phone-control tasks.
- Start the DSH composer’s microphone by holding the floating phone preview.
- Open the DeepSeek sign-in page in one in-app browser tab.

## v0.1.54

- Share files into DSH Deck from Android apps and choose which workspace receives them.
- Download the DSH runtime on first launch and switch between npm channels from settings.
- Use the on-device search and terminal with the updated Android runtime.
- Use DSH's native OpenCode Go provider.
- Use the DeepSeek Harness mark across the Android app and desktop task desk.
- Install the latest `dsh-deck-bridge` and `dsh-deck-touch` packages from npm with the DSH runtime. Mnemon is available from the DSH Plugins page.

## v0.1.53 — 2026-11-30

First public release as **DSH Deck**, rebranded from Mika.

- Android package and applicationId renamed to `com.meixu6693.dshdeck`;
  the app installs alongside the old Mika build.
- All code, assets, native launcher, docs and tooling renamed from
  `mika` to `deck`; the AIDL interface is now `IDeckShell`.
- The bundled DSH settings plugin is now **dsh-deck-bridge**; touch
  navigation lives in **dsh-deck-touch**.
- The app's MCP server identifies itself as **dsh-deck-mcp**.
- Display name **DSH Deck**, publisher **MeiXu6693**.
- README, NOTICE, docs and CI updated for the new name; upstream Mika
  attribution is kept in NOTICE (Apache-2.0).
- Brand artwork (launcher icon, splash art, README media) is still the
  original Mika artwork and will be replaced separately.

## Earlier history

Releases up to `v0.1.52-harness.1` were published as Mika. See the
[upstream project](https://github.com/wangzan101/Mika) for the original
changelog.
