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
        suspend fun open(context: Context, runtime: File? = HarnessRuntime(context).active()): HarnessAccess {
            val installed = checkNotNull(runtime) { context.getString(R.string.harness_schedule_runtime_needed) }
            val settings = HarnessSettings(context)
            val providers = ProviderStore.get(context)
            val provider = checkNotNull(settings.provider.configured(providers)) {
                context.getString(R.string.harness_schedule_provider_needed)
            }
            val credentials = checkNotNull(provider.credentials(providers)) {
                context.getString(R.string.harness_schedule_provider_needed)
            }
            RuntimePreparer.ensure(context, retryFailed = true)?.join()
            val sandbox = AndroidSandbox(context, SandboxState.get(context))
            check((sandbox.status() as? SandboxStatus.Ready)?.network == true) {
                context.getString(R.string.harness_schedule_network_needed)
            }
            val configuration = HarnessSdkSessionHost.Configuration(
                installed, provider, credentials, settings.permissionMode, provider.selectedModel(providers), settings.provider,
            )
            return HarnessAccess(sandbox, configuration)
        }
    }
}

internal fun harnessSessionId(conversation: String, workspace: WorkspaceKey): String =
    UUID.nameUUIDFromBytes("${workspace.wire}\u0000$conversation".encodeToByteArray()).toString()
