package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.net.MirrorDownload
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class JanuxProgressTest {
    @Test fun parallelOffsetsReplaceRetriesAndOnlyPublishedArchivesFinish() {
        val (first, second) = JanuxClosure(File("src/janux/assets/janux/closure.json").readText()).items
        val total = first.bytes + second.bytes
        var last = RuntimeProgress()
        val meter = JanuxArchiveProgress(total, 3) { last = it }
        meter.receiving(first, MirrorDownload.Progress("a", 100, first.bytes, 70))
        meter.receiving(second, MirrorDownload.Progress("b", 50, second.bytes, 30))
        assertEquals(150L, last.receivedBytes)
        assertEquals(100L, last.bytesPerSecond)
        assertEquals(0, last.packagesDone)
        meter.receiving(first, MirrorDownload.Progress("c", 0, first.bytes, 0))
        assertEquals(50L, last.receivedBytes)
        assertEquals("c", last.mirror)
        meter.completed(second, 2)
        assertEquals(second.bytes, last.receivedBytes)
        assertEquals(2, last.packagesDone)
        meter.receiving(first, MirrorDownload.Progress("c", first.bytes, first.bytes, 15))
        assertEquals(99, last.percent)
        meter.completed(first, 1)
        assertEquals(total, last.receivedBytes)
        assertEquals(total, last.totalBytes)
        assertEquals(3, last.packagesDone)
        assertEquals(100, last.percent)
        assertEquals(0L, last.bytesPerSecond)
    }

    @Test fun apkShowsCurrentPackageWithoutPrematureCompletion() {
        val p = JanuxProgress.parse(RuntimeProgress(attempt = 2), "(5/5) Installing git (2.47)")
        assertEquals("git", p.currentPackage)
        assertEquals(80, p.percent)
        assertEquals(2, p.attempt)
        assertEquals(RuntimeStage.UNPACK, p.stage)
        assertSame(p, JanuxProgress.parse(p, "WARNING: https://example.invalid"))
    }

    @Test fun nixOnlyExposesThePackageAndUsesReportedTotals() {
        val p = JanuxProgress.parse(RuntimeProgress(), "these 31 paths will be fetched (50 MiB):")
        val line = "copying path '/nix/store/45i9s963l6gyajpvxl3h1331jskbz6n7-nodejs-slim-26.15.0' from 'https://example.invalid'..."
        val first = JanuxProgress.parse(p, line)
        assertEquals(31, first.packagesTotal)
        assertEquals(1, first.packagesDone)
        assertEquals("nodejs-slim-26.15.0", first.currentPackage)
        assertNull(JanuxProgress.parse(RuntimeProgress(), line).percent)
    }
}
