package com.meixu6693.dshdeck.harness

data class NpmInstallProgress(
    val registry: String = "",
    val metadata: Int = 0,
    val archives: Int = 0,
    val unpacked: Int = 0,
    /** 这一轮预计要解包多少个包；0 表示还说不准，界面用不确定态。 */
    val expected: Int = 0,
    /** Only the previous source's public error code. Never pass npm output or URLs to the UI. */
    val retryCode: String? = null,
) {
    val hasActivity: Boolean get() = metadata > 0 || archives > 0 || unpacked > 0
}

/** npm's HTTP log reports completed fetches. Deduplicate the same URL across retries and cache reads. */
class NpmFetchLog(private val registry: String, private val retryCode: String? = null) {
    private val metadata = mutableSetOf<String>()
    private val archives = mutableSetOf<String>()

    private val timers = mutableMapOf<String, Long>()

    @Synchronized
    fun timings() = timers.toMap()

    @Synchronized
    fun record(line: String): Boolean {
        if (line.startsWith("npm timing ")) {
            val result = TIMER.matchEntire(line) ?: return false
            val (name, value) = result.destructured
            timers[name] = value.toLongOrNull() ?: return false
            return false
        }
        val match = SUCCESS.find(line) ?: return false
        val url = match.groupValues[1].substringBefore('?').substringBefore('#')
        if (url.endsWith(".tgz", ignoreCase = true)) archives.add(url) else metadata.add(url)
        return true
    }

    @Synchronized
    fun snapshot(unpacked: Int, expected: Int = 0) =
        NpmInstallProgress(registry, metadata.size, archives.size, unpacked, expected, retryCode)

    private companion object {
        val TIMER = Regex("""npm timing (idealTree|reify:loadTrees|reify:unpack|reify:build|reify|npm) Completed in ([0-9]+)ms""")
        val SUCCESS = Regex("""^npm http (?:fetch GET (?:2\d\d|304) |cache )(https?://\S+)""")
    }
}
