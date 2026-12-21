package com.meixu6693.dshdeck.about

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.Serializable

/** 一个发布的版本:版本号(不带 v)、标题、更新说明(Markdown)、发布日期、发布页、APK 直链。 */
@Serializable
data class ReleaseInfo(
    val version: String,
    val name: String,
    /** 更新说明。 */
    val notes: String,
    /** 发布日期 yyyy-MM-dd;来源没写时为空。 */
    val date: String?,
    val pageUrl: String,
    val apkUrl: String?,
    /** APK 附件的字节数;接口没给时为空。 */
    val apkSize: Long? = null,
    /** APK 附件的摘要,形如 `sha256:<hex>`;较早的附件没有,这时只靠包名、版本号和签名把关。 */
    val apkDigest: String? = null,
)

/** API 与网页共用同一条发布规则。只接受当前标签下唯一的正式 arm64 附件。 */
object Releases {
    private val tags = Regex("""v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?""")
    internal fun validTag(tag: String): Boolean = tags.matches(tag)

    internal data class ReleaseAsset(val name: String, val url: String, val size: Long? = null, val digest: String? = null)

    fun fromGitHub(text: String, deviceAbis: List<String>): ReleaseInfo {
        val o = Json.parseToJsonElement(text) as JsonObject
        val tag = requireNotNull(o.str("tag_name"))
        val assets = (o["assets"] as? JsonArray)?.mapNotNull {
            val asset = it as? JsonObject ?: return@mapNotNull null
            val name = asset.str("name") ?: return@mapNotNull null
            ReleaseAsset(name, asset.str("browser_download_url").orEmpty(), asset.strOrNumber("size")?.toLongOrNull(), asset.str("digest"))
        }
        val release = fromPage(tag, assets, deviceAbis, DeckLinks.RELEASES)
        return release.copy(
            name = o.str("name")?.takeIf(String::isNotBlank) ?: release.version,
            notes = o.str("body").orEmpty().trim(),
            date = o.str("published_at")?.take(10)?.takeIf { it.length == 10 },
        )
    }

    internal fun fromPage(tag: String, assets: List<ReleaseAsset>?, deviceAbis: List<String>, releasesUrl: String): ReleaseInfo {
        require(validTag(tag))
        val base = releasesUrl.trimEnd('/')
        val name = "Deck-Harness-$tag-arm64.apk"
        val apk = assets?.singleOrNull { it.name == name }
            ?.takeIf { "arm64-v8a" in deviceAbis && it.url == "$base/download/$tag/$name" }
        val version = AppVersion.normalize(tag)
        return ReleaseInfo(
            version = version,
            name = version,
            notes = "",
            date = null,
            pageUrl = "$base/tag/$tag",
            apkUrl = apk?.url,
            apkSize = apk?.size,
            apkDigest = apk?.digest,
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.strOrNumber(key: String): String? = (this[key] as? JsonPrimitive)?.content
}
