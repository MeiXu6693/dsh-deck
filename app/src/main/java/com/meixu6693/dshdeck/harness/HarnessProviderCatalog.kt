package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One credential's state: never the value, only whether it resolves and where from. */
internal data class ProviderCredential(
    val configured: Boolean,
    val source: String?,
    val writable: Boolean,
) {
    companion object {
        fun parse(element: JsonElement?): ProviderCredential? {
            val json = element as? JsonObject ?: return null
            return ProviderCredential(
                configured = json.wirePrimitive("configured")?.booleanOrNull == true,
                source = json.wirePrimitive("source")?.contentOrNull,
                writable = json.wirePrimitive("writable")?.booleanOrNull == true,
            )
        }
    }
}

internal data class ProviderModel(val id: String, val name: String)

/** One configurable provider route, joined from `llm.listProviders()` and `llm.listConfigurableProviders()`. */
internal data class ProviderRoute(
    val id: String,
    val name: String,
    val settingsNs: String,
    val settingsPath: List<String>,
    val active: Boolean,
    val routeConfigured: Boolean,
    val configured: Boolean,
    val removable: Boolean,
    val declared: Boolean,
    val authKind: String,
    val credentialRef: String?,
    val oauth: Boolean,
    val credential: ProviderCredential?,
    val baseURL: String?,
    val models: List<ProviderModel>,
    val error: String?,
) {
    /** Whether Android can finish authentication and calls for this route. */
    val usable: Boolean get() = authKind != "oauth"

    companion object {
        fun parse(json: JsonObject): ProviderRoute {
            val auth = json["auth"] as? JsonObject
            return ProviderRoute(
                id = json.wireString("id").orEmpty(),
                name = json.wireString("name") ?: json.wireString("id").orEmpty(),
                settingsNs = json.wireString("settingsNs").orEmpty(),
                settingsPath = json.wireStrings("settingsPath"),
                active = json.wireBoolean("active"),
                routeConfigured = json.wireBoolean("routeConfigured"),
                configured = json.wireBoolean("configured"),
                removable = json.wireBoolean("removable"),
                declared = json.wireBoolean("declared"),
                authKind = auth?.wireString("kind") ?: "none",
                credentialRef = auth?.wireString("credentialRef"),
                oauth = auth?.wireBoolean("oauth") == true,
                credential = ProviderCredential.parse(auth?.get("credential")),
                baseURL = json.wireString("baseURL"),
                models = (json["models"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map {
                    ProviderModel(it.wireString("id").orEmpty(), it.wireString("name") ?: it.wireString("id").orEmpty())
                }.orEmpty(),
                error = json.wireString("error"),
            )
        }
    }
}

internal data class ProviderExclusion(val id: String, val code: String)

internal data class ProviderDefault(
    val provider: String,
    val model: String,
    val reasoningEffort: String?,
) {
    companion object {
        fun parse(element: JsonElement?): ProviderDefault? {
            val json = element as? JsonObject ?: return null
            val provider = json.wireString("provider") ?: return null
            val model = json.wireString("model") ?: return null
            return ProviderDefault(provider, model, json.wireString("reasoningEffort"))
        }
    }
}

/** The live provider directory read from DSH: default model, usable routes, exclusions, namespace revisions. */
internal data class ProviderCatalog(
    val default: ProviderDefault?,
    val routes: List<ProviderRoute>,
    val excluded: List<ProviderExclusion>,
    val revisions: Map<String, Int>,
) {
    fun route(id: String): ProviderRoute? = routes.firstOrNull { it.id == id }

    companion object {
        fun parse(json: JsonObject): ProviderCatalog = ProviderCatalog(
            default = ProviderDefault.parse(json["default"]),
            routes = (json["routes"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map(ProviderRoute::parse).orEmpty(),
            excluded = (json["excluded"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map {
                ProviderExclusion(it.wireString("id").orEmpty(), it.wireString("code").orEmpty())
            }.orEmpty(),
            revisions = (json["revisions"] as? JsonObject)?.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.intOrNull?.let { key to it }
            }?.toMap().orEmpty(),
        )
    }
}

internal data class ProviderTestResult(
    val ok: Boolean,
    val provider: String,
    val model: String,
    val latencyMs: Long,
    val errorCode: String?,
    val errorMessage: String?,
) {
    companion object {
        fun parse(json: JsonObject): ProviderTestResult {
            val error = json["error"] as? JsonObject
            return ProviderTestResult(
                ok = json.wireBoolean("ok"),
                provider = json.wireString("provider").orEmpty(),
                model = json.wireString("model").orEmpty(),
                latencyMs = json.wirePrimitive("latencyMs")?.contentOrNull?.toLongOrNull() ?: 0L,
                errorCode = error?.wireString("code"),
                errorMessage = error?.wireString("message"),
            )
        }
    }
}

/** One sandbox mode as DSH advertises it, with Deck's own enforceability verdict. */
internal data class SandboxModeOption(
    val id: String,
    val available: Boolean,
    val reason: String?,
)

/** Deployment default and per-session sandbox mode read back from DSH. */
internal data class SandboxModeState(
    val mode: String,
    val defaultMode: String?,
    val source: String?,
    val modes: List<SandboxModeOption>,
    val saved: Boolean,
    val modesSource: String? = null,
) {
    companion object {
        fun parse(json: JsonObject): SandboxModeState = SandboxModeState(
            mode = json.wireString("mode").orEmpty(),
            defaultMode = json.wireString("defaultMode"),
            source = json.wireString("source"),
            modes = (json["modes"] as? JsonArray)?.mapNotNull(::parseMode).orEmpty(),
            saved = json.wireBoolean("saved"),
            modesSource = json.wireString("modesSource"),
        )

        /** New hosts answer with objects; older ones answer with plain mode ids. */
        private fun parseMode(element: JsonElement): SandboxModeOption? = when (element) {
            is JsonPrimitive -> element.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { SandboxModeOption(it, available = true, reason = null) }
            is JsonObject -> element.wireString("id")
                ?.takeIf { it.isNotEmpty() }
                ?.let { id ->
                    SandboxModeOption(
                        id = id,
                        available = (element["available"] as? JsonPrimitive)?.booleanOrNull ?: true,
                        reason = element.wireString("reason"),
                    )
                }
            else -> null
        }
    }
}

/** Reads the provider/sandbox surface from the SDK host; every field is DSH's own state. */
internal object HarnessProviderCatalog {
    suspend fun load(control: HarnessHostControl): ProviderCatalog = ProviderCatalog.parse(control.providerCatalog())

    suspend fun defaultSandboxMode(control: HarnessHostControl): SandboxModeState =
        SandboxModeState.parse(control.defaultSandboxMode())

    suspend fun setDefaultSandboxMode(control: HarnessHostControl, mode: String): SandboxModeState =
        SandboxModeState.parse(control.setDefaultSandboxMode(mode))

    suspend fun sessionSandboxMode(control: HarnessHostControl, sessionId: String): SandboxModeState =
        SandboxModeState.parse(control.sessionSandboxMode(sessionId))

    suspend fun setSessionSandboxMode(control: HarnessHostControl, sessionId: String, mode: String): SandboxModeState =
        SandboxModeState.parse(control.setSessionSandboxMode(sessionId, mode))
}

// ---------------------------------------------------------------------------
// Small JSON projections shared by the catalog readers.

internal fun JsonObject.wirePrimitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

internal fun JsonObject.wireString(key: String): String? = wirePrimitive(key)?.contentOrNull

internal fun JsonObject.wireBoolean(key: String): Boolean = wirePrimitive(key)?.booleanOrNull == true

internal fun JsonObject.wireInt(key: String): Int? = wirePrimitive(key)?.intOrNull

internal fun JsonObject.wireStrings(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()


