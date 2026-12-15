# Android 单 APK 运行环境

构建前在仓库根目录执行 `bash tools/appine/fetch.sh`。脚本下载固定版本的构建资源，按 `tools/appine/manifest.json` 校验字节数和 SHA-256，再生成 Android 打包输入。离线构建和对应源码见 [Appine 构建说明](../appine/README.md)。

- 原生库 libappine.so 提供上游 Appine 的公开接口，支持 arm64-v8a。
- 运行镜像 rootfs.tar.gz 包含 Alpine Linux 3.22.7、Node.js 26.15.0、DSH 0.2.2-rc.5 和 Koffi 3.1.3。打包时使用 rootfs.tgz 文件名，以保留原始压缩内容。
- 包管理器来自仓库中的 `app/src/main/assets/harness/pnpm.zip`，版本为 11.29.0。

首次启动会将镜像导入应用私有目录并自检。镜像包含 Git、gh、ripgrep、Python 3、Pillow、pypdf、npm 和 DSH 插件。
