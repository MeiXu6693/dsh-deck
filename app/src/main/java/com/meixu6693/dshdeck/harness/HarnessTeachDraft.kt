package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.R

/** Drafts with Harness's model provider through a text-only call with no tool execution. */
internal object HarnessTeachDraft {
    suspend fun generate(context: Context, trace: String, observations: String): String {
        val access = HarnessAccess.open(context)
        val configuration = access.configuration
        val input = if (observations.length <= 15_000) observations
            else observations.take(12_000) + "\n[部分动作记录已截断]\n" + observations.takeLast(3_000)
        return HarnessSdkSessionHost.get(context).withControl(access.sandbox, configuration) { control ->
            val catalog = HarnessProviderCatalog.load(control)
            val provider = configuration.model?.let { configuration.provider.route } ?: catalog.default?.provider
                ?: error(context.getString(R.string.harness_schedule_provider_needed))
            val model = configuration.model ?: catalog.default?.model
                ?: error(context.getString(R.string.harness_schedule_provider_needed))
            control.draftSkill(trace, provider, model, input)
        }
    }
}
