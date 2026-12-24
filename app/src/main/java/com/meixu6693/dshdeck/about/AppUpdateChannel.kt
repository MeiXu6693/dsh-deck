package com.meixu6693.dshdeck.about

/** 哪些构建可以应用内覆盖自己,以及它应该看哪条更新通道。 */
enum class AppUpdateChannel { None, Stable, Dev }

object AppUpdateChannelRule {
    const val STABLE_PACKAGE = "com.meixu6693.dshdeck"
    const val DEV_PACKAGE = "com.meixu6693.dshdeck.dev"
    private val DEV_VERSION = Regex("""[0-9]+\.[0-9]+\.[0-9]+-dev\.[0-9]+""")

    fun isDevVersion(versionName: String): Boolean = DEV_VERSION.matches(versionName)

    /** Dev release 是 perf 构建的 .dev 包;调试测试包和正式包各走自己的规则。 */
    fun of(packageName: String, buildType: String, versionName: String): AppUpdateChannel = when {
        buildType == "release" && packageName == STABLE_PACKAGE -> AppUpdateChannel.Stable
        buildType == "perf" && packageName == DEV_PACKAGE && isDevVersion(versionName) -> AppUpdateChannel.Dev
        else -> AppUpdateChannel.None
    }
}
