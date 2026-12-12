# Changelog

## v0.1.90 — 2026-12-12

- 代码评审页（`dsh-experimental-forge-github` / `dsh-forge-gitlab`）重新能在宿主上找到 `gh` / `glab`：只把这两个命令挂进宿主 PATH，经 `deck-alpine-tools.sh` 进同一个 Alpine 沙箱视图，不再恢复整目录 `alpine-bin`。
- 这个宿主工具入口按调用方的工作区动态绑定 cwd、注入 DNS，不再因为「工作目录不在宿主启动工作区」而拒绝；也因此不会再出现 0.1.87 那句旧报错。
- `gh`/`glab` 凭据收敛成一份：`files/sandbox/gh` 挂在 `/deck/gh`，终端、agent 的 bash、宿主上的 forge 插件共用 `GH_CONFIG_DIR`；终端登录一次，`gh auth setup-git` 写的 `gitconfig` 也落在同一目录。
- 修复 0.1.89 去掉 `alpine-bin` 后代码评审页只能显示陈旧错误的回归。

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
