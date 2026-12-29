package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay

internal data class HarnessAccess(
    val sandbox: AndroidSandbox,
    val configuration: HarnessSdkSessionHost.Configuration,
) {
    companion object {
        /** Web configures providers in DSH_HOME. Both hosts resolve credentials inside DSH. */
        suspend fun sandbox(
            context: Context,
            onRuntimeProgress: (Float) -> Unit = {},
        ): AndroidSandbox {
            val preparing = RuntimePreparer.current
            if (preparing != null) {
                // 解包百分比每 120ms 采一次喂给启动页；job 结束照旧等它。
                while (preparing.isActive) {
                    RuntimePreparer.progress.value?.fraction?.let(onRuntimeProgress)
                    delay(120)
                }
                preparing.join()
            }
            val sandbox = AndroidSandbox(context, SandboxState.get(context))
            check((sandbox.status() as? SandboxStatus.Ready)?.network == true) {
                context.getString(R.string.harness_schedule_network_needed)
            }
            return sandbox
        }

        suspend fun open(context: Context, runtime: File? = null): HarnessAccess {
            val settings = HarnessSettings(context)
            val sandbox = sandbox(context)
            val installed = checkNotNull(runtime ?: HarnessRuntime(context).active()) {
                context.getString(R.string.harness_schedule_runtime_needed)
            }
            val configuration = HarnessSdkSessionHost.Configuration(installed, settings.permissionMode)
            return HarnessAccess(sandbox, configuration)
        }
    }
}

internal fun harnessSessionId(conversation: String, workspace: WorkspaceKey): String =
    UUID.nameUUIDFromBytes("${workspace.wire}\u0000$conversation".encodeToByteArray()).toString()
