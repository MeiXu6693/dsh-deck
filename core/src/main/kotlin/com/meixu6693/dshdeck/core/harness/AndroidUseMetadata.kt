package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Trusted Android window geometry exposed to DSH Android Use v1. */
data class AndroidUseBounds(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("x", x); put("y", y); put("width", width); put("height", height)
    }

    companion object {
        fun parse(value: JsonObject?): AndroidUseBounds? {
            if (value == null) return null
            val x = (value["x"] as? JsonPrimitive)?.intOrNull ?: return null
            val y = (value["y"] as? JsonPrimitive)?.intOrNull ?: return null
            val width = (value["width"] as? JsonPrimitive)?.intOrNull ?: return null
            val height = (value["height"] as? JsonPrimitive)?.intOrNull ?: return null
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
    val displayInstance: String? = null,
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
        displayInstance?.let { put("displayInstance", it) }
    }

    /** Validate that a requested target belongs to this exact trusted window generation. */
    fun sameTarget(expected: AndroidUseMetadata, requireWindow: Boolean): Boolean {
        if (expected.packageName != packageName || expected.user != user) return false
        if (expected.displayId != displayId || displayId <= 0) return false
        if (expected.displayInstance != null && expected.displayInstance != displayInstance) return false
        if (!requireWindow) return expected.generation <= generation
        if (expected.generation != generation) return false
        if (expected.windowId != windowId) return false
        if (expected.displayWidth != displayWidth || expected.displayHeight != displayHeight) return false
        return expected.bounds == bounds
    }

    fun sameReadTarget(expected: AndroidUseMetadata): Boolean {
        if (expected.packageName != packageName || expected.user != user) return false
        if (expected.displayId != displayId || displayId <= 0) return false
        if (expected.displayInstance != null && expected.displayInstance != displayInstance) return false
        if (expected.generation > generation) return false
        if (expected.generation == generation) {
            if (expected.windowId != windowId) return false
            if (expected.displayWidth != displayWidth || expected.displayHeight != displayHeight) return false
            if (expected.bounds != bounds) return false
        }
        return true
    }

    companion object {
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+$")

        /** Parse and validate an untrusted `_meta.androidUse` expectation. Null means absent or malformed. */
        fun parseRequest(value: JsonObject?): AndroidUseMetadata? {
            if (value == null) return null
            val pkg = (value["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (!PACKAGE.matches(pkg)) return null
            val user = (value["user"] as? JsonPrimitive)?.intOrNull ?: return null
            val displayId = (value["displayId"] as? JsonPrimitive)?.intOrNull ?: return null
            val generation = (value["generation"] as? JsonPrimitive)?.longOrNull ?: return null
            val windowId = (value["windowId"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val displayWidth = (value["displayWidth"] as? JsonPrimitive)?.intOrNull ?: return null
            val displayHeight = (value["displayHeight"] as? JsonPrimitive)?.intOrNull ?: return null
            val bounds = AndroidUseBounds.parse(value["bounds"] as? JsonObject) ?: return null
            val instance = (value["displayInstance"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (user < 0 || displayId <= 0 || generation < 0) return null
            if (windowId.isEmpty() || windowId.length > 200) return null
            if (displayWidth < 2 || displayHeight < 2) return null
            if (bounds.x > displayWidth - bounds.width || bounds.y > displayHeight - bounds.height) return null
            if (instance != null && (instance.isEmpty() || instance.length > 200)) return null
            return AndroidUseMetadata(pkg, user, displayId, generation, windowId, displayWidth, displayHeight, bounds, instance)
        }
    }
}
