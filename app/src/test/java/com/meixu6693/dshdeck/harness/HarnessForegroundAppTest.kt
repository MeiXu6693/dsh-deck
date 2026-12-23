package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessForegroundAppTest {
    private fun app(pkg: String, vararg fields: Pair<String, Any?> = emptyArray()) = buildJsonObject {
        put("package", pkg)
        put("label", pkg)
        fields.forEach { (key, value) ->
            when (value) {
                null -> Unit
                is String -> put(key, value)
                is Int -> put(key, value)
                is Boolean -> put(key, value)
            }
        }
    }

    @Test
    fun onlyAppWithUsableWindowIsMarkedRunning() {
        val marked = markRunningApp(
            JsonArray(listOf(app("com.sgcc.wsgw.cn"), app("other.app"), app("com.sgcc.wsgw.cn", "user" to 10))),
            "com.sgcc.wsgw.cn",
        )
        assertTrue((marked[0] as JsonObject)["isRunning"] == JsonPrimitive(true))
        assertFalse((marked[1] as JsonObject).containsKey("isRunning"))
        assertFalse((marked[2] as JsonObject).containsKey("isRunning"))
    }

    @Test
    fun noUsableWindowLeavesEveryAppNotRunning() {
        val apps = JsonArray(listOf(app("com.sgcc.wsgw.cn"), app("other.app")))
        val marked = markRunningApp(apps, null)
        assertNull((marked[0] as JsonObject)["isRunning"])
        assertNull((marked[1] as JsonObject)["isRunning"])
        assertEquals(2, marked.size)
    }
}
