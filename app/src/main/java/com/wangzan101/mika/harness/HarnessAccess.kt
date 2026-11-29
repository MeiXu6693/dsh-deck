package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.cap.sandbox.WorkspaceKey
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.settings.ProviderStore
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
