# 设备验证

[离线验证](../../docs/dev/README.md)不连接手机。这里的入口需要单独获得设备授权，会停止正在运行的开发版进程。请先结束任务、保存草稿，使用独立的开发包和配套测试包。发布包不参与。

## 准备

1. 使用同一提交的 `-PdevInstall` 产物，按[交付约定](../../docs/dev/delivery.md)核对来源、签名和摘要。安装和连接设备需要单独授权。脚本不会安装、配对、授予权限、清除数据或修改系统设置。
2. 在手机上完成通道选择和首次下载，进入 DSH Web。保留首次登记的插件配置。确认退出再打开仍能进入，记录通道、版本和异常。
3. 在有 Python 3.11+、ADB 和 Android SDK `apksigner` 的环境中，从仓库根目录运行。`ANDROID_SERIAL` 应为已授权的唯一目标。

```bash
python3 tools/device-probes/verify.py --serial "$ANDROID_SERIAL" runtime \
  app/build/outputs/apk/standard/debug/app-standard-debug.apk \
  app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk
```

[验证程序](verify.py)先对比已安装开发包和测试包的完整摘要，检查两份 APK 的签名和注册的测试目标，再运行[已安装环境测试](../../app/src/androidTest/java/com/meixu6693/dshdeck/cap/sandbox/JanuxRuntimeDeviceTest.kt)。测试覆盖离线工具、动态库、DSH 配置和插件登记。每个用例必须发出成功结果，数量与运行器汇总一致。

单独验证[工作区边界](../../app/src/androidTest/java/com/meixu6693/dshdeck/cap/sandbox/AndroidUseSandboxDeviceTest.kt)时，将 `runtime` 改为 `sandbox`。预留足够的空间以复制运行环境。此项使用隔离目录，不提交真实模型请求。

完成后重新打开开发版确认页面。人工检查连接、窗口变化、真实输入、系统权限、分享和语音时，按 [Development Status](../../docs/dev/development-status.md) 分项记录。设备未连接、用例跳过或验证中断都要保留为未验收。
