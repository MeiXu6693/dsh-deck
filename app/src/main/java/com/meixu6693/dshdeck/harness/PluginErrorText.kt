package com.meixu6693.dshdeck.harness

/**
 * 插件操作失败时给一句话能看懂的原因。原始 pnpm 输出仍在 .plugin-manager/logs 里，
 * 界面只做归类，不把整段 stderr 贴出来。
 */
internal fun pluginErrorText(raw: String?): String {
    val text = raw?.takeIf { it.isNotBlank() } ?: return "操作失败"
    Regex("""No matching version found for (\S+)""").find(text)?.let { match ->
        return "插件依赖里有 registry 上不存在的版本（${match.groupValues[1]}）。更新到最新版 App 后重试。"
    }
    return when {
        text.contains("ERR_PNPM_NO_MATCHING_VERSION") -> "插件依赖里有 registry 上不存在的版本。更新到最新版 App 后重试。"
        text.contains("ERR_PNPM_NOT_FOUND") || text.contains("404") -> "registry 上没有这个包，检查包名或镜像后重试。"
        text.contains("ENOTFOUND") || text.contains("ETIMEDOUT") || text.contains("ECONNREFUSED") ||
            text.contains("socket hang up") -> "网络不可达：检查网络或镜像设置后重试。"
        text.contains("ERR_PNPM") -> "包管理器执行失败，完整日志见插件操作记录。"
        else -> text
    }
}