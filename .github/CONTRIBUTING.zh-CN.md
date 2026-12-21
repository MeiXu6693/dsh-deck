# 参与 Deck 开发

[English](CONTRIBUTING.md) · [设计原则](../docs/dev/architecture.md) · [Development Status](../docs/dev/development-status.md)

## 报告问题

写明安卓版本、Deck 构建版本、DSH 通道、最短复现步骤、预期和实际结果。附图或日志前先移除账户、会话、地址与凭据等私有信息。

## 修改代码

从 `main` 开始，阅读[仓库约定](../AGENTS.md)和[交付要求](../docs/dev/delivery.md)。找到行为所属的模块，优先通过公开入口补回归测试。预设、工具发现、审批与会话继续交由 DSH 管理。

按[开发入口](../docs/dev/README.md)运行与 CI 相同的验证。安装和 Android Use 改动要在临时目录里检查真实 Web 配置。构建和设备运行分别报告。使用设备、账号和发布权限前取得明确授权。

## 贡献知识与说明

可单独提交[应用与网站知识](../core/src/main/resources/knowledge)或[技能](../core/src/main/resources/skills)。请遵循[知识格式](../docs/dev/knowledge-format.md)，使用他人可复现的公开示例。

会变化的数据直接链接到实现或清单。只有使用方式改变时才修改对应指南。能力缺口集中写在状态页。翻译键由[本地化工具](../tools/i18n/README.md)检查。

## 提交变更

写清行为变化、验证结果、未测项和用户数据恢复方式。插件改动交给对应的仓库。正式发布按[发版流程](../docs/dev/release.md)执行。
