package com.meixu6693.dshdeck.remote

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only a bare HTTPS mount can be selected or persisted. Login secrets have no place in it. */
internal class OfficialAddress(val id: String, value: String) {
    val root: HttpUrl = value.toHttpUrl()
    val origin: String = root.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().dropLast(1)
    val profile = profileFor(id)

    init {
        require(value.length <= 2332 && value == root.toString() && root.isHttps && root.host != "remote.deck.invalid")
        require(root.query == null && root.fragment == null && root.username.isEmpty() && root.password.isEmpty())
        require(root.encodedPath.endsWith("/") && !unsafePath.containsMatchIn(root.encodedPath))
    }

    fun allows(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return url.isHttps && url.host == root.host && url.port == root.port &&
            url.username.isEmpty() && url.password.isEmpty() &&
            url.encodedPath.startsWith(root.encodedPath) && !unsafePath.containsMatchIn(url.encodedPath)
    }

    companion object {
        private val unsafePath = Regex("%(?:00|0a|0d|2f|5c)", RegexOption.IGNORE_CASE)
        fun profileFor(id: String): String {
            require(id.matches(Regex("web-[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")))
            return "deck-official-$id"
        }
    }
}
