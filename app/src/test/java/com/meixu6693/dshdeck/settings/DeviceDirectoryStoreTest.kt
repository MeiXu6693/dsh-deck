package com.meixu6693.dshdeck.settings

import org.junit.Assert.*
import org.junit.Test

class DeviceDirectoryStoreTest {
    @Test fun writesRequireExplicitAuthorizationAndNeverFollowAPathChange() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val store = DeviceDirectoryStore(prefs)
        val root = "/sdcard/Download"
        store.setAuthorization(root, true)
        assertFalse(store.authorizationSnapshot().directories.single().writable)
        store.setAuthorization(root, true, writable = true)
        assertTrue(DeviceDirectoryStore(prefs).authorizationSnapshot().directories.single().writable)
        store.setAuthorization(root, false)
        store.setAuthorization(root, true)
        assertFalse(store.authorizationSnapshot().directories.single().writable)
        store.setAuthorization(root, true, writable = true)
        store.save(DeviceDirectory("/sdcard/Other", "Other", "", "user"), root)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
    }

    @Test fun aShallowGrantRequiresNewConsentBeforeSharingTheTree() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """{"revision":3,"directories":[{"path":"/sdcard/A","name":"A","description":"","source":"user","allowed":true,"includeSubdirectories":false,"writable":true}]}""").commit()
        val store = DeviceDirectoryStore(prefs)
        assertFalse(store.directories().single().allowed)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        store.setAuthorization("/sdcard/A", true)
        assertEquals(listOf(AuthorizedDeviceDirectory("/sdcard/A")), store.authorizationSnapshot().directories)
        assertThrows(IllegalArgumentException::class.java) {
            store.save(DeviceDirectory("/storage/emulated/0/A", "alias", "", "user"))
        }
    }

    @Test fun presetsAndUserChangesPersist() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val store = DeviceDirectoryStore(prefs)
        assertEquals(listOf("/sdcard/Download", "/sdcard/Documents"), store.directories().map { it.path })
        store.save(DeviceDirectory("/sdcard/QQ", "QQ", "QQ files", "user"))
        val updated = store.updateDescription("/sdcard/QQ", "Received files")
        assertEquals("deck", updated.source)
        val saved = DeviceDirectoryStore(prefs).directories().single { it.path == "/sdcard/QQ" }
        assertEquals("Received files", saved.description)
        store.remove("/sdcard/QQ")
        assertFalse(DeviceDirectoryStore(prefs).directories().any { it.path == "/sdcard/QQ" })
    }

    @Test fun migrationAuthorizationAndRevisionSurviveReload() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """[{"path":"/sdcard/Old","name":"Old","description":"hint","source":"user","allowed":true}]""").commit()
        val store = DeviceDirectoryStore(prefs)
        assertEquals(0L, store.authorizationSnapshot().revision)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        store.setAuthorization("/sdcard/Old", true)
        val snapshot = DeviceDirectoryStore(prefs).authorizationSnapshot()
        assertEquals(1L, snapshot.revision)
        assertEquals(listOf(AuthorizedDeviceDirectory("/sdcard/Old")), snapshot.directories)
        store.updateDescription("/sdcard/Old", "updated")
        assertEquals(snapshot.directories, store.authorizationSnapshot().directories)
        store.save(DeviceDirectory("/sdcard/Old", "Renamed", "hint", "user"), "/sdcard/Old")
        assertEquals(snapshot.directories, store.authorizationSnapshot().directories)
        store.setAuthorization("/sdcard/Old", false)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        store.setAuthorization("/sdcard/Old", true)
        assertEquals(listOf(AuthorizedDeviceDirectory("/sdcard/Old")), store.authorizationSnapshot().directories)
        store.save(DeviceDirectory("/sdcard/New", "New", "hint", "user", allowed = true), "/sdcard/Old")
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        assertFalse(store.directories().single().allowed)
    }

    @Test fun schemaVersionIsWrittenAndUnknownVersionsFailClosed() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """{"revision":7,"directories":[]}""").commit()
        val store = DeviceDirectoryStore(prefs)
        assertEquals(7L, store.authorizationSnapshot().revision)
        store.save(DeviceDirectory("/sdcard/New", "New", "", "user"))
        assertTrue(prefs.getString("directories", null)!!.contains("\"schemaVersion\":1"))
        prefs.edit().putString("directories", """{"schemaVersion":2,"revision":9,"directories":[]}""").commit()
        assertThrows(IllegalStateException::class.java) { store.authorizationSnapshot() }
        assertThrows(IllegalStateException::class.java) { store.save(DeviceDirectory("/sdcard/X", "X", "", "user")) }
    }

    @Test fun syncAcknowledgementRequiresCurrentRevision() {
        val store = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertNull(store.syncedRevision().value)
        val old = store.authorizationSnapshot().revision
        assertTrue(store.acknowledgeSynced(old))
        store.setAuthorization("/sdcard/Download", true)
        assertNull(store.syncedRevision().value)
        assertFalse(store.acknowledgeSynced(old))
        val current = store.authorizationSnapshot().revision
        assertTrue(store.acknowledgeSynced(current))
        store.clearSync()
        assertNull(store.syncedRevision().value)
    }

    @Test fun concurrentStoresDoNotLoseUpdates() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val first = DeviceDirectoryStore(prefs)
        val second = DeviceDirectoryStore(prefs)
        val threads = listOf(
            Thread { repeat(100) { first.updateDescription("/sdcard/Download", "download $it") } },
            Thread { repeat(100) { second.updateDescription("/sdcard/Documents", "documents $it") } },
        )
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(0L, first.authorizationSnapshot().revision)
        assertEquals(listOf("download 99", "documents 99"), first.directories().map { it.description })
    }

    @Test fun metadataEditsKeepAcknowledgedHandlesButGrantChangesRequireSync() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val store = DeviceDirectoryStore(prefs)
        val editor = DeviceDirectoryStore(prefs)
        val root = "/sdcard/Download"
        store.setAuthorization(root, true)
        val original = store.authorizationSnapshot()
        assertTrue(store.acknowledgeSynced(original.revision))
        editor.updateDescription(root, "received")
        editor.save(DeviceDirectory(root, "Project", "files", "user"), root)
        assertSame(original, store.authorizationSnapshot())
        assertEquals(original.revision, store.syncedRevision().value)
        assertEquals("Project", store.directories().first().name)
        editor.setAuthorization(root, true, writable = true)
        assertNull(store.syncedRevision().value)
        assertFalse(store.acknowledgeSynced(original.revision))
        assertEquals(original.revision + 1, store.authorizationSnapshot().revision)
    }

    @Test fun concurrentGrantChangesEachAdvanceTheSharedRevision() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val threads = listOf("/sdcard/Download", "/sdcard/Documents").map { root ->
            val store = DeviceDirectoryStore(prefs)
            Thread { repeat(100) { store.setAuthorization(root, it % 2 == 0) } }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(200L, DeviceDirectoryStore(prefs).authorizationSnapshot().revision)
    }

    @Test fun failedCommitFailsClosedEvenIfPreferencesWereMutated() {
        val base = FeatureFlagsCapsuleTest.MemoryPrefs()
        val prefs = object : android.content.SharedPreferences by base {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = base.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
                        editor.putString(key, value)
                        return this
                    }
                    override fun commit(): Boolean { editor.commit(); return false }
                }
            }
        }
        val store = DeviceDirectoryStore(prefs)
        assertThrows(IllegalStateException::class.java) { store.setAuthorization("/sdcard/Download", true) }
        assertThrows(IllegalStateException::class.java) { DeviceDirectoryStore(prefs).authorizationSnapshot() }
        assertNull(store.syncedRevision().value)
    }

    @Test fun modelCannotAddOrChangeDirectoryByEditingDescription() {
        val store = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())
        val before = store.directories()
        assertThrows(NoSuchElementException::class.java) { store.updateDescription("/sdcard/unknown", "x") }
        assertEquals(before, store.directories())
        assertThrows(IllegalArgumentException::class.java) { store.save(DeviceDirectory("/sdcard/Download", "duplicate", "", "user")) }
        for (path in listOf("/data/private", "/sdcard/../private", "/sdcard/a//b", "/sdcard/./a", "/storage/emulated/10/Documents")) {
            assertThrows(IllegalArgumentException::class.java) {
                store.save(DeviceDirectory(path, "invalid", "", "user"))
            }
        }
    }
}
