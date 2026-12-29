package com.meixu6693.dshdeck.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.meixu6693.dshdeck.settings.KeyCipher
import org.junit.Test

class TaskRecoveryTest {
    @Test fun lastRunRestoresTheOriginalModeRegardlessOfCompletionOrder() {
        for (reverse in listOf(false, true)) {
            val port = FakeAudio(mutableMapOf("video.app" to "allow"))
            val stores = listOf(MemoryMarker(), MemoryMarker())
            val guard = Any()
            val runs = stores.indices.map { i ->
                val other = stores[1 - i]
                AudioMute(port, stores[i], guard,
                    original = { key -> other.saved?.get(key) },
                    heldByPeer = { key -> other.saved?.containsKey(key) == true })
            }
            runs.forEach { assertTrue(it.mute("video.app")) }
            stores.forEach { assertEquals("allow", it.saved?.get("video.app")) }
            val first = if (reverse) 1 else 0
            assertTrue(runs[first].restoreAll())
            assertEquals("ignore", port.modes["video.app"])
            assertTrue(runs[1 - first].restoreAll())
            assertEquals("allow", port.modes["video.app"])
        }
    }

    @Test fun staleRunCleanupDefersToLiveRunButExplicitHandoffRestores() {
        val port = FakeAudio(mutableMapOf("video.app" to "ignore"))
        val live = MemoryMarker().apply { save(mapOf("video.app" to "allow")) }
        val stale = MemoryMarker().apply { save(mapOf("video.app" to "allow")) }
        assertTrue(TaskRecovery.restoreRuns(mapOf("live" to live, "stale" to stale), port, setOf("live")))
        assertNull(stale.saved)
        assertEquals("ignore", port.modes["video.app"])
        assertTrue(AudioMute(port, live, heldByPeer = { true }).restore("video.app", forUser = true))
        assertEquals("allow", port.modes["video.app"])
        assertNull(live.saved)
    }

    private class FakeAudio(val modes: MutableMap<String, String>) : AudioPort {
        override fun mode(packageName: String) = modes[packageName] ?: "default"
        override fun mute(packageName: String): Boolean { modes[packageName] = "ignore"; return true }
        override fun setMode(packageName: String, mode: String): Boolean { modes[packageName] = mode; return true }
    }

    // Review Focus 5:两个任务各自静音了自己的 App,进程被杀;下次启动两份记录都要恢复
    @Test fun restoresAllMutedPackagesOfAllRuns() {
        val audio = FakeAudio(mutableMapOf("settings.app" to "allow", "clock.app" to "default"))
        val a = MemoryMarker()
        val b = MemoryMarker()
        assertTrue(AudioMute(audio, a).mute("settings.app"))
        assertTrue(AudioMute(audio, b).mute("clock.app"))

        assertTrue(TaskRecovery.restoreRuns(mapOf("run-a" to a, "run-b" to b), audio, live = emptySet()))
        assertEquals("allow", audio.modes["settings.app"])
        assertEquals("default", audio.modes["clock.app"])
        assertNull(a.saved)
        assertNull(b.saved)
    }

    // 第二个任务开工时的恢复不能动还在跑的第一个任务的静音
    @Test fun leavesLiveRunsAlone() {
        val audio = FakeAudio(mutableMapOf("settings.app" to "allow"))
        val a = MemoryMarker()
        AudioMute(audio, a).mute("settings.app")

        assertTrue(TaskRecovery.restoreRuns(mapOf("run-a" to a), audio, live = setOf("run-a")))
        assertEquals("ignore", audio.modes["settings.app"])
        assertFalse(a.saved.isNullOrEmpty())
    }

    @Test fun restoresDuplicateRecordsWithOneWritePerPackageAndUser() {
        val attempts = mutableListOf<Pair<String, String>>()
        val audio = object : AudioPort {
            override fun mode(packageName: String) = error("unexpected read")
            override fun mute(packageName: String) = error("unexpected mute")
            override fun setMode(packageName: String, mode: String): Boolean {
                attempts += packageName to mode
                return packageName != "clock.app@10"
            }
        }
        val modes = mapOf("clock.app" to "default", "clock.app@10" to "deny")
        val records = (1..500).associate { "run-$it" to MemoryMarker().apply { save(modes) } }

        repeat(2) {
            attempts.clear()
            assertFalse(TaskRecovery.restoreRuns(records, audio, live = emptySet()))
            val expected = if (it == 0) modes.toList() else listOf("clock.app@10" to "deny")
            assertEquals(expected, attempts)
            assertTrue(records.values.all { marker -> marker.saved == mapOf("clock.app@10" to "deny") })
        }
    }

    @Test fun restoresDifferentModesInOrderForTheSamePackage() {
        val audio = FakeAudio(mutableMapOf())
        val records = listOf("allow", "deny", "allow").mapIndexed { index, mode ->
            "run-$index" to MemoryMarker().apply { save(mapOf("clock.app" to mode)) }
        }.toMap()

        assertTrue(TaskRecovery.restoreRuns(records, audio, live = emptySet()))
        assertEquals("allow", audio.modes["clock.app"])
        assertTrue(records.values.all { it.saved == null })
    }

    private class XorCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun decrypt(data: ByteArray) = encrypt(data)
    }

    // Focus 5 的剪贴板一半:Deck 借着剪贴板粘贴时被杀,下次启动把用户原来的文字还回去;留底是加密的,用完即删
    @Test fun restoresClipboardFromEncryptedBackupAfterKill() {
        var stored: String? = null
        val backup = ClipBackup({ stored }, { stored = it }, XorCipher())
        backup.save("用户原来的文字", "Deck 要粘贴的")
        assertFalse(stored!!.contains("用户原来的文字"))

        val restored = mutableListOf<Pair<String, String>>()
        assertTrue(TaskRecovery.restoreClip(ClipBackup({ stored }, { stored = it }, XorCipher())) { o, u ->
            restored += o to u
            true
        })
        assertEquals(listOf("用户原来的文字" to "Deck 要粘贴的"), restored)
        assertNull(stored)
        // 没有留底就什么也不做
        assertTrue(TaskRecovery.restoreClip(backup) { _, _ -> error("nothing to restore") })
    }

    @Test fun unreadableClipboardKeepsTheEncryptedBackupForAnotherAttempt() {
        var stored: String? = null
        val backup = ClipBackup({ stored }, { stored = it }, XorCipher())
        backup.save("用户原来的文字", "Deck 要粘贴的")
        assertFalse(TaskRecovery.restoreClip(backup) { _, _ -> false })
        assertTrue(stored != null)
        assertTrue(TaskRecovery.restoreClip(backup) { _, _ -> true })
        assertNull(stored)
    }
}
