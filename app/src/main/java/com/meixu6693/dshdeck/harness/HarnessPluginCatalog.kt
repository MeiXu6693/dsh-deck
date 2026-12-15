package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One live Loader entry with its effective state. */
internal data class ManagedPluginRow(
    val entryId: String,
    val moduleName: String,
    val title: String?,
    val enabled: Boolean,
    /** active | pending | loading | failed | unloading | disabled */
    val phase: String,
    val patchId: String?,
    val readOnlyReason: String?,
    val diagnostic: String?,
) {
    val mutable: Boolean get() = patchId != null && readOnlyReason == null

    companion object {
        fun parse(json: JsonObject): ManagedPluginRow = ManagedPluginRow(
            entryId = json.wireString("entryId").orEmpty(),
            moduleName = json.wireString("moduleName").orEmpty(),
            title = json.wireString("title"),
            enabled = json.wireBoolean("enabled"),
            phase = json.wireString("phase") ?: "disabled",
            patchId = json.wireString("patchId"),
            readOnlyReason = json.wireString("readOnlyReason"),
            diagnostic = json.wireString("diagnostic"),
        )
    }
}

/** One shipped, profile-installed, or on-demand bundle. */
internal data class ManagedBundleRow(
    val name: String,
    val version: String?,
    val title: String?,
    val official: Boolean,
    val availability: String?,
    val enabled: Boolean,
    val installed: Boolean,
    val removable: Boolean,
    val optional: Boolean,
    val update: String?,
    val source: String?,
    val readOnlyReason: String?,
    val description: String?,
    val errorCode: String?,
    val listedByDefault: Boolean,
    val hidden: Boolean,
    val rows: List<ManagedPluginRow>,
) {
    companion object {
        fun parse(json: JsonObject): ManagedBundleRow = ManagedBundleRow(
            name = json.wireString("name").orEmpty(),
            version = json.wireString("version"),
            title = json.wireString("title"),
            official = json.wireBoolean("official"),
            availability = json.wireString("availability"),
            enabled = json.wireBoolean("enabled"),
            installed = json.wireBoolean("installed"),
            removable = json.wireBoolean("removable"),
            optional = json.wireBoolean("optional"),
            update = json.wireString("update"),
            source = json.wireString("source"),
            readOnlyReason = json.wireString("readOnlyReason"),
            description = json.wireString("description"),
            errorCode = (json["error"] as? JsonObject)?.wireString("code"),
            listedByDefault = json["listedByDefault"] == null || json.wireBoolean("listedByDefault"),
            hidden = json.wireBoolean("hidden"),
            rows = (json["rows"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map(ManagedPluginRow::parse).orEmpty(),
        )
    }
}

internal data class PluginCounts(val active: Int, val failed: Int, val disabled: Int) {
    companion object {
        fun parse(json: JsonObject?): PluginCounts = PluginCounts(
            active = json?.wireInt("active") ?: 0,
            failed = json?.wireInt("failed") ?: 0,
            disabled = json?.wireInt("disabled") ?: 0,
        )
    }
}

internal data class PluginCatalog(
    val plugins: List<ManagedPluginRow>,
    val bundles: List<ManagedBundleRow>,
    val counts: PluginCounts,
) {
    companion object {
        fun parse(json: JsonObject): PluginCatalog = PluginCatalog(
            plugins = (json["plugins"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map(ManagedPluginRow::parse).orEmpty(),
            bundles = (json["bundles"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map(ManagedBundleRow::parse).orEmpty(),
            counts = PluginCounts.parse(json["counts"] as? JsonObject),
        )
    }
}

/**
 * One management change read back from DSH. `application` is DSH's own verdict:
 * `applied`, `restart-required`, `overridden`, `failed`, or `cancelled`.
 */
internal data class PluginChange(
    val changed: Boolean,
    val application: String,
    val restartReason: String?,
    val stage: String,
    val target: String,
    val enabled: Boolean?,
    val version: String?,
    val errorCode: String?,
    val errorDiagnostic: String?,
    /** pnpm's own classification, e.g. `pnpm-missing`, when the package run failed. */
    val packageKind: String?,
    val pendingBuilds: List<String>,
    val ok: Boolean,
    /** `package_manager_unavailable` when the runtime has no pnpm. */
    val failureCode: String?,
    val failureMessage: String?,
) {
    val restartRequired: Boolean get() = application == "restart-required"

    companion object {
        fun parse(json: JsonObject): PluginChange {
            val error = json["error"] as? JsonObject
            val failure = json["failure"] as? JsonObject
            val packageResult = json["packageResult"] as? JsonObject
            return PluginChange(
                changed = json.wireBoolean("changed"),
                application = json.wireString("application") ?: "failed",
                restartReason = json.wireString("restartReason"),
                stage = json.wireString("stage").orEmpty(),
                target = json.wireString("target").orEmpty(),
                enabled = json.wirePrimitive("enabled")?.contentOrNull?.toBooleanStrictOrNull(),
                version = json.wireString("version"),
                errorCode = error?.wireString("code"),
                errorDiagnostic = error?.wireString("diagnostic"),
                packageKind = packageResult?.wireString("kind"),
                pendingBuilds = json.wireStrings("pendingBuilds"),
                ok = json.wireBoolean("ok") || (json["ok"] == null && json.wireString("application") != "failed"),
                failureCode = failure?.wireString("code"),
                failureMessage = failure?.wireString("message"),
            )
        }
    }
}

internal data class MarketIndexRow(
    val url: String,
    val title: String?,
    val description: String?,
    val error: String?,
    val source: String,
) {
    companion object {
        fun parse(json: JsonObject): MarketIndexRow = MarketIndexRow(
            url = json.wireString("url").orEmpty(),
            title = (json["title"] as? JsonObject)?.wireString("zh") ?: (json["title"] as? JsonObject)?.wireString("en"),
            description = (json["description"] as? JsonObject)?.wireString("zh") ?: (json["description"] as? JsonObject)?.wireString("en"),
            error = json.wireString("error"),
            source = json.wireString("source") ?: "profile",
        )
    }
}

internal data class MarketCatalog(
    val indexes: List<MarketIndexRow>,
    /** True when the runtime itself ships no index source. */
    val shippedNone: Boolean,
    val note: String?,
) {
    companion object {
        fun parse(json: JsonObject): MarketCatalog = MarketCatalog(
            indexes = (json["indexes"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map(MarketIndexRow::parse).orEmpty(),
            shippedNone = (json["shipped"] as? JsonArray)?.isEmpty() != false,
            note = json.wireString("note"),
        )
    }
}

/** Reads plugin, bundle, and market-index state from the SDK host. */
internal object HarnessPluginCatalog {
    suspend fun load(control: HarnessHostControl): PluginCatalog = PluginCatalog.parse(control.pluginCatalog())

    suspend fun indexes(control: HarnessHostControl): MarketCatalog = MarketCatalog.parse(control.marketIndexes())

    suspend fun setPluginEnabled(control: HarnessHostControl, entryId: String, enabled: Boolean): PluginChange =
        PluginChange.parse(control.setPluginEnabled(entryId, enabled))

    suspend fun setBundleEnabled(control: HarnessHostControl, name: String, enabled: Boolean): PluginChange =
        PluginChange.parse(control.setBundleEnabled(name, enabled))

    suspend fun install(control: HarnessHostControl, spec: String): PluginChange =
        PluginChange.parse(control.installPlugin(spec))

    suspend fun remove(control: HarnessHostControl, name: String): PluginChange =
        PluginChange.parse(control.removePlugin(name))

    suspend fun update(control: HarnessHostControl, name: String, version: String): PluginChange =
        PluginChange.parse(control.updatePlugin(name, version)["result"] as? JsonObject ?: JsonObject(emptyMap()))

    suspend fun addIndex(control: HarnessHostControl, urls: List<String>): MarketCatalog =
        MarketCatalog.parse(control.setMarketIndexes(urls))
}
