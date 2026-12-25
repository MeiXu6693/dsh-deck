package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }

/** The selected display and visible application rectangle measured by Android. */
data class AndroidUseBounds(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("x", x); put("y", y); put("width", width); put("height", height)
    }

    companion object {
        fun parse(value: JsonObject?): AndroidUseBounds? {
            if (value == null) return null
            val x = value.number("x")?.intOrNull ?: return null
            val y = value.number("y")?.intOrNull ?: return null
            val width = value.number("width")?.intOrNull ?: return null
            val height = value.number("height")?.intOrNull ?: return null
            if (x < 0 || y < 0 || width <= 0 || height <= 0) return null
            return AndroidUseBounds(x, y, width, height)
        }
    }
}

data class AndroidUseMetadata(
    val packageName: String,
    val user: Int,
    val displayId: Int,
    val generation: Long,
    val windowId: String,
    val displayWidth: Int,
    val displayHeight: Int,
    val bounds: AndroidUseBounds,
    val displayInstance: String,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        put("user", user)
        put("displayId", displayId)
        put("generation", generation)
        put("windowId", windowId)
        put("displayWidth", displayWidth)
        put("displayHeight", displayHeight)
        put("bounds", bounds.toJson())
        put("displayInstance", displayInstance)
    }

    internal fun validDisplay() = displayId > 0 || (displayId == 0 && MAIN_INSTANCE.matches(displayInstance))

    fun sameTarget(expected: AndroidUseMetadata, requireWindow: Boolean): Boolean {
        if (!validDisplay()) return false
        if (requireWindow) return this == expected
        return expected.packageName == packageName && expected.user == user &&
            expected.displayId == displayId && expected.displayInstance == displayInstance &&
            expected.generation <= generation
    }

    /** A read may follow a newer activity on the same display. Same-generation geometry must match. */
    fun sameReadTarget(expected: AndroidUseMetadata): Boolean =
        sameTarget(expected, requireWindow = expected.generation == generation)

    companion object {
        private val MAIN_INSTANCE = Regex("main:0:gen:[0-9]+")
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+$")

        /** Parse and validate an untrusted `_meta.androidUse` expectation. Null means absent or malformed. */
        fun parseRequest(value: JsonObject?): AndroidUseMetadata? {
            if (value == null) return null
            val pkg = (value["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (!PACKAGE.matches(pkg)) return null
            val user = value.number("user")?.intOrNull ?: return null
            val displayId = value.number("displayId")?.intOrNull ?: return null
            val generation = value.number("generation")?.longOrNull ?: return null
            val windowId = (value["windowId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val displayWidth = value.number("displayWidth")?.intOrNull ?: return null
            val displayHeight = value.number("displayHeight")?.intOrNull ?: return null
            val bounds = AndroidUseBounds.parse(value["bounds"] as? JsonObject) ?: return null
            val instance = (value["displayInstance"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (user < 0 || generation < 0) return null
            if (windowId.isBlank() || windowId.length > 200) return null
            if (displayWidth < 2 || displayHeight < 2) return null
            if (bounds.x > displayWidth - bounds.width || bounds.y > displayHeight - bounds.height) return null
            if (instance.isNullOrBlank() || instance.length > 200) return null
            return AndroidUseMetadata(pkg, user, displayId, generation, windowId, displayWidth, displayHeight, bounds, instance).takeIf { it.validDisplay() }
        }
    }
}
