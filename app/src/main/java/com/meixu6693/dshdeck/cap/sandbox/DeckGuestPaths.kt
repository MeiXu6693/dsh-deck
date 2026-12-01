package com.meixu6693.dshdeck.cap.sandbox

/** 一个 guest 挂载点:guest 前缀 → Android 目录。和 ProcRunner 里 PRoot 的 -b 保持同一张表。 */
internal data class DeckMount(val guest: String, val host: java.io.File)

/**
 * guest 路径到 Android 路径的翻译。
 *
 * sandbox socket 在 Android 世界执行命令,agent 给的又是 guest 路径(/opt/deck-harness、/workspace 等),
 * 统一执行面必须先把这些路径翻成真实路径,否则 rg/git/node 全部找不到。
 */
internal object DeckGuestPaths {
    /** 长前缀优先;只接受精确匹配或 guest + "/" 前缀。不在任何挂载点内返回 null。 */
    fun translate(path: String, mounts: List<DeckMount>): String? {
        if (path.isEmpty() || path[0] != '/') return null
        var best: DeckMount? = null
        for (mount in mounts) {
            if (mount.guest.isEmpty() || mount.guest[0] != '/') continue
            val exact = path == mount.guest
            val nested = path.startsWith(mount.guest + "/")
            if (!exact && !nested) continue
            val current = best
            if (current == null || mount.guest.length > current.guest.length) best = mount
        }
        val hit = best ?: return null
        return if (path == hit.guest) hit.host.path else hit.host.path + path.substring(hit.guest.length)
    }

    /** 只翻译绝对路径参数;有一个绝对参数映射不了就整体返回 null,调用方按不可执行处理。 */
    fun translateArgv(argv: List<String>, mounts: List<DeckMount>): List<String>? {
        val out = ArrayList<String>(argv.size)
        for (arg in argv) {
            if (arg.startsWith("/")) {
                val translated = translate(arg, mounts) ?: return null
                out += translated
            } else {
                out += arg
            }
        }
        return out
    }
}
