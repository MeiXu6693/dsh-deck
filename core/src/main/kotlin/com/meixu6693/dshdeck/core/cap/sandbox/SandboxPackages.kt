package com.meixu6693.dshdeck.core.cap.sandbox

/**
 * 运行环境里装的包:Python 与 Node,外加技能脚本清单里 `apk:` 需要的
 * (py3-pypdf:PDF 取字;py3-pillow 现在没有内置技能用到,包本身先留着),以及跟随手机时区所需的 tzdata。
 * 命令行:curl/unzip/zip/git/jq,加上 busybox 与常用写法有差异处补的 GNU coreutils/findutils/grep、
 * xz(tar -J)、file,以及 xdg-utils(含 file/xprop/xset 依赖;目前仓库里还没有调用点)。
 * 代码评审页要 gh(GitHub CLI)与 glab(GitLab CLI):forge 插件在宿主 PATH 上 spawn 它们。
 * 都在 Alpine 3.22 的 main/community 里,构建时装进自带的运行环境
 * (tools/sandbox/build-runtime.py 的 WANT 与此一致,BundledRuntimeTest 核对)。
 */
val SANDBOX_PACKAGES: List<String> = listOf(
    "python3", "nodejs", "npm", "py3-pillow", "py3-pypdf", "tzdata",
    "py3-pip", "py3-setuptools", "py3-wheel", "py3-packaging",
    "poppler-utils", "font-wqy-zenhei", "fontconfig",
    "curl", "wget", "unzip", "zip", "git", "openssh-client-default", "jq", "bash", "ripgrep", "xdg-utils",
    "coreutils", "findutils", "grep", "xz", "file",
    "github-cli", "glab",
)
