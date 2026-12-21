# 从电脑使用 Deck

简体中文 | [English](computer.en.md)

| 想做什么 | 入口 |
| --- | --- |
| 给手机安装 APK | [安装指南](install-with-agent.md) |
| 让手机中的 DSH 操作应用 | [手机控制](setup-guide.md)，不需要电脑端 CLI |
| 在电脑上检查手机任务接口、通过脚本提交任务 | [安装 CLI](computer-install.md) 和 [CLI 操作](cli.md) |
| 把手机任务接口接到支持 MCP 的客户端 | [MCP 连接](mcp.md) |

CLI 和 MCP 共用 Android 的远程任务服务。该服务有自己的任务编号和执行入口。它与 DSH Web 的会话、工作区和模型配置分开。任务接口连通只证明可以访问该服务。请在有匹配配置的开发环境中验证能否执行具体任务。

## 电脑任务台（`deck ui`）

已连接 CLI 后，运行 `deck ui` 会在电脑回环地址上打开本地任务页。只向本人使用的浏览器提供链接，链接中的片段含本次会话凭据。关掉命令结束本地服务。已提交的手机任务仍可能继续，需要单独检查或取消。

[使用指南](README.md) · [开发状态](dev/development-status.md)
