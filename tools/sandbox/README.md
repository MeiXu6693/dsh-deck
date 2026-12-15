# 沙箱运行环境（Appine 单 APK）

本交付把运行时从旧 PRoot/bionic 方案切换为固定上游 Appine 单 APK 方案:
- `app/src/main/jniLibs/arm64-v8a/libappine.so`:固定输入的上游 Appine 公开接口库。
- `app/src/main/assets/appine/rootfs.tgz`:固定输入的 Linux arm64 musl 根文件系统(Alpine 3.22.7,含 Node 26.15.0、
  DSH 0.2.2-rc.5、Koffi 3.1.3 musl 模块)。
- `app/src/main/assets/harness/pnpm.zip`:固定输入的 pnpm 11.29.0。

资产位置和校验值见 tools/appine/manifest.json。先按固定输入生成镜像，再用 tools/appine/prepare-runtime.py 校验和复制资源。
APK 使用 .tgz 后缀，避免 Android 在打包时自动解压 .gz。首次启动通过 Appine importRootfs 导入私有 store，并执行 Node 和 Koffi 自检。
镜像包含 Git、gh、ripgrep、Python 3、Pillow、pypdf、npm 和 DSH 插件。构建与对应源码见 [Appine 说明](../appine/README.md)。
