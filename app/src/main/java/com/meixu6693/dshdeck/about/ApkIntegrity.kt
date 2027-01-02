package com.meixu6693.dshdeck.about

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.security.MessageDigest

/** 更新包没通过校验时为什么拒绝;界面按这个给出不同的说明。 */
class ApkRejected(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** 大小、SHA-256 对不上,或者根本读不出安装包。 */
        Corrupt,
        /** 包名和当前安装的 Deck 不同,例如开发包不能覆盖安装正式版。 */
        DifferentPackage,
        /** 版本不比已装的新。 */
        NotNewer,
        /** 签名证书和已装的 Deck 不同。 */
        Signer,
    }
}

/**
 * 下载地址只接受官方仓库的 HTTPS 发布附件。之后的跳转(到 GitHub 的附件存储)由系统下载服务处理、我们管不到,
 * 所以下载完的文件一律再验:大小与 SHA-256(发布元数据给了才验)、包名、版本号、签名证书。
 */
internal object ApkIntegrity {
    const val OFFICIAL_PACKAGE = "com.meixu6693.dshdeck"
    private val official = "${DeckLinks.RELEASES}/download/".toHttpUrl()
    private val sha256Digest = Regex("sha256:[0-9a-fA-F]{64}")

    fun validDigest(digest: String?) = digest != null && sha256Digest.matches(digest)

    fun requireOfficialUrl(url: String) {
        val parsed = url.toHttpUrl()
        require(parsed.isHttps && parsed.host == official.host && parsed.port == 443)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
        require(parsed.encodedPath.startsWith(official.encodedPath))
        require(parsed.encodedPath.endsWith(".apk", ignoreCase = true))
    }

    /**
     * 下载地址只能是官方发布附件,或「内置/用户添加的镜像前缀 + 官方附件地址」。
     * 镜像本身仍由用户信任;下载完照样校验大小、摘要和签名,地址放宽不会让别的包装进来。
     */
    fun requireTrustedDownloadUrl(url: String, officialUrl: String, mirrors: List<UpdateMirror>) {
        if (url == officialUrl) {
            requireOfficialUrl(url)
            return
        }
        require(mirrors.any { url == it.prefix + officialUrl }) { "not an official or configured mirror URL" }
        val parsed = url.toHttpUrl()
        require(parsed.isHttps)
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
        require(parsed.encodedPath.endsWith(".apk", ignoreCase = true))
    }

    /** 给了摘要就必须是 sha256 且对得上;别的写法也算对不上,不放过。 */
    fun verify(file: File, size: Long?, digest: String?) {
        corruptUnless(file.isFile && file.length() > 0)
        if (size != null) corruptUnless(file.length() == size)
        if (digest != null) {
            corruptUnless(validDigest(digest))
            corruptUnless(sha256(file).equals(digest.substringAfter(':'), ignoreCase = true))
        }
    }

    fun requireReleaseVersion(archiveVersion: String?, releaseVersion: String) {
        corruptUnless(archiveVersion != null && AppVersion.compare(archiveVersion, releaseVersion) == 0)
    }

    /** The only cross-engine path is the native, user-initiated Standard -> Gecko switch. */
    fun requireSelection(
        release: ReleaseInfo, installed: ApkVariant, current: String, dev: Boolean, switching: Boolean,
    ) {
        val target = if (switching) ApkVariant.Gecko else installed
        val tag = "v" + release.version
        corruptUnless(!switching || installed == ApkVariant.Standard)
        corruptUnless(if (dev) Releases.validDevTag(tag) else Releases.validTag(tag) && '-' !in tag)
        corruptUnless(release.variant == target &&
            release.apkUrl == DeckLinks.RELEASES + "/download/" + tag + "/" + target.fileName(tag, dev))
        if (target == ApkVariant.Gecko) {
            corruptUnless(validDigest(release.apkDigest))
        }
        if (!AppVersion.isNewer(release.version, current) && !(switching && release.version == current)) {
            throw ApkRejected(ApkRejected.Reason.NotNewer)
        }
    }

    /** A valid signer alone cannot distinguish two APKs built from the same tag. */
    fun requireVariant(release: ReleaseInfo, engine: String?, code: Long, current: String, installedCode: Long) {
        corruptUnless(engine == release.variant.id && code % 2 == release.variant.codeOffset.toLong())
        if (release.version.substringBefore("-dev.") == current.substringBefore("-dev.")) {
            corruptUnless(code == installedCode - installedCode % 2 + release.variant.codeOffset)
        } else if (code <= installedCode) {
            throw ApkRejected(ApkRejected.Reason.NotNewer)
        }
    }

    /** 新包必须是同一个应用包名,并且版本号更高;两者本来对应不同的界面提示,不能混成一个原因。 */
    fun requireUpdateTarget(
        archivePackage: String?,
        installedPackage: String,
        archiveVersionCode: Long,
        installedVersionCode: Long,
        allowSameVersionCode: Boolean = false,
    ) {
        if (archivePackage != installedPackage) throw ApkRejected(ApkRejected.Reason.DifferentPackage)
        if (archiveVersionCode < installedVersionCode ||
            (!allowSameVersionCode && archiveVersionCode == installedVersionCode)
        ) throw ApkRejected(ApkRejected.Reason.NotNewer)
    }

    /** 正式发布包和 dev 预发布包各自在自己的通道更新;debug 测试包不能自更新。 */
    fun canSelfUpdate(packageName: String, buildType: String, versionName: String): Boolean =
        AppUpdateChannelRule.of(packageName, buildType, versionName) != AppUpdateChannel.None

    /**
     * 新包的签名证书(各证书 SHA-256)要和已装的一致;新包轮换过签名时,已装的证书要在它的签名历史里。
     * 系统安装器也会拦,这里提前拦下是为了给出说得清的提示。
     */
    fun requireSameSigner(installed: Set<String>, archive: Set<String>, archiveHistory: Set<String>) {
        if (installed.isEmpty() || archive.isEmpty()) throw ApkRejected(ApkRejected.Reason.Signer)
        if (archive != installed && !archiveHistory.containsAll(installed)) throw ApkRejected(ApkRejected.Reason.Signer)
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().hex()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun corruptUnless(ok: Boolean) {
        if (!ok) throw ApkRejected(ApkRejected.Reason.Corrupt)
    }
}
