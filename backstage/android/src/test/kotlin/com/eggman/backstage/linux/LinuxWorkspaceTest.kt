package com.eggman.backstage.linux

import com.eggman.backstage.skills.SkillStore
import com.eggman.backstage.testutil.LinuxRig
import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LinuxWorkspaceTest {
    @get:Rule val folder = TemporaryFolder()
    private val home by lazy { folder.newFolder("ho me") }
    private val host by lazy { LocalLinuxHost(home) }
    private val shell by lazy { LinuxShell(host, "c1") }
    private suspend fun open(thread: String? = "t1", skills: SkillStore? = null) = LinuxWorkspace.open(shell, thread, skills, phone = true)

    @Before fun linuxOnly() = LinuxRig.assumeLinux()

    @Test fun createsTheChatAndSharedFoldersAndThePhoneProgram() = runBlocking {
        val w = open()
        assertEquals("${home.path}/backstage/chats/t1", w.path)
        listOf("chats/t1", "shared", "skills", "memory").forEach { assertTrue(it, File(home, "backstage/$it").isDirectory) }
        assertTrue(File(home, "backstage/memory/README.md").readText().contains("memory_search"))
        val phone = File(home, "backstage/.bin/phone")
        assertTrue(phone.canExecute())
        assertEquals(PhoneScript.text, phone.readText())
        phone.writeText("changed")
        open()
        assertEquals(PhoneScript.text, phone.readText())
    }

    @Test fun threadIdsCannotLeaveTheChatsFolder() {
        assertEquals("etc", LinuxWorkspace.folder("../../etc"))
        assertEquals("default", LinuxWorkspace.folder("../.."))
        assertEquals("default", LinuxWorkspace.folder(null))
        assertEquals("a-b_1rm-rf", LinuxWorkspace.folder("a-b_1'; rm -rf / #"))
        assertEquals(80, LinuxWorkspace.folder("x".repeat(500)).length)
    }

    @Test fun placesAreJudgedByTheirRealPath() = runBlocking {
        val w = open()
        val chat = File(home, "backstage/chats/t1")
        val outside = folder.newFolder("outside")
        Files.createSymbolicLink(File(chat, "out").toPath(), outside.toPath())
        Files.createSymbolicLink(File(chat, "dangling").toPath(), File(outside, "later").toPath())
        assertTrue(w.place(shell, "a b/new.txt").inChat)
        assertTrue(w.place(shell, "~/backstage/chats/t1/x").inChat)
        assertTrue(w.place(shell, ".").inChat)
        assertFalse(w.place(shell, "out/x").readable)
        assertFalse(w.place(shell, "dangling").readable)
        assertFalse(w.place(shell, "../t2/x").readable)
        assertFalse(w.place(shell, "../t10").readable)
        assertFalse(w.place(shell, "/etc/passwd").readable)
        assertFalse(w.place(shell, "~").readable)
        assertTrue(w.place(shell, "../../skills/a").run { readable && inSkills && !inChat && !inCommon })
        assertTrue(w.place(shell, "~/backstage/shared/a").inCommon)
        assertEquals("$outside/x", w.place(shell, "out/x").path)
        assertEquals("${w.path}/-n 'it''s' \$HOME", w.place(shell, "-n 'it''s' \$HOME").path)
    }

    @Test fun aLinkedChatFolderIsRefusedAndALinkedSharedFolderIsNotFree() = runBlocking {
        open()
        val shared = File(home, "backstage/shared").apply { delete() }
        Files.createSymbolicLink(shared.toPath(), folder.root.toPath())
        val w = open()
        assertFalse(w.place(shell, "~/backstage/shared/x").readable)
        val chat = File(home, "backstage/chats/t1").apply { delete() }
        Files.createSymbolicLink(chat.toPath(), File("/").toPath())
        val error = runCatching { open() }.exceptionOrNull()
        assertTrue("$error", error is LinuxUnavailable && "link" in error.message!!)
    }

    @Test fun enabledSkillsAreCopiedReadOnlyAndRefreshed() = runBlocking {
        val store = SkillStore(folder.newFolder("skills"))
        assertEquals(emptyList<String>(), store.saveSimple("my-skill", "What it does", "Do the thing"))
        assertEquals(emptyList<String>(), store.saveSimple("other", "Another", "Not used"))
        store.setEnabled("my-skill", true)
        val long = "scripts/" + "very-long-folder-name-/".repeat(5) + "größe.sh"
        File(store.root, "my-skill/$long").apply { parentFile!!.mkdirs(); writeText("echo hi") }
        open(skills = store)
        val copy = File(home, "backstage/skills")
        assertTrue(File(copy, "my-skill/SKILL.md").readText().contains("Do the thing"))
        assertEquals("echo hi", File(copy, "my-skill/$long").readText())
        assertTrue(File(copy, "my-skill/$long").canExecute())
        assertFalse(File(copy, "my-skill/SKILL.md").canWrite())
        assertFalse(File(copy, "other").exists())
        val commands = host.scripts.size
        open(skills = store)
        assertFalse(host.scripts.drop(commands).any { "tar -x" in it })
        store.setEnabled("my-skill", false)
        store.setEnabled("other", true)
        open(skills = store)
        assertFalse(File(copy, "my-skill").exists())
        assertTrue(File(copy, "other/SKILL.md").exists())
        assertEquals(listOf("skills"), File(home, "backstage").list()!!.filter { it.startsWith("skills") })
        copy.walkTopDown().forEach { it.setWritable(true) }
    }

    @Test fun deletingRemovesOnlyThatChat() = runBlocking {
        val mine = File(open("t1").path, "f").apply { writeText("1") }
        val other = File(open("t2").path, "f").apply { writeText("2") }
        LinuxWorkspace.delete(host, "t1")
        assertFalse(mine.parentFile!!.exists())
        assertTrue(other.exists())
        LinuxWorkspace.delete(host, "t1")
    }

    private fun link(at: File, to: File) { Files.createSymbolicLink(at.toPath(), to.toPath()) }

    @Test fun aLinkInPlaceOfThePhoneProgramIsReplacedAndNotFollowed() = runBlocking {
        open()
        val mine = File(folder.root, "mine").apply { writeText("precious") }
        val phone = File(home, "backstage/.bin/phone").apply { delete() }
        link(phone, mine)
        open()
        assertEquals("precious", mine.readText())
        assertFalse(mine.canExecute())
        assertFalse(Files.isSymbolicLink(phone.toPath()))
        assertEquals(PhoneScript.text, phone.readText())
    }

    @Test fun nothingIsWrittenBehindLinkedFolders() = runBlocking {
        val outside = folder.newFolder("elsewhere")
        val base = File(home, "backstage").apply { mkdirs() }
        listOf("memory", ".bin").forEach { link(File(base, it), outside) }
        open()
        assertEquals(emptyList<String>(), outside.list()!!.toList())
        base.deleteRecursively()
        outside.mkdirs()
        base.mkdirs()
        link(File(base, "chats"), outside)
        assertTrue(runCatching { open() }.exceptionOrNull() is LinuxUnavailable)
        File(base, "chats").delete(); base.deleteRecursively()
        link(base, outside)
        val error = runCatching { open() }.exceptionOrNull()
        assertTrue("$error", error is LinuxUnavailable && "is a link" in error.message!!)
        assertEquals(emptyList<String>(), outside.list()!!.toList())
    }

    @Test fun deletingAChatNeverGoesThroughALink() = runBlocking {
        open("t1")
        val outside = folder.newFolder("elsewhere")
        val kept = File(outside, "t1/kept").apply { parentFile!!.mkdirs(); writeText("x") }
        val chats = File(home, "backstage/chats").apply { deleteRecursively() }
        link(chats, outside)
        LinuxWorkspace.delete(host, "t1")
        assertTrue(kept.exists())
        // A chat folder that is a link itself: only the link goes.
        chats.delete(); chats.mkdirs()
        link(File(chats, "t1"), File(outside, "t1"))
        LinuxWorkspace.delete(host, "t1")
        assertTrue(kept.exists())
        assertFalse(Files.isSymbolicLink(File(chats, "t1").toPath()))
    }
}
