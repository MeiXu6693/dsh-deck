# 用电脑上的助手安装 Deck

简体中文 | [English](install-with-agent.en.md)

本文适用于用户已授权在指定 Android 设备上安装正式 APK 的情况。也可以让用户直接从 [Releases](https://github.com/MeiXu6693/dsh-deck/releases/latest) 下载安装，按[使用指南](README.md)完成首次启动。

## 核对设备和安装包

1. 确认用户指定的设备已授权调试，明确指定序列号。多台设备同时在线时不要自动选取。按 APK 清单核对系统版本和 `arm64-v8a` 支持。ADB 不可用时停在包验证阶段。
2. 使用同一个正式 Release 的 APK 和 `SHA256SUMS`。按[发布流程](../.github/workflows/release.yml)选择名称为 `Deck-Harness-<tag>-arm64.apk` 的唯一附件。核对文件名和完整 SHA-256，不能仅凭下载成功判断。
3. 用 [apksigner](https://developer.android.com/tools/apksigner) 验证签名，确认签名证书与可信发布来源相符。用 Android SDK 工具检查包名 `com.meixu6693.dshdeck`、版本和 ABI。默认发布证书指纹见[构建配置](../app/build.gradle.kts)。开发版、测试版与正式版分开处理。

```sh
apksigner verify --print-certs "$APK"
aapt2 dump badging "$APK"
```

## 安装与交接

在确认授权、目标和文件之后，用 [ADB](https://developer.android.com/tools/adb) 对这台设备安装。已有安装时先确认这是允许的升级。签名冲突、降级或存储不足时停止并告知用户。不得为继续安装而卸载、清数据或更改系统安全设置。

```sh
adb -s "$ANDROID_SERIAL" install -r "$APK"
adb -s "$ANDROID_SERIAL" shell pm path com.meixu6693.dshdeck
```

请用户在手机上打开 Deck、选择通道，等待运行环境准备完成并进入 DSH Web。用户自行配置模型和批准权限。通知、无障碍、无线调试与手机操作分别按实际需求开启，见[设置手机操作](setup-guide.md)。不要将账号凭据、配对码、设备标识或私人会话写入报告。

分别汇报安装包核对、安装、首次启动和实际功能的结果。没有看到的步骤标为未验证。
