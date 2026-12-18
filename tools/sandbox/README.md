# Android 单 APK 运行环境

构建前在仓库根目录执行 `bash tools/appine/fetch.sh`。脚本下载固定版本的构建资源，按 `app/src/main/assets/appine/MANIFEST.json` 校验字节数和 SHA-256，再生成 Android 打包输入。离线构建和对应源码见 [Appine 构建说明](../appine/README.md)。

- 原生库 libappine.so 提供上游 Appine 的公开接口，支持 arm64-v8a。
- 0.1.105 需要全新安装。卸载会删除应用私有数据，请先备份重要内容。没有从旧环境迁移数据的步骤。
- 选择通道后才下载 Debian 13 ARM64 和 Node.js 26.15.0。两者分别并行探测 HTTPS 候选地址，校验清单中的长度和 SHA-256。APK 内不含根文件系统、Node 或 npm 包。
- 系统工具由 init.sh 安装。分别探测主仓库和安全仓库，按同一站点配对选源。下载失败时依次切换，APT 校验 Debian 仓库签名，下载完成才离线安装。glibc、Node ABI 147、Python 模块和 bubblewrap 隔离自检通过后才启用环境。
- 环境自检通过后下载 npm 11.21.3 并核对 SHA-512，优先使用 npmmirror，失败时回到官方 npm 仓库。
- npm 在 Appine 中一次安装所选通道的 DSH、dsh-deck-bridge 组合包、pnpm 11.29.0 和 Koffi 3.1.3。版本、原生模块及 Web 配置检查通过后，应用才切换到新目录。安装期间请保持应用在前台。
