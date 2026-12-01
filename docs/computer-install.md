# 电脑端 CLI：安装、升级和卸载

[English](computer-install.en.md) · [连接与任务命令](cli.md) · [MCP 配置](mcp.md)

先在[从电脑使用 DSH Deck](computer.md)选择连接方式。本页说明 CLI 的安装与维护。使用 MCP 客户端时请参阅 [MCP 指南](mcp.md)。

Agent 想走固定的最短路径：见 [Agent 快速路径](agent-quickstart.md)。

## 开始之前

- 在终端或脚本里派任务：装 [CLI](#cli安装)，使用 `deck` 命令。

手机端的前提：装好 APK（[Releases](https://github.com/MeiXu6693/dsh-deck/releases/latest)）、打开过一次 DSH Deck、配好模型。**只让 DSH Deck 聊天、上网和处理文件时，可以不开无障碍、不启动手机助手，安卓 11 也能用**；要操作手机 App，才需要按[设置指南](setup-guide.md)完成手机操作设置（安卓 12+）。电脑端工具的安装和升级不会安装或更新手机上的 APK。

下文的 `<tag>` 指 [最新 release](https://github.com/MeiXu6693/dsh-deck/releases/latest) 的版本标签（页面标题里的 `v0.1.x`）。电脑端和手机上的 APK 尽量用同一个版本。

## CLI：安装

需要 Python 3.10+、Git 和 pipx；ADB 连接还需要 Android platform-tools。安装：

```bash
pipx install 'git+https://github.com/MeiXu6693/dsh-deck.git@<tag>#subdirectory=companions/deck'
deck --version
```

pipx 里的包名是 `deck-phone-cli`，命令是 `deck`。CLI 有自己的版本号，和 APK 版本不同。已有仓库检出时，也可以在仓库根目录 `pipx install ./companions/deck`，或者不安装、直接运行 `python3 companions/deck/scripts/deck_cli.py`（Windows 用 `py -3`）。

## CLI：升级、回退和卸载

升级换成新的 `<tag>`，回退换成原来的 `<tag>`，用 `--force` 覆盖安装：

```bash
pipx install --force 'git+https://github.com/MeiXu6693/dsh-deck.git@<tag>#subdirectory=companions/deck'
```

`pipx upgrade` 不会切换到别的 tag，换版本时用上面的命令。卸载：

```bash
pipx uninstall deck-phone-cli
```

## 装好之后：连接检查

经 USB 或已连接的无线 ADB：

```bash
deck devices --json
deck connect --device SERIAL --json
deck doctor --device SERIAL --json
```

直接经 Wi-Fi／私有网络（先在手机的 设置 › 连接电脑 里开启网络访问）：

```bash
deck --url http://PHONE:8765 --token-file /path/to/private-token-file doctor --json
```

**`connect` 和 `doctor` 成功不等于任务做成。** 它们只说明接口连得上、能读到设备状态；`doctor` 把模型配置记为 unverified。要验证真实任务，用 `deck task run` 派一个简单任务，再用 `deck task wait` 看到 `done` 并核对结果，见[任务命令](cli.md#任务命令)。

| 现象 | 处理 |
| --- | --- |
| `incompatible_api` | 手机 APK 太旧。报错会写明手机版本与缺失的能力：更新 APK，或按报错去掉对应参数重试（如 `--request-id`，去掉后任务照常提交，只是丢失断线找回）。 |
| `stale_connection` | 手机重启过，重新运行 `connect`。 |
| `device_selection` | 不止一台手机在线，用 `deck devices` 查到序列号后加 `--device SERIAL`。 |
| `connection_info` | 读不到 DSH Deck 的连接信息（手机锁着、还没打开过 DSH Deck 等）：解锁手机、打开一次 DSH Deck 后再运行 `connect`。 |
| `adb` / `adb_unavailable` | 确认 adb 在 PATH 里、手机在 `adb devices` 里显示为 `device`，在手机上打开一次 DSH Deck 后再运行 `connect`。 |
卸载电脑端工具不会删除手机数据，也不会关闭手机上的电脑连接。要停止远程访问，在手机的 设置 › 连接电脑 里关闭对应开关。
