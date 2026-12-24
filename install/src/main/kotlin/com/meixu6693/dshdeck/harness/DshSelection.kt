package com.meixu6693.dshdeck.harness

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The installation belongs to this exact store generation. A prepared base alone is never DSH. */
data class DshSelection(
    val generation: String,
    val id: String,
    val identity: HarnessRuntimeIdentity,
    val recipeSha256: String? = null,
) {
    init {
        rootFor(id)
        require(recipeSha256 == null || recipeSha256.matches(Regex("[a-f0-9]{64}")))
        require(identity.payloadSha256.matches(Regex("[a-f0-9]{64}")))
        require(identity.version.matches(DshInstall.version))
    }

    val root get() = rootFor(id)

    fun save(file: File) {
        val value = buildJsonObject {
            put("generation", generation)
            put("id", id)
            put("version", identity.version)
            put("sha256", identity.payloadSha256)
            recipeSha256?.let { put("recipe", it) }
            put("channel", identity.channel.tag)
        }
        val tmp = Files.createTempFile(file.parentFile.toPath(), "dsh-", ".tmp")
        try {
            tmp.toFile().outputStream().use { out ->
                out.write(value.toString().toByteArray())
                out.fd.sync()
            }
            Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    companion object {
        fun rootFor(id: String): String {
            require(id.matches(Regex("[a-f0-9]{32}")))
            return "/opt/deck-releases/$id"
        }

        fun load(file: File, generation: String): DshSelection? = runCatching {
            if (!Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) || file.length() !in 1L..2048L) return null
            val row = Json.parseToJsonElement(file.readText()).jsonObject
            fun field(name: String) = row.getValue(name).jsonPrimitive.content
            if (generation != field("generation")) return null
            DshSelection(generation, field("id"), HarnessRuntimeIdentity(
                field("version"), field("sha256"), checkNotNull(HarnessChannel.fromTag(field("channel"))),
            ), row["recipe"]?.jsonPrimitive?.content)
        }.getOrNull()
    }
}
