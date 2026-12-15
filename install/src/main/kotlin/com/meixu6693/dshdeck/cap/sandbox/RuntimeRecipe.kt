package com.meixu6693.dshdeck.cap.sandbox

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The APK provides data only. Package arguments must never be interpreted as apk options. */
class RuntimeRecipe private constructor(
    val mirrors: List<String>,
    val path: String,
    val packages: List<String>,
) {
    companion object {
        fun parse(text: String): RuntimeRecipe {
            val document = Json.parseToJsonElement(text).jsonObject
            require(document.getValue("schema").jsonPrimitive.content == "2")
            fun strings(key: String) = document.getValue(key).jsonArray.map { it.jsonPrimitive.content }
            val mirrors = strings("mirrors")
            require(mirrors.isNotEmpty() && mirrors.distinct() == mirrors)
            for (source in mirrors) {
                val uri = URI.create(source)
                require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null)
                require(uri.rawQuery == null && uri.rawFragment == null && uri.normalize() == uri)
            }
            val path = document.getValue("rootfs").jsonObject.getValue("path").jsonPrimitive.content
            require(path.matches(Regex("""releases/aarch64/alpine-minirootfs-\d+\.\d+\.\d+-aarch64\.tar\.gz""")))
            val packages = strings("packages")
            require("nodejs~26" in packages)
            require(packages.all { it.matches(Regex("[a-z0-9][a-z0-9+~.-]*")) &&
                it.substringBefore('~') !in setOf("npm", "pnpm", "dsh", "koffi") })
            return RuntimeRecipe(mirrors, path, packages)
        }
    }
}
