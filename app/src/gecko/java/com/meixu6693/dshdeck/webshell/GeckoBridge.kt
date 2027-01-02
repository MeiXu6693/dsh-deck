package com.meixu6693.dshdeck.webshell

import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

/**
 * Older DSH plugins expect synchronous values (including rejected actions). Reuse the exact
 * @JavascriptInterface allow-list and proof checks of the local bridge. Never reflect on a
 * page-selected class or invoke inherited methods.
 */
internal class GeckoBridge(val origin: String, val name: String, private val bridge: DeckShellBridge) {
    private val methods = DeckShellBridge::class.java.declaredMethods
        .filter { !it.isSynthetic && it.isAnnotationPresent(JavascriptInterface::class.java) }
        .associateBy { it.name }

    fun describe(token: String): JSONObject = JSONObject().put("token", token)
        .put("name", name).put("methods", JSONArray(methods.keys))

    fun call(data: String): String? = runCatching {
        val params = JSONArray(data)
        val method = methods[params.get(0) as String] ?: return null
        require(params.length() == method.parameterCount + 1)
        val args: List<Any> = method.parameterTypes.mapIndexed { index, type ->
            val value = params.get(index + 1)
            when (type) {
                String::class.java -> value as String
                Boolean::class.javaPrimitiveType -> value as Boolean
                Int::class.javaPrimitiveType -> value as Int
                Long::class.javaPrimitiveType -> when (value) {
                    is Long -> value
                    is Int -> value.toLong()
                    else -> return null
                }
                else -> return null
            }
        }
        val result = method.invoke(bridge, *args.toTypedArray())
        JSONArray().put(result ?: JSONObject.NULL).toString()
    }.getOrNull()
}
