# Android 单 APK 运行环境

构建前在仓库根目录执行 `bash tools/appine/fetch.sh`。脚本下载固定版本的构建资源，按 `app/src/main/assets/appine/MANIFEST.json` 校验字节数和 SHA-256，再生成 Android 打包输入。离线构建和对应源码见 [Appine 构建说明](../appine/README.md)。

- 原生库 libappine.so 提供上游 Appine 的公开接口，支持 arm64-v8a。
- 选择通道后，手机从 Alpine 官方源下载清单指定的 minirootfs，校验后导入临时目录。init.sh 调用 apk 安装 Node 26、Git、gh、ripgrep、Python、Pillow 和 pypdf。清单固定 Node 主版本与 ABI，补丁版本随仓库更新。
- 环境自检通过后才下载 npm 11.21.3 并核对 SHA-512。已验证的 0.1.97 环境可以直接复用。
- npm 在 Appine 中一次安装所选通道的 DSH、dsh-deck-bridge 组合包、pnpm 11.29.0 和 Koffi 3.1.3。版本、原生模块及 Web 配置检查通过后，应用才切换到新目录。安装期间请保持应用在前台。
