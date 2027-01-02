package com.meixu6693.dshdeck.about

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateCheckerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private var github: MockResponse = MockResponse().setResponseCode(500)
    private val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var clock = 1_000_000_000L

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits += request.path.orEmpty()
                return github
            }
        }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun checker(
        current: String = "0.1.0",
        mirrors: MirrorSettings = MirrorSettings.OFF,
        abis: List<String> = listOf("arm64-v8a"),
        dev: Boolean = false,
        variant: ApkVariant = ApkVariant.Standard,
    ) = UpdateChecker(
        tmp.root.resolve("update.json"), current,
        releaseApi = server.url("/api").toString(),
        releasesUrl = server.url("/releases").toString(),
        mirrorSettings = { mirrors },
        now = { clock },
        deviceAbis = abis,
        devChannel = dev,
        variant = variant,
        devReleaseApi = server.url("/api").toString(),
    )

    private fun release(tag: String, notes: String = "- 新东西") =
        MockResponse().setBody("""{"tag_name":"$tag","name":"Deck $tag","body":"$notes","html_url":"https://github.com/MeiXu6693/dsh-deck/releases/tag/$tag","assets":[]}""")

    private fun pair(tag: String, dev: Boolean): MockResponse {
        val names = if (dev) listOf("DSH-Deck-$tag-dev-arm64.apk", "DSH-Deck-$tag-dev-gecko-arm64.apk")
            else listOf("Deck-Harness-$tag-arm64.apk", "Deck-Harness-$tag-gecko-arm64.apk")
        val assets = names.joinToString { name ->
            """{"name":"$name","browser_download_url":"${DeckLinks.RELEASES}/download/$tag/$name","size":123,"digest":"sha256:${"b".repeat(64)}"}"""
        }
        val item = """{"tag_name":"$tag","prerelease":$dev,"assets":[$assets]}"""
        return MockResponse().setBody(if (dev) "[$item]" else item)
    }

    @Test fun switchIsExplicitAndDoesNotChangeOrdinaryChecksOrCachedOffers() = runTest {
        github = pair("v0.1.130", false)
        val standard = checker("0.1.130")
        standard.check(manual = true)
        assertNull(standard.state.value.update)
        assertTrue(standard.compatibilityRelease()!!.apkUrl!!.endsWith("v0.1.130-gecko-arm64.apk"))
        assertEquals(ApkVariant.Standard, standard.state.value.latest?.variant)
        val gecko = checker("0.1.130", variant = ApkVariant.Gecko)
        gecko.load()
        assertNull(gecko.state.value.latest)
        assertNull(gecko.compatibilityRelease())
        github = pair("v0.1.131", false)
        assertTrue(gecko.autoCheck())
        assertTrue(gecko.state.value.update!!.apkUrl!!.endsWith("v0.1.131-gecko-arm64.apk"))
        gecko.check(manual = true)
        assertEquals(ApkVariant.Gecko, gecko.state.value.update?.variant)
        assertEquals(listOf("/api", "/api", "/api", "/api"), hits)
    }

    @Test fun geckoDevStaysOnGeckoAndCannotOfferAnOlderSwitch() = runTest {
        github = pair("v0.1.130-dev.52", true)
        val c = checker("0.1.130-dev.51", dev = true, variant = ApkVariant.Gecko)
        c.check(manual = true)
        assertEquals("DSH-Deck-v0.1.130-dev.52-dev-gecko-arm64.apk",
            c.state.value.update?.apkUrl?.substringAfterLast('/'))
        assertNull(checker("0.1.130-dev.53", dev = true).compatibilityRelease())
    }

    @Test
    fun newerReleaseFromGitHubShowsUpdate() = runTest {
        github = release("v0.2.0")
        val c = checker()
        c.check(manual = true)
        val s = c.state.value
        assertEquals(CheckStatus.Done, s.status)
        assertEquals("0.2.0", s.update?.version)
        assertTrue(s.hasUpdate)
        assertEquals(1, s.manualRounds)
        assertEquals(listOf("/api"), hits)
        val req = server.takeRequest()
        assertEquals("application/vnd.github+json", req.getHeader("Accept"))
        assertTrue(req.getHeader("User-Agent")!!.startsWith("Deck/"))
    }

    @Test
    fun devBuildSeesNewerDevReleaseFromReleaseList() = runTest {
        val tag = "v0.1.118-dev.2"
        val name = "DSH-Deck-$tag-dev-arm64.apk"
        github = MockResponse().setBody(
            """[{"tag_name":"$tag","name":"DSH Deck $tag (dev)","body":"- 新东西","draft":false,"prerelease":true,
                 "assets":[{"name":"$name","browser_download_url":"${DeckLinks.RELEASES}/download/$tag/$name",
                 "size":10,"digest":"sha256:${"a".repeat(64)}"}]}]""",
        )
        val c = checker(current = "0.1.118-dev.1", dev = true)
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertEquals("0.1.118-dev.2", c.state.value.update?.version)
        assertTrue(c.state.value.hasUpdate)
        assertEquals(listOf("/api"), hits)
    }

    @Test
    fun sameVersionIsUpToDate() = runTest {
        github = release("v0.1.0")
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertNull(c.state.value.update)
        assertEquals("0.1.0", c.state.value.latest?.version)
    }

    /** GitHub 限流(403)就是这次没查到:只问 GitHub 一次,不去别处找。 */
    @Test
    fun gitHubRateLimitIsAFailure() = runTest {
        github = MockResponse().setResponseCode(403).setBody("""{"message":"API rate limit exceeded"}""")
        val c = checker()
        c.check(manual = true)
        assertEquals(listOf("/api"), hits)
        assertEquals(CheckStatus.Failed, c.state.value.status)
        assertNull(c.state.value.update)
    }

    /** 开了镜像后,镜像和官方并行问;官方失败、镜像成功时照样拿到新版本。 */
    @Test
    fun enabledMirrorIsQueriedInParallelAndCanWin() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits += request.path.orEmpty()
                return if (request.path.orEmpty().contains("/mirror/")) release("v0.2.0")
                else MockResponse().setResponseCode(500)
            }
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertEquals("0.2.0", c.state.value.update?.version)
        assertTrue(hits.any { it.contains("/mirror/") })
    }

    @Test
    fun slowerGitHubReleaseBeatsOlderMirror() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/")) release("v0.2.0")
                else release("v0.3.0").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals("0.3.0", c.state.value.update?.version)
    }

    /** 同版本先由镜像给出说明、官方后到:以官方的说明为准。 */
    @Test
    fun officialNotesReplaceMirrorNotesForSameVersion() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/")) release("v0.2.0", "mirror notes")
                else release("v0.2.0", "official notes").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals("0.2.0", c.state.value.latest?.version)
        assertEquals("official notes", c.state.value.latest?.notes)
    }

    @Test
    fun fastResultIsShownAndPersistedBeforeSlowerNewerResult() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        val releaseSlow = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/")) release("v0.2.0")
                else {
                    check(releaseSlow.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    release("v0.3.0")
                }
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        val checking = async(Dispatchers.Default) { c.check(manual = true) }
        try {
            withContext(Dispatchers.Default) { withTimeout(3_000) { while (c.state.value.manualRounds == 0) delay(10) } }
            assertEquals(CheckStatus.Done, c.state.value.status)
            assertEquals("0.2.0", c.state.value.update?.version)
            // 等待首次写盘完成，再用另一个实例验证检查仍在进行时可恢复。
            withContext(Dispatchers.Default) {
                withTimeout(3_000) { while (!tmp.root.resolve("update.json").exists()) delay(10) }
            }
            val reopened = checker()
            reopened.load()
            assertEquals("0.2.0", reopened.state.value.update?.version)
        } finally {
            releaseSlow.countDown()
        }
        checking.await()
        assertEquals("0.3.0", c.state.value.update?.version)
        assertEquals(1, c.state.value.manualRounds)
        val reopened = checker()
        reopened.load()
        assertEquals("0.3.0", reopened.state.value.update?.version)
    }

    @Test
    fun slowerOlderSourceCannotReplaceFastNewerRelease() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/"))
                    release("v0.2.0").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                else release("v0.3.0")
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals("0.3.0", c.state.value.latest?.version)
        assertEquals(1, c.state.value.manualRounds)
        val reopened = checker()
        reopened.load()
        assertEquals("0.3.0", reopened.state.value.latest?.version)
    }

    @Test
    fun upToDateFastResultWaitsForOtherSources() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        val slowStarted = java.util.concurrent.CountDownLatch(1)
        val releaseSlow = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/")) release("v0.1.0")
                else {
                    slowStarted.countDown()
                    check(releaseSlow.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    release("v0.2.0")
                }
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        val checking = async(Dispatchers.Default) { c.check(manual = true) }
        try {
            withContext(Dispatchers.Default) {
                check(slowStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
                withTimeout(3_000) { while (c.state.value.latest == null) delay(10) }
            }
            assertEquals(CheckStatus.Checking, c.state.value.status)
            assertEquals(0, c.state.value.manualRounds)
        } finally {
            releaseSlow.countDown()
        }
        checking.await()
        assertEquals("0.2.0", c.state.value.update?.version)
        assertEquals(1, c.state.value.manualRounds)
    }



    @Test
    fun incompleteMirrorCannotHideALaterVerifiedListing() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        var officialAvailable = false
        var fallbackAvailable = true
        val architectureUrl = "${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/mirror/") && path.endsWith("/api") -> MockResponse().setResponseCode(403)
                    path.contains("/mirror/") && path.endsWith("/releases/latest") && fallbackAvailable ->
                        MockResponse().setResponseCode(302).setHeader("Location", "/releases/tag/v0.2.0")
                    path.contains("/mirror/") && path.endsWith("/releases/expanded_assets/v0.2.0") ->
                        MockResponse().setBody("")
                    path == "/api" && officialAvailable -> MockResponse().setBody(
                        """{"tag_name":"v0.2.0","body":"notes","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"$architectureUrl","size":123,"digest":"sha256:abc"}]}"""
                    )
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        val settings = MirrorSettings(enabled = true, mirrors = listOf(mirror))
        val c = checker(mirrors = settings, abis = listOf("arm64-v8a"))
        c.check(manual = true)
        assertNull(c.state.value.latest!!.apkUrl)

        officialAvailable = true
        fallbackAvailable = false
        c.check(manual = true)
        assertEquals(architectureUrl, c.state.value.latest?.apkUrl)
        assertEquals(123L, c.state.value.latest?.apkSize)
        assertEquals("sha256:abc", c.state.value.latest?.apkDigest)

        officialAvailable = false
        fallbackAvailable = true
        c.check(manual = true)
        assertEquals(architectureUrl, c.state.value.latest?.apkUrl)
        assertEquals(123L, c.state.value.latest?.apkSize)
        assertEquals("sha256:abc", c.state.value.latest?.apkDigest)
        val reopened = checker(abis = listOf("arm64-v8a"))
        reopened.load()
        assertEquals(c.state.value.latest, reopened.state.value.latest)
    }

    @Test
    fun incompatibleDeviceNeverReceivesAnApkEvenAfterRestart() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        var assetsAvailable = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/api") -> MockResponse().setResponseCode(403)
                    path.endsWith("/releases/latest") ->
                        MockResponse().setResponseCode(302).setHeader("Location", "/releases/tag/v0.2.0")
                    assetsAvailable -> MockResponse().setBody(
                        """<ul><li><a href="/releases/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk">arm64</a></li></ul>""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val settings = MirrorSettings(enabled = true, mirrors = listOf(mirror))
        checker(mirrors = settings, abis = listOf("x86_64")).apply {
            check(manual = true)
            assertNotNull(state.value.update)
            assertNull(state.value.update?.apkUrl)
        }
        val restarted = checker(mirrors = settings, abis = listOf("x86_64"))
        assetsAvailable = true
        restarted.check(manual = true)
        assertNotNull(restarted.state.value.update)
        assertNull(restarted.state.value.update?.apkUrl)
        assetsAvailable = false
        restarted.check(manual = true)
        assertNull(restarted.state.value.update?.apkUrl)
    }

    @Test
    fun unlistedOrRedirectedApkClearsCachedIntegrity() = runTest {
        val c = checker(abis = listOf("arm64-v8a"))
        github = MockResponse().setBody(
            """{"tag_name":"v0.2.0","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk","size":456,"digest":"sha256:old"}]}"""
        )
        c.check(manual = true)
        assertEquals("sha256:old", c.state.value.latest?.apkDigest)
        github = MockResponse().setBody(
            """{"tag_name":"v0.2.0","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"https://other.invalid/Deck-Harness-v0.2.0-arm64.apk"}]}"""
        )
        c.check(manual = true)
        assertNull(c.state.value.latest?.apkUrl)
        assertNull(c.state.value.latest?.apkDigest)
        assertNull(c.state.value.latest?.apkSize)
        github = MockResponse().setBody(
            """{"tag_name":"v0.2.0","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk","size":123,"digest":"sha256:arm64"}]}"""
        )
        c.check(manual = true)
        assertEquals("${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk", c.state.value.latest?.apkUrl)
        assertEquals(123L, c.state.value.latest?.apkSize)
        assertEquals("sha256:arm64", c.state.value.latest?.apkDigest)
    }

    @Test
    fun officialRollbackReplacesPersistedUpdate() = runTest {
        val c = checker()
        github = release("v0.3.0")
        c.check(manual = true)
        val restarted = checker()
        restarted.load()
        github = release("v0.1.0")
        restarted.check(manual = true)
        assertEquals(CheckStatus.Done, restarted.state.value.status)
        assertEquals("0.1.0", restarted.state.value.latest?.version)
        assertNull(restarted.state.value.update)
        val reopened = checker()
        reopened.load()
        assertEquals("0.1.0", reopened.state.value.latest?.version)
        assertNull(reopened.state.value.update)
    }

    @Test
    fun officialCorrectsHigherMirrorInEitherArrivalOrder() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        val settings = MirrorSettings(enabled = true, mirrors = listOf(mirror))
        for (slowOfficial in listOf(true, false)) {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val isMirror = request.path.orEmpty().contains("/mirror/")
                    val response = release(if (isMirror) "v9.0.0" else "v0.2.0")
                    return if (isMirror != slowOfficial) response.setBodyDelay(250, java.util.concurrent.TimeUnit.MILLISECONDS) else response
                }
            }
            val c = checker(mirrors = settings)
            c.check(manual = true)
            assertEquals("0.2.0", c.state.value.latest?.version)
            val reopened = checker()
            reopened.load()
            assertEquals("0.2.0", reopened.state.value.latest?.version)
        }
    }


    @Test
    fun officialCorrectsPersistedMirrorAfterRestart() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        var officialAvailable = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path.orEmpty().contains("/mirror/") -> release("v9.0.0")
                officialAvailable -> release("v0.1.0")
                else -> MockResponse().setResponseCode(500)
            }
        }
        val settings = MirrorSettings(enabled = true, mirrors = listOf(mirror))
        checker(mirrors = settings).check(manual = true)
        val restarted = checker(mirrors = settings)
        restarted.load()
        assertEquals("9.0.0", restarted.state.value.update?.version)
        officialAvailable = true
        restarted.check(manual = true)
        assertEquals("0.1.0", restarted.state.value.latest?.version)
        assertNull(restarted.state.value.update)
        val reopened = checker()
        reopened.load()
        assertEquals("0.1.0", reopened.state.value.latest?.version)
    }

    @Test
    fun failedOfficialAndOlderMirrorKeepPersistedUpdate() = runTest {
        github = release("v0.3.0")
        checker().check(manual = true)
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/")) release("v0.2.0")
                else MockResponse().setResponseCode(500)
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals("0.3.0", c.state.value.update?.version)
        val reopened = checker()
        reopened.load()
        assertEquals("0.3.0", reopened.state.value.update?.version)
    }

    @Test
    fun officialWithoutDigestDoesNotInheritMirrorDigest() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val isMirror = request.path.orEmpty().contains("/mirror/")
                val digest = if (isMirror) ",\"digest\":\"sha256:mirror\"" else ""
                val response = MockResponse().setBody(
                    """{"tag_name":"v0.2.0","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk"$digest}]}"""
                )
                return if (!isMirror) response.setBodyDelay(250, java.util.concurrent.TimeUnit.MILLISECONDS) else response
            }
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertNotNull(c.state.value.latest?.apkUrl)
        assertNull(c.state.value.latest?.apkDigest)
        val reopened = checker()
        reopened.load()
        assertNull(reopened.state.value.latest?.apkDigest)
    }

    @Test
    fun cacheWithoutSourceRequiresFreshListing() = runTest {
        val url = "${DeckLinks.RELEASES}/download/v0.2.0/Deck-Harness-v0.2.0-arm64.apk"
        github = MockResponse().setBody(
            """{"tag_name":"v0.2.0","assets":[{"name":"Deck-Harness-v0.2.0-arm64.apk","browser_download_url":"$url","digest":"sha256:legacy"}]}"""
        )
        checker().check(manual = true)
        val file = tmp.root.resolve("update.json")
        val record = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
        file.writeText(kotlinx.serialization.json.JsonObject(record - "latestOfficial").toString())

        val restarted = checker()
        restarted.load()
        assertNull(restarted.state.value.latest)
        github = release("v0.2.0")
        restarted.check(manual = true)
        assertEquals("0.2.0", restarted.state.value.latest?.version)
        assertNull(restarted.state.value.latest?.apkDigest)
    }

    @Test
    fun sameVersionPrefersGitHubMetadata() = runTest {
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().contains("/mirror/"))
                    MockResponse().setBody("""{"tag_name":"v0.2.0","name":"Mirror","assets":[]}""")
                else release("v0.2.0").setBodyDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val c = checker(mirrors = MirrorSettings(enabled = true, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals("Deck v0.2.0", c.state.value.latest?.name)
    }

    /** 关掉镜像时一个镜像请求都不发。 */
    @Test
    fun disabledMirrorsAreNotContacted() = runTest {
        github = release("v0.2.0")
        val mirror = UpdateMirror("m", "Mirror", server.url("/mirror/").toString())
        val c = checker(mirrors = MirrorSettings(enabled = false, mirrors = listOf(mirror)))
        c.check(manual = true)
        assertEquals(listOf("/api"), hits)
    }

    @Test
    fun manualFailureIsReported() = runTest {
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Failed, c.state.value.status)
        assertEquals(1, c.state.value.manualRounds)
        assertNull(c.state.value.update)
    }

    /** 自动检查失败不改界面上的状态;每次打开都查,只挡住两分钟内连着来的。 */
    @Test
    fun autoCheckIsSilentAndRunsOnEveryOpenButNotInBursts() = runTest {
        val c = checker()
        assertTrue(c.autoCheck())
        assertEquals(CheckStatus.Idle, c.state.value.status)
        assertEquals(0, c.state.value.manualRounds)
        val before = hits.size
        clock += UpdateSchedule.MIN_GAP_MS - 1
        assertFalse(c.autoCheck())
        assertEquals(before, hits.size)
        clock += 1
        github = release("v0.2.0")
        assertTrue(c.autoCheck())
        assertEquals("0.2.0", c.state.value.update?.version)
        assertEquals(CheckStatus.Idle, c.state.value.status)
    }

    /** 查到的版本存盘:重开 App 不联网也有红点;装上新版后红点消失;上次自动检查的时间也记着。 */
    @Test
    fun foundUpdateSurvivesRestart() = runTest {
        github = release("v0.2.0")
        checker().autoCheck()
        github = MockResponse().setResponseCode(500)

        val again = checker()
        again.load()
        assertEquals("0.2.0", again.state.value.update?.version)
        assertFalse("just checked", again.autoCheck())

        val upgraded = checker(current = "0.2.0")
        upgraded.load()
        assertNull(upgraded.state.value.update)
        assertNotNull(upgraded.state.value.latest)
    }

    /** 同时进来的两次自动检查(查还没完)只真的查一次;隔十分钟再打开照样查。 */
    @Test
    fun concurrentAutoChecksHitGitHubOnce() = runTest {
        github = release("v0.2.0")
        val c = checker()
        val ran = listOf(async { c.autoCheck() }, async { c.autoCheck() }).awaitAll()
        assertEquals(1, ran.count { it })
        assertEquals(1, hits.size)
        clock += 10 * 60 * 1000L
        assertTrue(c.autoCheck())
        assertEquals(2, hits.size)
    }

    @Test
    fun scheduleRules() {
        assertTrue(UpdateSchedule.due(null, 5))
        assertFalse(UpdateSchedule.due(1_000, 1_000 + UpdateSchedule.MIN_GAP_MS - 1))
        assertTrue(UpdateSchedule.due(1_000, 1_000 + UpdateSchedule.MIN_GAP_MS))
        assertTrue("clock moved back", UpdateSchedule.due(10_000, 5_000))
    }
}
