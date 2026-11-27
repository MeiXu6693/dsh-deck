# Mika 与安卓来宾开发交接

此目录保存 2026-11-27 真机验证的源码和调试工具。Mika 项目基准是 `242423d15ef45988cd72457cd34d6c70999a4300`。在 DSH 中使用 `/workspace/Mika` 的 `integration/harness` 分支。

## 在 Tower 构建

Mika 开发 APK 使用 `bash tools/device-probes/mika-tower-build-sidebar.sh`。脚本在 Tower 的现有 `mika-dev` 容器里从 `/src` 构建。目录中的 DER 是用于验证开发 Harness 运行时的公钥。有授权且需要复测手机时，可使用 `bash tools/device-probes/mika-stage-sidebar.sh`。如果无线调试地址更新，先在 Tower 的 ADB 中确认新地址，再设置 `MIKA_ADB_SERIAL`。OpenCode Go 密钥输入工具通过隐藏输入读取。

Vetro WebView 测试 APK 在 Tower 使用 `docker exec mika-dev bash /src/tools/device-probes/vetro-app/build.sh` 构建，输出位于该容器的 `/tmp/vetro-app-probe/build/Vetro-Probe.apk`。它是独立调试 APK。运行时优先复用 WebView 的缓存，也可将项目官方快照用 ADB 放入测试 APK 的外部文件目录供离线加载。光是快照本地化仍可能从 Vetro 上游读取系统盘数据。Vetro 调试脚本需要 Python 的 `websocket-client` 和转发到本机回环的 WebView DevTools 端口。可通过 `VETRO_DEBUG_PORT` 调整本机端口。测试脚本里的历史设备地址仅用于当时已获授权的 Redmi。

## 真机结果与开发入口

- Vetro 在 Redmi 上实测可以从快照恢复 Android 15 桌面，前台点击可以打开图库。加前台服务之后，独立测试 App 在后台还能短时间出帧，随后帧与来宾指令计数停滞，来宾 ADB 未就绪。App 内部采样也复现了停滞。
- Wayondroid 开发版加 Android 13 Vanilla 在 Redmi 默认系统设置下启动两次，运行引擎均被系统以 `Trimming phantom processes` 终止。其上游开发版有仅限调试使用的内部控制入口，`wayondroid-phone-probe.py` 复用了这个入口。
- 两仪来宾执行端、配对和涉及其他容器的脚本是历史实验。当前两仪正式版的公开来宾 ADB 入口仍未验证。方向是 Mika 只安装在宿主上。
- 下一步在 Tower 验证 Vetro 无界面 Rust 运行器能否交叉编译为 Android arm64，再用本地镜像在 Redmi 上验证离屏出帧、点击以及输入回读。通过后可由 Mika 的独立进程与前台服务托管，对现有 `ScreenPort` 和 `mika_phone` 增加适配。Vetro 使用 PolyForm Noncommercial 许可证，正式分发需先确认适用范围。
- 通过标准是两轮各 10 分钟，主屏保持在其他 App，来宾持续出新帧并完成点击、输入和读回。两款当前都未通过，其原生嵌入尚未实现。
