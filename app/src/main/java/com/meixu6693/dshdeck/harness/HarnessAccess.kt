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
            runtime: File? = HarnessRuntime(context).active(),
            requireProvider: Boolean = true,
        ): HarnessAccess {
            val installed = checkNotNull(runtime) { context.getString(R.string.harness_schedule_runtime_needed) }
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
            RuntimePreparer.ensure(context, retryFailed = true)?.join()
            val sandbox = AndroidSandbox(context, SandboxState.get(context))
            check((sandbox.status() as? SandboxStatus.Ready)?.network == true) {
                context.getString(R.string.harness_schedule_network_needed)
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
