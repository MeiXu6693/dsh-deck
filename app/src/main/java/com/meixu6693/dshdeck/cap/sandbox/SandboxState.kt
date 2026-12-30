package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import android.content.Context
import android.os.Build
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

enum class InstallStep { Check, Extract, Configure, Done }

/**
 * 沙箱状态。安装进度记在 `files/sandbox/state.json`(重置时随整个目录删掉);
 * 联网开关是用户设置,记在 `files/sandbox-settings.json`,重置后保留。
 *
 * 安装完成后还需核实存储目录和标记文件。中断的安装会报告 Broken，
 * 下次从记录的那一步之后继续。
 */
class SandboxState internal constructor(
    private val dirs: SandboxDirs,
    private val settingsFile: File,
    private val abis: () -> List<String>,
    /** Runtime manifests available to this build. */
    private val availableAssets: Set<String> = setOf(BundledRuntime.ASSET),
    private val currentImage: (BundledRuntime.Installed) -> Boolean = BundledRuntime::isCurrent,
    onSyncNotice: ((String) -> Unit)? = null,
    onOverflow: ((Int) -> Unit)? = null,
) {
    constructor(context: Context) : this(
        SandboxDirs(context), File(context.filesDir, "sandbox-settings.json"), { Build.SUPPORTED_ABIS.toList() },
        Companion.bundledAssets(context),
        onSyncNotice = { message -> notifyWorkspace(context, message) },
        onOverflow = { count -> notifyWorkspace(context, "工作区有 $count 个文件超出同步上限，已保留在原处，未同步到运行环境。") },
    )

    internal val workspace by lazy { SandboxWorkspace(dirs, SharedGuestRuntime, onSyncNotice, onOverflow) }

    private val recordFile get() = File(dirs.root, "state.json")

    /** 当前设备的那套运行环境;ABI 不受支持或包缺这套资产时为 null(状态一律 Unsupported)。 */
    private val runtime: BundledRuntime.Variant? by lazy {
        BundledRuntime.forAbis(abis())?.takeIf { it.asset in availableAssets }
    }

    private var installing: SandboxStatus.Installing? = null
    private val _status = MutableStateFlow(read())
    val status: StateFlow<SandboxStatus> = _status.asStateFlow()

    /** Network permission for the local runtime. */
    var networkAllowed: Boolean
        get() = settings()["networkAllowed"]?.jsonPrimitive?.booleanOrNull ?: true
        set(value) { putSetting("networkAllowed", JsonPrimitive(value)); refresh() }

    /** 断网过滤器装不上时的原因(启动器自检得出);不挡安装,但断网时命令会被拒绝。 */
    val isolationIssue: String? get() = (record()["isolationIssue"] as? JsonPrimitive)?.contentOrNull

    val installedVersion: String? get() = (record()["version"] as? JsonPrimitive)?.contentOrNull
    internal val hasFailure: Boolean get() = "broken" in record()

    @Synchronized
    fun completedStep(): InstallStep? =
        (record()["completedStep"] as? JsonPrimitive)?.contentOrNull?.let { name ->
            // Older Janux builds recorded an extra step after Configure and before publication.
            if (name == "Skills") InstallStep.Configure else InstallStep.entries.firstOrNull { it.name == name }
        }

    /** 记下「完成到 [s]」并清掉上次的失败原因;Done 时写版本与完成时间。 */
    @Synchronized
    fun markStep(s: InstallStep) = markStep(s, null)

    @Synchronized
    internal fun markStep(s: InstallStep, version: String?) {
        val r = record().toMutableMap()
        r["completedStep"] = JsonPrimitive(s.name)
        r.remove("broken")
        if (s == InstallStep.Done) {
            version?.let { r["version"] = JsonPrimitive(it) }
            r["doneAt"] = JsonPrimitive(System.currentTimeMillis())
            installing = null
        }
        writeJson(recordFile, JsonObject(r))
        refresh()
    }

    @Synchronized
    internal fun installing(step: String, percent: Int) {
        installing = SandboxStatus.Installing(percent, step)
        refresh()
    }

    @Synchronized
    internal fun markBroken(reason: String) {
        installing = null
        writeJson(recordFile, JsonObject(record() + ("broken" to JsonPrimitive(reason))))
        refresh()
    }

    @Synchronized
    internal fun recordIsolation(issue: String?) {
        val r = record().toMutableMap()
        if (issue == null) r.remove("isolationIssue") else r["isolationIssue"] = JsonPrimitive(issue)
        writeJson(recordFile, JsonObject(r))
    }

    /** Invalidate the authoritative receipt before deleting progress or any part of the store. */
    @Synchronized
    internal fun resetting() {
        Files.deleteIfExists(File(dirs.root, "import-rootfs.sha256").toPath())
        Files.deleteIfExists(File(dirs.root, "runtime-installed.json").toPath())
        Files.deleteIfExists(recordFile.toPath())
        installing(tr(R.string.sandbox_resetting), 0)
    }

    /** 安装或重置结束(不论成败):撤掉进行中的状态,按记录重新算。 */
    @Synchronized
    internal fun cleared() {
        installing = null
        refresh()
    }

    @Synchronized
    fun refresh() { _status.value = read() }

    private fun read(): SandboxStatus {
        if (runtime == null) return SandboxStatus.Unsupported(tr(R.string.install_unsupported))
        installing?.let { return it }
        val r = record()
        val step = (r["completedStep"] as? JsonPrimitive)?.contentOrNull
        val broken = (r["broken"] as? JsonPrimitive)?.contentOrNull
        val installed = BundledRuntime.compatibleReceipt(dirs.root)
        // A published store outlives state.json. Never infer completion from an unfinished step.
        val noProgress = "completedStep" !in r &&
            !Files.exists(File(dirs.root, "import-rootfs.sha256").toPath(), LinkOption.NOFOLLOW_LINKS)
        val completed = step == InstallStep.Done.name &&
            (r["version"] as? JsonPrimitive)?.contentOrNull == installed?.version
        return when {
            "broken" in r -> SandboxStatus.Broken(broken ?: tr(R.string.sandbox_incomplete))
            installed != null && currentImage(installed) && (completed || noProgress) ->
                SandboxStatus.Ready(network = networkAllowed)
            "completedStep" in r && step != InstallStep.Done.name -> SandboxStatus.Broken(tr(R.string.sandbox_not_finished))
            step != null || Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.exists(File(dirs.root, "runtime-installed.json").toPath(), LinkOption.NOFOLLOW_LINKS) ->
                SandboxStatus.Broken(tr(R.string.sandbox_incomplete))
            else -> SandboxStatus.NotInstalled
        }
    }

    private fun record(): Map<String, JsonElement> = readJson(recordFile)
    private fun settings(): Map<String, JsonElement> = readJson(settingsFile)

    @Synchronized
    private fun putSetting(key: String, value: JsonPrimitive) = writeJson(settingsFile, JsonObject(settings() + (key to value)))

    companion object {
        private fun notifyWorkspace(context: Context, message: String) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context.applicationContext, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        /** 进程里那一份(App 给出):安装服务更新的状态,设置页与 Agent 看到的是同一份。 */
        fun get(context: Context): SandboxState = SandboxOwner.of(context).sandboxState

        /** APK 里真的带着的资产:缺的那套不登记,按 ABI 选到它时明确报 unsupported,不回退。 */
        private fun bundledAssets(context: Context): Set<String> =
            listOf(BundledRuntime.ASSET).filterTo(mutableSetOf()) { asset ->
                runCatching { context.assets.open(asset).close() }.isSuccess
            }

        private fun readJson(f: File): Map<String, JsonElement> {
            if (!Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyMap()
            return runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull() ?: emptyMap()
        }

        /** 先写临时文件再改名,写到一半被杀不会留下坏文件。 */
        private fun writeJson(f: File, o: JsonObject) {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            // 落盘后再改名:断电或被杀时要么是旧记录、要么是新记录
            java.io.FileOutputStream(tmp).use { out -> out.write(o.toString().toByteArray()); out.fd.sync() }
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
