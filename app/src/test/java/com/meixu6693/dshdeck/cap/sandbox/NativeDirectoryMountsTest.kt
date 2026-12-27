package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.settings.AuthorizedDeviceDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeDirectoryMountsTest {
    private fun paths(vararg paths: String) =
        NativeDirectoryMounts.relativePaths(paths.map { AuthorizedDeviceDirectory(it) }, 12)

    @Test fun aliasesUseTheSameLayoutAndKeepUnicode() {
        assertEquals(listOf("Documents/我的 工作", "Download/test"),
            paths("/sdcard/Documents/我的 工作", "/storage/emulated/12/Download/test"))
    }

    @Test fun rejectWholeRootsOtherUsersAndCliDelimiters() {
        for (path in listOf("/sdcard", "/storage/emulated/12/", "/storage/emulated/0/Documents",
            "/sdcard/../data", "/sdcard//a", "/sdcard/test:rw", "/sdcard/a\nb", "/sdcard/./a", "/sdcard2/a")) {
            assertThrows(IllegalArgumentException::class.java) { paths(path) }
        }
    }

    @Test fun overlappingGrantsAreRejectedEvenAcrossAliasesAndCase() {
        for (other in listOf("Documents", "documents", "Documents/child", "DOCUMENTS/child")) {
            assertThrows(IllegalArgumentException::class.java) {
                paths("/sdcard/Documents", "/storage/emulated/12/$other")
            }
        }
        assertEquals(2, paths("/sdcard/Documents", "/sdcard/Documents2").size)
    }
}
