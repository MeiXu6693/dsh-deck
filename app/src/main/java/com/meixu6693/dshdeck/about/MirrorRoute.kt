package com.meixu6693.dshdeck.about

import com.meixu6693.dshdeck.core.net.DownloadMirror
import kotlinx.coroutines.CancellationException

/**
 * 所有需要镜像的资源都从这里取地址、按顺序重试。
 *
 * 以前每处下载各自拼镜像（发布目录一处、APK 一处、npm 一处），改一个镜像源要改三个地方。
 * 现在统一成两层：
 * 1. [candidates] 只负责「官方地址 + 镜像设置 -> 候选地址列表」；
 * 2. [first] 只负责「按顺序试，第一个成功的返回，全失败抛最后一个错误」。
 *
 * GitHub 资源用用户配置的前缀镜像。npm registry 走自己的镜像站。
 */
internal object MirrorRoute {
    enum class Policy {
        /** 只按更新设置里的镜像，官方兜底。 */
        Github,

        /** 首启等没有设置入口的场景：官方第一，预设镜像自动兜底。 */
        GithubFallback,

        /** npm registry：npmmirror 优先，官方 npm 兜底。 */
        Npm,

        /** Immutable NARs only. Channel snapshots may differ across mirrors. */
        NixStore,
    }

    const val NPM_OFFICIAL = DownloadMirror.NPM_OFFICIAL
    const val NPM_MIRROR = DownloadMirror.NPM_MIRROR

    fun candidates(
        official: String,
        settings: MirrorSettings = MirrorSettings.OFF,
        policy: Policy = Policy.Github,
    ): List<String> = when (policy) {
        Policy.Github -> UpdateMirrors.candidates(official, settings)
        Policy.GithubFallback -> UpdateMirrors.runtimeCandidates(official, settings)
        // 国内网络先走 npmmirror:官方 npm 直连经常几十秒起步。官方作为兜底。
        Policy.NixStore -> {
            val suffix = official.removePrefix(DownloadMirror.NIX_OFFICIAL + "/")
            if (suffix != official && suffix.matches(Regex("nar/[a-z0-9]{52}[.]nar[.](xz|zst|bz2)")))
                DownloadMirror.NIX_STORES.map { "$it/$suffix" }
            else listOf(official)
        }
        Policy.Npm -> swapBase(official, NPM_OFFICIAL, NPM_MIRROR).reversed()
    }.distinct()

    /** npm 安装阶段要传给 `--registry` 的地址，顺序即重试顺序。 */
    fun npmRegistries(): List<String> = DownloadMirror.NPM_REGISTRIES

    /** 只需要前缀的场景（探测函数自己拼 API / 页面地址）：空串表示直连。 */
    fun githubPrefixes(settings: MirrorSettings): List<String> = buildList {
        add("")
        if (settings.enabled) settings.mirrors.forEach { add(it.prefix) }
    }.distinct()

    /** 依次尝试；取消要原样抛，其它失败换下一个地址。 */
    suspend fun <T> first(candidates: List<String>, attempt: suspend (String) -> T): T {
        var failure: Throwable? = null
        for (candidate in candidates) {
            try {
                return attempt(candidate)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                failure = error
            }
        }
        throw failure ?: IllegalArgumentException("no candidate")
    }

    private fun swapBase(url: String, official: String, mirror: String): List<String> =
        if (url.startsWith(official)) listOf(url, mirror + url.removePrefix(official)) else listOf(url)
}
