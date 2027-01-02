package com.meixu6693.dshdeck.about

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.Serializable
import com.meixu6693.dshdeck.BuildConfig

@Serializable
enum class ApkVariant(val id: String, val codeOffset: Int) {
    Standard("standard", 0), Gecko("gecko", 1);

    fun fileName(tag: String, dev: Boolean): String {
        val base = if (dev) "DSH-Deck-$tag-dev" else "Deck-Harness-$tag"
        return base + (if (this == Gecko) "-gecko" else "") + "-arm64.apk"
    }

    companion object {
        // Only the installed APK determines the default. A cancelled switch changes nothing.
        val installed get() = entries.single { it.id == BuildConfig.FLAVOR }
        const val META_DATA = "com.meixu6693.dshdeck.engine"
    }
}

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
    val variant: ApkVariant = ApkVariant.Standard,
)

/** API 与网页共用同一条发布规则。只接受当前标签下唯一的正式 arm64 附件。 */
object Releases {
    private val tags = Regex("""v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?""")
    private val devTags = Regex("""v[0-9]+\.[0-9]+\.[0-9]+-dev\.[0-9]+""")
    internal fun validTag(tag: String): Boolean = tags.matches(tag)
    internal fun validDevTag(tag: String): Boolean = devTags.matches(tag)

    internal data class ReleaseAsset(val name: String, val url: String, val size: Long? = null, val digest: String? = null)

    fun fromGitHub(text: String, deviceAbis: List<String>, dev: Boolean = false,
                   variant: ApkVariant = ApkVariant.Standard): ReleaseInfo {
        val o = Json.parseToJsonElement(text) as JsonObject
        return fromGitHubObject(o, deviceAbis, dev, variant)
    }

    /** GitHub 的发布列表;只取 dev 预发布里版本最高的那个。 */
    fun fromGitHubList(text: String, deviceAbis: List<String>, variant: ApkVariant = ApkVariant.Standard): ReleaseInfo? {
        val list = Json.parseToJsonElement(text) as? JsonArray ?: return null
        return list.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            if ((o["draft"] as? JsonPrimitive)?.content == "true") return@mapNotNull null
            try {
                fromGitHubObject(o, deviceAbis, dev = true, variant = variant)
            } catch (e: IllegalArgumentException) {
                null
            }
        }.maxWithOrNull(Comparator { a, b -> AppVersion.compare(a.version, b.version) })
    }

    private fun fromGitHubObject(o: JsonObject, deviceAbis: List<String>, dev: Boolean, variant: ApkVariant): ReleaseInfo {
        require(o.strOrNumber("draft") != "true" && (dev || o.strOrNumber("prerelease") != "true"))
        val tag = requireNotNull(o.str("tag_name"))
        val assets = (o["assets"] as? JsonArray)?.mapNotNull {
            val asset = it as? JsonObject ?: return@mapNotNull null
            val name = asset.str("name") ?: return@mapNotNull null
            ReleaseAsset(name, asset.str("browser_download_url").orEmpty(), asset.strOrNumber("size")?.toLongOrNull(), asset.str("digest"))
        }
        val release = fromPage(tag, assets, deviceAbis, DeckLinks.RELEASES, dev, variant)
        return release.copy(
            name = o.str("name")?.takeIf(String::isNotBlank) ?: release.version,
            notes = o.str("body").orEmpty().trim(),
            date = o.str("published_at")?.take(10)?.takeIf { it.length == 10 },
        )
    }

    internal fun fromPage(
        tag: String,
        assets: List<ReleaseAsset>?,
        deviceAbis: List<String>,
        releasesUrl: String,
        dev: Boolean = false,
        variant: ApkVariant = ApkVariant.Standard,
    ): ReleaseInfo {
        require(if (dev) validDevTag(tag) else validTag(tag) && '-' !in tag)
        val base = releasesUrl.trimEnd('/')
        val name = variant.fileName(tag, dev)
        val apk = assets?.singleOrNull { it.name == name }
            ?.takeIf { "arm64-v8a" in deviceAbis && it.url == "$base/download/$tag/$name" }
            ?.takeIf { variant != ApkVariant.Gecko || ApkIntegrity.validDigest(it.digest) }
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
            variant = variant,
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.strOrNumber(key: String): String? = (this[key] as? JsonPrimitive)?.content
}
