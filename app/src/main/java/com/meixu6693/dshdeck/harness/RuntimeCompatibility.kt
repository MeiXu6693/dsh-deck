package com.meixu6693.dshdeck.harness

import android.content.Context
import android.content.res.AssetManager
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SharedGuestRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import java.util.UUID
import org.json.JSONObject

internal const val CUA_PRELOAD = "deck-cua-compat.cjs"

// node -e has no adjacent module directory. Give it and the Web preload the
// same self-contained script without resolving code from the user's profile.
internal fun AssetManager.bundleScript(entry: String): ByteArray =
    open("harness/deck-bundle-layout.cjs").use { it.readBytes() } + '\n'.code.toByte() +
        open(entry).use { it.readBytes() }

/** Run the Web preloader's read-only checks without entering the Web app or applying hooks. */
internal class RuntimeCompatibility(private val context: Context) {
    class Rejected(val verdict: Verdict) : IllegalStateException(verdict.message)

    data class Verdict(val status: String, val message: String) {
        val allowed get() = status == "ready" || status == "disabled" || status == "verify"
    }

    suspend fun inspect(
        root: String,
        version: String,
        preview: Boolean = false,
        staged: Boolean = false,
        integrity: String? = null,
        from: String? = null,
        target: String? = null,
        artifact: DshRegistry.Artifact? = null,
    ): Verdict = SandboxDirs(context).tree.shared {
        val store = SandboxDirs(context).rootfs
        val script = context.assets.bundleScript("harness/$CUA_PRELOAD").decodeToString()
        val request = JSONObject().put("version", version).put("preview", preview).put("integrity", integrity)
            .put("staged", staged)
        if (artifact != null && target != null) {
            val path = "/tmp/deck-" + UUID.randomUUID() + ".tgz"
            SharedGuestRuntime.writeFile(store, path, artifact.bytes, overwrite = false)
            request.put("archive", path).put("digest", artifact.digest).put("from", from).put("target", target)
        }
        val result = SharedGuestRuntime.run(
            store, listOf("/usr/bin/node", "-e", script, "deck-check-runtime", request.toString()), root,
            GuestEnvironment.base(network = false, extra = mapOf("DSH_HOME" to "/opt/deck-dsh-home")), 30_000,
        )
        check(!result.timedOut && result.exitCode == 0) { "运行环境检查进程失败" }
        val line = result.output.decodeToString().lineSequence().lastOrNull { it.startsWith("DECK_CHECK ") }
            ?: error("未收到运行环境检查结果")
        val response = JSONObject(line.removePrefix("DECK_CHECK "))
        val status = response.getString("status")
        val detail = when (status) {
            "ready", "disabled" -> ""
            "verify" -> "需下载候选环境核对关键文件，通过后才会切换"
            "seed" -> "候选环境的默认组合包清单缺失或与当前插件不一致"
            "registry" -> "无法核对组合包来源或版本，请检查 DSH 插件页"
            "layout" -> "Android Use 组件清单不完整或已停用，请在 DSH 插件页检查安装状态"
            "patch" -> "CUA 原文或补丁结果与声明不符"
            "reader" -> "客户端资源加载方式未适配"
            "module" -> "未找到匹配的 CUA 模块入口"
            "missing" -> "缺少运行环境或插件文件"
            "dependency" -> "运行环境缺少检查所需的依赖"
            "pending" -> "等待 Android Use 适配 DSH " + version
            "host" -> "Deck 缺少宿主能力 " + response.optString("capability")
            "node" -> "当前 Node.js 不满足组件要求"
            "split" -> "共享服务解析到不同实例或缺失，需重新准备环境"
            "changed" -> "组件已变化，请重新检查"
            "archive" -> "组合包内容与发布声明不符"
            else -> "无法验证插件来源、依赖或补丁目标"
        }
        val verdict = Verdict(status, detail)
        if (staged && (!verdict.allowed || status == "verify")) throw Rejected(verdict)
        verdict
    }
}
