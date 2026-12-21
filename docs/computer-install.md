# 安装电脑端 CLI

简体中文 | [English](computer-install.en.md)

在经过核对的仓库版本根目录运行下面的命令。Python 版本和包入口见[项目清单](../companions/deck/pyproject.toml)。

```sh
pipx install ./companions/deck
deck --help
```

改用其他版本时，从相应检出目录执行 `pipx install --force ./companions/deck`。卸载用 `pipx uninstall deck-phone-cli`。临时使用也可以直接运行 `python3 companions/deck/scripts/deck_cli.py --help`。

连接已授权的手机还需要 Android 平台工具。先了解[远程任务服务的范围](computer.md)，再按 [CLI 使用指南](cli.md)连接。
