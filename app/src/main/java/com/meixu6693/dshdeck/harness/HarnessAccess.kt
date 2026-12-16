package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.settings.ProviderStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class HarnessAccess(
    val sandbox: AndroidSandbox,
    val configuration: HarnessSdkSessionHost.Configuration,
) {
    companion object {
        /**
         * [requireProvider] false only for the DSH Web shell: the web host configures its own
         * providers inside the page, so a fresh install can pick a channel and go straight in.
         * Scheduled tasks and native conversations keep requiring one here.
         */
        suspend fun open(
            context: Context,
            runtime: File? = null,
            requireProvider: Boolean = true,
            onRuntimeProgress: (Float) -> Unit = {},
        ): HarnessAccess {
            val settings = HarnessSettings(context)
            val providers = ProviderStore.get(context)
            val configured = settings.provider.configured(providers)
            if (requireProvider) {
                checkNotNull(configured) { context.getString(R.string.harness_schedule_provider_needed) }
            }
            val credentials = if (requireProvider) {
                checkNotNull(configured?.credentials(providers)) {
                    context.getString(R.string.harness_schedule_provider_needed)
                }
            } else {
                configured?.credentials(providers).orEmpty()
            }
            val preparing = RuntimePreparer.ensure(context, retryFailed = true)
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
            val installed = checkNotNull(runtime ?: HarnessRuntime(context).active()) {
                context.getString(R.string.harness_schedule_runtime_needed)
            }
            val configuration = HarnessSdkSessionHost.Configuration(
                installed, configured ?: HarnessProvider.Auto, credentials, settings.permissionMode,
                configured?.selectedModel(providers), settings.provider,
            )
            return HarnessAccess(sandbox, configuration)
        }
    }
}

internal fun harnessSessionId(conversation: String, workspace: WorkspaceKey): String =
    UUID.nameUUIDFromBytes("${workspace.wire}\u0000$conversation".encodeToByteArray()).toString()
