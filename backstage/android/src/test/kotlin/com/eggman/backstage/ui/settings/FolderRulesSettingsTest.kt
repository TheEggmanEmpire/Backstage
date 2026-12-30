package com.eggman.backstage.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.eggman.backstage.data.FolderRule.FULL
import com.eggman.backstage.data.FolderRule.KEEP
import com.eggman.backstage.data.FolderRule.READ_ONLY
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class FolderRulesSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val settings = Settings(MemoryStore())

    private class Host(var storage: String? = null) : LinuxHost {
        override val privileged = false
        val names = mutableListOf("Old")
        var next = "New"
        override suspend fun containers() = listOf(LinuxHost.Container("c1", "Debian", "debian", installed = true))
        override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) = LinuxHost.Output(1, "off")
        override fun folders(containerId: String) = names.map { LinuxHost.Folder(it, "/media/android/$it", true) }
        override fun storagePath(containerId: String) = storage
        override fun pickFolder(containerId: String) { names += next }
        override fun removeFolder(containerId: String, name: String) { names -= name }
    }

    private fun show(host: Host) {
        LinuxHosts.current = host
        compose.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { FolderRulesSection(CoreSettingsStore(settings)) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Old").fetchSemanticsNodes().isNotEmpty() }
    }
    @After fun reset() { LinuxHosts.current = null }

    @Test fun aFolderAddedInThePickerStartsWithNoDeleting() {
        show(Host())
        compose.onNodeWithText("Add a folder").performScrollTo().performClick()
        compose.waitForIdle()
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("New").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(mapOf("/media/android/New" to KEEP), settings.folderRules)
    }

    @Test fun removingAsksFirstAndDropsTheRule() {
        settings.folderRules = mapOf("/media/android/Old" to READ_ONLY)
        val host = Host()
        show(host)
        compose.onNodeWithText("Remove").performScrollTo().performClick()
        assertEquals(listOf("Old"), host.names)
        compose.onAllNodesWithText("Remove")[1].performClick()
        compose.waitForIdle()
        assertTrue(host.names.isEmpty() && settings.folderRules.isEmpty())
    }

    @Test fun storageFoldersGetRulesOnlyWhereLinuxSeesStorage() {
        show(Host("/media/storage/emulated/0"))
        compose.onNodeWithText("Protect DCIM").performScrollTo().performClick()
        compose.onAllNodesWithText("Read only")[1].performScrollTo().performClick()
        assertEquals(mapOf("/media/storage/emulated/0/DCIM" to READ_ONLY), settings.folderRules)
        compose.onNodeWithText("Other folder").performScrollTo().performTextInput("../x")
        compose.onNodeWithText("Protect this folder").assertIsNotEnabled()
    }

    @Test fun withoutStorageAccessOnlyAddedFoldersAreShown() {
        show(Host())
        compose.onNodeWithText("Shared storage").assertDoesNotExist()
        compose.onNodeWithText("Trash").performScrollTo().assertExists()
    }

    @Test fun typedFoldersStayOnTheStorage() {
        assertEquals("/media/storage/emulated/0/Music/Rec", FolderRulesLogic.storagePath(" Music/Rec/ "))
        assertEquals("/media/storage/emulated/0", FolderRulesLogic.storagePath("/sdcard"))
        assertEquals("/media/storage/1234-ABCD/x", FolderRulesLogic.storagePath("/storage/1234-ABCD/x"))
        for (bad in listOf("", "..", "a/../..", "/etc", "/media/android/A", "/media/storage", "/media/storage/emulated", "a\nb", "x".repeat(400), "/sdcard/.backstage-trash"))
            assertNull(bad, FolderRulesLogic.storagePath(bad))
        val now = listOf("A", "B").map { LinuxHost.Folder(it, "/media/android/$it", true) }
        assertEquals(mapOf("/media/android/B" to FULL), FolderRulesLogic.protectNew(listOf("A"), now, mapOf("/media/android/B" to FULL)))
    }
}
