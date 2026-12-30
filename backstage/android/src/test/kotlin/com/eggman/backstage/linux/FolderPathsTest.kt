package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule.FULL
import com.eggman.backstage.data.FolderRule.KEEP
import com.eggman.backstage.data.FolderRule.READ_ONLY
import com.eggman.backstage.linux.FolderGuard.Change.DELETE
import com.eggman.backstage.linux.FolderGuard.Change.WRITE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPathsTest {
    private val dcim = "/media/storage/emulated/0/DCIM"

    @Test fun everyNameOfSharedStorageIsTheSameFolder() {
        for (path in listOf("/sdcard/DCIM", "/storage/emulated/0/DCIM", "/storage/self/primary/DCIM", "/media/storage/self/primary/DCIM",
            "/media/android/emulated/0/DCIM", "//sdcard/./x/../DCIM/")) assertEquals(path, dcim, FolderPaths.canonical(path))
        assertEquals("/media/storage/1234-ABCD/Music", FolderPaths.canonical("/storage/1234-ABCD/Music"))
        assertEquals("/media/android/Work", FolderPaths.canonical("/media/android/Work"))
        assertEquals("/sdcardx", FolderPaths.canonical("/sdcardx"))
    }

    @Test fun matchingIgnoresWhatTheStorageIgnores() {
        val rules = mapOf(dcim to KEEP, "/media/android/Fotos é" to READ_ONLY)
        assertEquals(KEEP, FolderPaths.match("/sdcard/dcim/a.jpg", rules)?.rule)
        assertEquals(KEEP, FolderPaths.match("/sdcard/DC\u200dIM/a.jpg", rules)?.rule)
        assertEquals(READ_ONLY, FolderPaths.match("/media/android/FOTOS e\u0301/x", rules)?.rule)
        assertNull(FolderPaths.match("/sdcard/DCIM2/a.jpg", rules))
        assertNull(FolderPaths.match("/sdcard", rules))
    }

    @Test fun theInnermostRuleCountsAndTheStricterOfTwoForOneFolder() {
        val rules = mapOf("/sdcard" to READ_ONLY, "/sdcard/Download" to FULL, "/sdcard/Download/keep" to KEEP)
        assertEquals(READ_ONLY, FolderPaths.match("/sdcard/Music/a", rules)?.rule)
        assertEquals(FULL, FolderPaths.match("/sdcard/Download/a", rules)?.rule)
        assertEquals(KEEP, FolderPaths.match("/sdcard/Download/keep/a", rules)?.rule)
        assertEquals(READ_ONLY, FolderPaths.match(dcim, mapOf("/sdcard/dcim" to READ_ONLY, dcim to FULL))?.rule)
    }

    @Test fun problemsNameTheProtectedFolder() {
        val rules = mapOf(dcim to KEEP, "/sdcard/Documents" to READ_ONLY)
        assertNull(FolderGuard.explain("/sdcard/DCIM/a.jpg", WRITE, rules))
        assertTrue(dcim in FolderGuard.explain("/sdcard/DCIM/a.jpg", DELETE, rules)!!)
        assertTrue("Read only" in FolderGuard.explain("/sdcard/Documents/a", WRITE, rules)!!)
        assertTrue(dcim in FolderGuard.explain("/sdcard", DELETE, rules)!!)
        assertNull(FolderGuard.explain("/sdcard/Download", DELETE, rules))
        assertNotNull(FolderGuard.explain("/sdcard/.backstage-trash/x", WRITE, rules))
        assertNotNull(FolderGuard.explain("/sdcard/.Backstage-Trash", DELETE, rules))
    }

    @Test fun theTrashLiesOnTheSameVolume() {
        assertEquals("/media/storage/emulated/0/.backstage-trash", FolderPaths.trashFor("/sdcard/DCIM/Camera"))
        assertEquals("/media/storage/emulated/0/.backstage-trash", FolderPaths.trashFor("/sdcard"))
        assertEquals("/media/storage/1234-ABCD/.backstage-trash", FolderPaths.trashFor("/storage/1234-ABCD/a/b"))
        assertEquals("/data/.backstage-trash", FolderPaths.trashFor("/data/work"))
        assertFalse(FolderPaths.inTrash("/sdcard/backstage-trash"))
    }
}
