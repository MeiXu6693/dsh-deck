# Changelog

## 未发布 — 插件拆回三个独立包

- `dsh-deck-bridge` 0.4.0 不再内嵌 touch/phone：`package.json` 去掉 `dependencies`/`bundleDependencies`，patch 只插入自己。Deck 首启与更新改成分别安装 `dsh-deck-bridge`、`dsh-deck-touch`、`dsh-deck-phone`，三个包在 Web profile 里各自登记、各自升级。
- 去掉单组合包迁移（`dropLegacyBundles`）与「只认 bridge 一个包」的版本判定；改成一次性清掉旧标记后补装缺的插件。插件版本判定不再要求 `lib/client.js`，phone 只有服务端入口。
- 更新检查按三个插件分别查 npm 版本，Web 设置页把 bridge/touch/phone 汇总成一条「Deck 插件」，旧客户端仍认 `plugins` / `bridge` 行。
- 修 `dsh-deck-phone` 在 DSH 0.3.x 上启用不了：`dsh-deck-phone` 0.2.0 把 `@deepseek-ai/dsh-mcp-client` 的 peer 范围放宽到 `>=0.2.2-rc.5 <0.4.0`。此前 0.3.x 不在范围内，DSH 兼容性预检会在启动时把 phone 行强制 disable，会话里因此没有 phone 工具。
- phone 的静态兜底开关从 `DECK_BUNDLED_PHONE` 改成 `DECK_PHONE_PLUGIN`：profile 里装了 phone 包就只走插件自带的 per-agent 工具，没装才回落到 `deck-phone-sessions`。

## v0.1.92 — 2026-12-12

- 修代码评审页的 `env: 'gh': Permission denied`：宿主上的 `deck-alpine-tools.sh` 现在给 libabwrap 设置 `DECK_MUSL_MODE`，
  这样 guest 里的 `env` 去 exec `gh` 时会改写成经 `/deck/ld-musl` 启动，而不是被 Landlock 的 EXECUTE 限制拦住；
  guest 里仍然 unset 这个变量，工具看不到它。
- 宿主侧工具入口改成通用方案：不再逐个登记工具，guest PATH 里的可执行项全部经 `deck-alpine-tools.sh` 暴露给宿主（`git`、`gh`、`glab`……），装进镜像就能用，不再出现 `command "git" was not found on PATH` 这类逐项缺失；调用方在任一工作区时按它的目录绑定。

## v0.1.91 — 2026-12-12

- 修沙箱任务额度：`RLIMIT_NPROC` 按整个 App 身份计数，之前只给「当前已有 + 128」，`gh` 这类 Go 程序一次开几十个线程就会在 `pthread_create` 上 `EAGAIN` 直接 abort（`gh auth login`、`gh auth token`、`git push`、git 的 threaded lstat 都会因此崩）。
- 现在每个沙箱命令按「已有 + 512」且不少于 1024 个任务设置上限（仍然有上限，不是无限），宿主侧 gh/glab shim 与 `AlpineRunner` 同步。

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
