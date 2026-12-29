package com.meixu6693.dshdeck.core.cap.sandbox

import com.meixu6693.dshdeck.core.capability.Capability
import com.meixu6693.dshdeck.core.capability.CapabilityKey
import com.meixu6693.dshdeck.core.capability.CapabilityStatus
import com.meixu6693.dshdeck.core.safety.guard.OffScreenGuard
import com.meixu6693.dshdeck.core.tool.AgentTool
import com.meixu6693.dshdeck.core.tool.ToolContext
import com.meixu6693.dshdeck.core.workspace.SandboxPaths

/**
 * Linux 沙箱:命令和工作区文件。设备支持时提供工具(运行环境没准备好时工具调用会等它);
 * 不是屏幕操作,不过锁屏关卡,也不进屏幕守卫,由 [SandboxGuard] 另管。
 */
internal class SandboxCapability(
    private val port: SandboxPort?,
    /** 本次任务的工作区(对话 ID 或 `p:<projectId>`)。 */
    private val workspace: () -> String,
    visionEnabled: Boolean,
    onCommand: (String) -> Unit,
    onProgress: (String) -> Unit,
    onPreparing: () -> Unit,
    folderAccess: Boolean = false,
    /** 这个任务里沙箱命令累计最多跑多久(设置 › 干活时的档位);默认 30 分钟。 */
    private val budgetMs: Long = SANDBOX_BUDGET_MS,
    folderFileImporter: FolderFileImporter? = null,
    private val folderTools: List<AgentTool> = emptyList(),
) : Capability {
    override val id = SANDBOX

    val runner = port?.let { SandboxTools(it, workspace, visionEnabled, onCommand = onCommand, onProgress = onProgress, onPreparing = onPreparing, folderAccess = folderAccess, folderFileImporter = folderFileImporter) }

    /** 设备支持沙箱(工具已提供,可能还在准备)。 */
    fun available(): Boolean = runner?.available() == true

    override val folds = true

    override fun status(): CapabilityStatus = when (val s = port?.status()) {
        null -> CapabilityStatus.Unavailable("no sandbox")
        is SandboxStatus.Ready -> CapabilityStatus.Available
        is SandboxStatus.NotInstalled -> CapabilityStatus.Degraded("not installed")
        is SandboxStatus.Installing -> CapabilityStatus.Degraded(s.step)
        is SandboxStatus.Unsupported -> CapabilityStatus.Unavailable(s.reason)
        is SandboxStatus.Broken -> CapabilityStatus.Unavailable(s.reason)
    }

    override fun tools(): List<AgentTool> = if (runner?.foldersAvailable == true) SandboxGroup.tools + folderTools else SandboxGroup.tools

    /** 这次的话带着工作区里的文件(附件一行写着 /workspace/ 下的路径):开局就展开沙箱一组。 */
    override fun preload(task: String): Boolean = available() && "${SandboxPaths.WORKSPACE}/" in task

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    override fun guard(): OffScreenGuard = SandboxGuard(budgetMs)

    companion object {
        val KEY = CapabilityKey<SandboxCapability>(SANDBOX)
    }
}

/** 本任务的沙箱执行;没有沙箱为 null。 */
internal val ToolContext.sandboxRunner: SandboxTools? get() = this[SandboxCapability.KEY]?.runner

internal fun ToolContext.sandboxAvailable(): Boolean = this[SandboxCapability.KEY]?.available() == true
