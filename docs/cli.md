# 远程任务 CLI

简体中文 | [English](cli.en.md)

从[安装 CLI](computer-install.md)开始。完整选项由 `deck --help`、`deck task --help` 和对应子命令的 `--help` 给出。实现见[命令入口](../companions/deck/scripts/deck_cli.py)和[手机任务 API](../core/src/main/kotlin/com/meixu6693/dshdeck/core/remote/RemoteTaskApi.kt)。

## 连接手机

仅在手机所有者允许开启远程任务服务、设备已连接且已授权调试时使用。先在手机上启动目标版本。把下面的 `SERIAL` 替换为核对过的设备编号。并排安装时给每条命令传入相同的 `--package`。

```sh
deck devices --json
deck connect --device SERIAL --json
deck doctor --device SERIAL --json
```

`connect` 会启动所需的手机服务。`doctor` 用于查看状态。CLI 自行管理临时转发。退出命令不会关闭手机服务。开发环境已有受保护的网络端点时可使用 `--url` 和 `--token-file`，地址使用任务 API 的根地址。不要把令牌放进命令行、URL 或日志。

## 任务命令

确认目标、任务内容和权限后再提交。需要断线恢复时，提交前生成小写 UUID 并保存为请求编号。

```sh
deck --device SERIAL task run --goal-file task.txt --request-id UUID --json
deck --device SERIAL task status TASK_ID --json
deck --device SERIAL task wait TASK_ID --json
```

- 回执丢失时用请求编号查询原任务。等待超时只结束本次等待。先查状态，再决定是否需要人工介入。
- `answer` 回答追问，`steer` 为正在运行的任务追加要求。收到追加要求不保证已经执行。接管与审批在手机上处理。
- `cancel` 发出取消请求。查询到已取消的终态后才能报告取消成功。
- 用 `--attach` 提交必要文件。用 `task download` 指定任务和文件编号，下载到新路径。`task export` 可导出远程运行记录，对外分享前仍需人工检查。

验证命令见[开发入口](dev/README.md)。
