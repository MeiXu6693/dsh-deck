package com.meixu6693.dshdeck.harness

internal data class NpmInstallProgress(
    val registry: String = "",
    val metadata: Int = 0,
    val archives: Int = 0,
    val unpacked: Int = 0,
    /** 这一轮预计要解包多少个包；0 表示还说不准，界面用不确定态。 */
    val expected: Int = 0,
) {
    val hasActivity: Boolean get() = metadata > 0 || archives > 0 || unpacked > 0
}

/** npm's HTTP log reports completed fetches. Deduplicate the same URL across retries and cache reads. */
internal class NpmFetchLog(private val registry: String) {
    private val metadata = mutableSetOf<String>()
    private val archives = mutableSetOf<String>()

    @Synchronized
    fun record(line: String): Boolean {
        val match = SUCCESS.find(line) ?: return false
        val url = match.groupValues[1].substringBefore('?').substringBefore('#')
        if (url.endsWith(".tgz", ignoreCase = true)) archives.add(url) else metadata.add(url)
        return true
    }

    @Synchronized
    fun snapshot(unpacked: Int, expected: Int = 0) =
        NpmInstallProgress(registry, metadata.size, archives.size, unpacked, expected)

    private companion object {
        val SUCCESS = Regex("""^npm http (?:fetch GET (?:2\d\d|304) |cache )(https?://\S+)""")
    }
}
