package com.eggman.backstage.ui.settings

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.eggman.backstage.data.Computer
import com.eggman.backstage.data.LocalMcpServer
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.testutil.FakeSsh
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class LinuxConnectionsSettingsRobolectricTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()
    private val settings = Settings(MemoryStore())
    private val store = CoreSettingsStore(settings)
    private val fake by lazy { FakeSsh(folder.root) }
    private val key = Base64.getEncoder().encodeToString(byteArrayOf(0, 0, 0, 11) + "ssh-ed25519".toByteArray() + ByteArray(36) { 5 })

    @Before fun linux() {
        assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
        LinuxHosts.current = fake.host
    }
    @After fun noLinux() { LinuxHosts.current = null }

    private fun open(group: SettingsGroup) = compose.setContent { SettingsScreen(store, group, {}, {}, onOpenSkills = {}, revealMcpTools = false) }
    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
    private fun enter(label: String, text: String) = compose.onNodeWithText(label).performScrollTo().performTextReplacement(text)
    private fun waitFor(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aComputerIsAddedConfirmedAndTested() {
        val rsa = Base64.getEncoder().encodeToString(byteArrayOf(0, 0, 0, 7) + "ssh-rsa".toByteArray() + ByteArray(36) { 6 })
        fake.scanAnswer("mac.local ssh-rsa $rsa\nmac.local ssh-ed25519 $key\n")
        open(SettingsGroup.COMPUTERS)
        click("Add a computer")
        enter("Address", "Mac.local")
        enter("User name on the computer", "me")
        compose.onNodeWithText("Save").performScrollTo().assertIsNotEnabled()
        enter("Password on the computer", "topsecret")
        click("Save")
        compose.runOnIdle { assertEquals("mac.local", settings.computers.single().host); assertEquals("", settings.computers.single().knownHosts) }
        click("Connect")
        waitFor("SHA256:")
        compose.onAllNodesWithText("SHA256:", substring = true).assertCountEquals(1)
        compose.runOnIdle { assertEquals("", settings.computers.single().knownHosts) }
        click("It matches: confirm")
        waitFor("Works: signed in as me.")
        compose.runOnIdle { assertEquals("mac.local ssh-ed25519 $key\n", settings.computers.single().knownHosts) }
        assertEquals("topsecret\n", fake.seen("secret"))
    }

    @Test fun storedSecretsStayHiddenAndAreKept() {
        settings.computers = listOf(Computer("1", "Mac", "mac.local", "me", password = "topsecret", knownHosts = "mac.local ssh-ed25519 $key\n"))
        open(SettingsGroup.COMPUTERS)
        click("Edit")
        compose.onAllNodesWithText("topsecret", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Name").performScrollTo().performTextReplacement("Studio")
        click("Save")
        compose.runOnIdle {
            val c = settings.computers.single()
            assertEquals("Studio", c.name); assertEquals("topsecret", c.password); assertTrue(c.knownHosts.isNotEmpty())
        }
        // The first Auto on the page is the one for computers.
        compose.onAllNodesWithText("Auto")[0].performScrollTo().performClick()
        compose.runOnIdle { assertTrue(settings.computersAutoApprove && !settings.adbDevicesAutoApprove) }
        compose.onNodeWithText("runs any command", substring = true).assertExists()
    }

    @Test fun aServerInLinuxIsAddedAndItsErrorShown() {
        settings.localMcpServers = listOf(LocalMcpServer("one", "One", "echo 'no such package' >&2; exit 1", mapOf("TOKEN" to "topsecret")))
        open(SettingsGroup.CONNECTIONS)
        click("Test and show tools")
        waitFor("no such package")
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        compose.onAllNodesWithText("topsecret", substring = true).assertCountEquals(0)
        enter("Command", "true")
        click("Save")
        compose.runOnIdle {
            val s = settings.localMcpServers.single()
            assertEquals("true", s.command); assertEquals(mapOf("TOKEN" to "topsecret"), s.environment)
        }
        click("Remove")
        compose.runOnIdle { assertFalse(settings.localMcpServers.isNotEmpty()) }
    }

    @Test fun aListThatCannotBeEncryptedIsNotSavedAndTheUserIsTold() {
        val broken = Settings(MemoryStore(), object : com.eggman.backstage.data.SecretCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(stored: String) = stored
        })
        compose.setContent { SettingsScreen(CoreSettingsStore(broken), SettingsGroup.COMPUTERS, {}, {}, onOpenSkills = {}, revealMcpTools = false) }
        click("Add a computer")
        enter("Address", "mac.local")
        enter("User name on the computer", "me")
        enter("Password on the computer", "topsecret")
        click("Save")
        compose.onNodeWithText("Not saved.", substring = true).assertExists()
        // What was entered is still there.
        compose.onNodeWithText("Save").assertExists()
        compose.runOnIdle { assertTrue(broken.computers.isEmpty()) }
    }
}
