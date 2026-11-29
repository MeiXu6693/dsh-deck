package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.core.agent.ExternalAgent
import com.wangzan101.mika.core.agent.ExternalTurn
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class HarnessAgent(
    private val context: Context,
    private val conversation: String,
    private val runtime: File?,
    private val workspace: WorkspaceKey,
) : ExternalAgent {
    override suspend fun run(turn: ExternalTurn): TaskState = withContext(Dispatchers.IO) {
        if (runtime == null) return@withContext TaskState.Failed("Import a signed Harness runtime first.", FailKind.Environment)
        val access = try {
            HarnessAccess.open(context, runtime)
        } catch (failure: IllegalStateException) {
            return@withContext TaskState.Failed(failure.message.orEmpty(), FailKind.Environment)
        }

        val dirs = SandboxDirs(context)
        val project = dirs.workspace(workspace)
        dirs.tree.shared {
            Files.createDirectories(project.toPath())
            check(Files.isDirectory(project.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Harness workspace is unavailable" }
        }
        val session = HarnessConversationLinks(context).session(conversation, workspace) ?: harnessSessionId(conversation, workspace)
        val lesson = if (BuildConfig.HARNESS_PRODUCT && recentLesson.containsMatchIn(turn.prompt)) {
            (context.applicationContext as? MikaApp)?.teach?.savedSkillFor(workspace)
        } else null
        val submitted = lesson?.let { name ->
            object : ExternalTurn by turn {
                override val prompt = turn.prompt + "\n\n" + context.getString(R.string.harness_teach_use_prompt, name)
            }
        } ?: turn
        val result = HarnessSdkSessionHost.get(context).run(
            access.sandbox, access.configuration,
            workspace.wire, "/workspace/${project.name}", session, submitted,
        )
        // 这一轮把 DSH 跑起来了：之前没同步成功的归档 / 置顶顺手补一遍（不挡任务结束）。
        (context.applicationContext as? MikaApp)?.let { app ->
            app.appScope.launch { HarnessSessionSync.flush(context) }
        }
        result
    }

    private companion object {
        val recentLesson = Regex("按刚(?:刚|才)?教的(?:流程|步骤|方法)|(?:use|follow) the (?:skill|steps|workflow) I just taught",
            RegexOption.IGNORE_CASE)
    }
}
