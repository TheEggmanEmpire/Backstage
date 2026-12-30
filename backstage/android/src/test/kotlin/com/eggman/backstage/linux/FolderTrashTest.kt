package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class FolderTrashTest {
    @get:Rule val folder = TemporaryFolder()
    private var clock = 1_800_000_000_000L
    private val root by lazy { File(folder.root, "app-trash") }
    private val trash by lazy { FolderTrash(root, maxBytes = 1_000, free = { 1_000_000 }, now = { clock }) }
    private fun content(text: String) = object : FolderTrash.Content {
        override val size = text.toByteArray().size.toLong()
        override fun stream() = text.byteInputStream()
    }
    private fun store(path: String, text: String = path, overwritten: Boolean = false) =
        trash.store(path, "content://origin", overwritten, content(text)).also { clock += 1_000 }

    @Test fun aFullTrashRefusesAndKeepsWhatItHas() {
        store("/a", "x".repeat(600))
        assertTrue(runCatching { store("/b", "x".repeat(600)) }.exceptionOrNull() is FolderTrash.Full)
        assertEquals(listOf("/a"), trash.list().map { it.path })
        trash.empty()
        store("/b", "x".repeat(600))
        assertEquals(listOf("/b"), trash.list().map { it.path })
    }

    @Test fun oldAndInterruptedEntriesLeave() {
        val old = store("/old")
        clock += FolderTrash.KEEP_MS
        val recent = store("/recent")
        File(root, "0123456789abcdef0123").mkdir()
        File(root, "stale.part").apply { mkdir(); setLastModified(clock - 2 * 24 * 60 * 60 * 1000L) }
        trash.expire()
        assertEquals(setOf(recent.id), root.list()!!.toSet())
        assertNull(trash.content(old.id))
    }

    @Test fun repeatedSavesKeepTheLastVersionsButEveryDeletedFile() {
        repeat(FolderTrash.MAX_VERSIONS + 3) { store("/a", "version $it", overwritten = true) }
        store("/a", "version ${FolderTrash.MAX_VERSIONS + 2}", overwritten = true)
        assertEquals(FolderTrash.MAX_VERSIONS, trash.list().size)
        assertEquals("version ${FolderTrash.MAX_VERSIONS + 2}", trash.content(trash.list().first().id)!!.readText())
        repeat(FolderTrash.MAX_VERSIONS + 3) { store("/d", "deleted") }
        assertEquals(FolderTrash.MAX_VERSIONS + 3, trash.list().count { it.path == "/d" })
    }

    @Test fun idsCannotNameOtherFiles() {
        File(folder.root, "secret").writeText("x")
        assertNull(trash.content("../secret"))
        assertFalse(trash.delete("../secret"))
        assertFalse(trash.delete(""))
        assertTrue(File(folder.root, "secret").exists())
    }

    @Test fun numberedNamesKeepTheExtension() {
        assertEquals("a.txt", FolderTrash.numbered("a.txt", 1))
        assertEquals("a (2).txt", FolderTrash.numbered("a.txt", 2))
        assertEquals(".profile (3)", FolderTrash.numbered(".profile", 3))
    }

    @Test fun deletedFilesOnStorageAreListedRestoredAndRemoved() = runBlocking {
        assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
        val shell = LinuxShell(LocalLinuxHost(folder.root), "c1")
        val photos = folder.newFolder("photos")
        val rules = mapOf(photos.path to FolderRule.KEEP)
        val names = listOf("a.jpg", ".hidden", "it's\nodd")
        names.forEach { File(photos, it).writeText(it) }
        File(photos, "dir/x").apply { parentFile!!.mkdir(); writeText("12345") }
        val r = shell.run("rm -r a.jpg .hidden $'it\\'s\\nodd' dir", photos.path, FolderGuard.environment(shell, rules, true))
        assertEquals(r.output, 0, r.exitCode)
        val storage = StorageTrash(shell, rules)
        val can = FolderTrashCan({ trash }, { _, _ -> error("not an app entry") }) { storage }
        val items = can.list().items
        assertEquals((names + "dir").map { "${photos.path}/$it" }.toSet(), items.map { it.path }.toSet())
        assertEquals(5L, items.first { it.path.endsWith("a.jpg") }.size)
        assertTrue(items.first { it.path.endsWith("/dir") }.directory)

        File(photos, "a.jpg").writeText("new")
        assertEquals("${photos.path}/a (2).jpg", can.restore(items.first { it.path.endsWith("a.jpg") }))
        assertEquals("a.jpg", File(photos, "a (2).jpg").readText())
        assertEquals("new", File(photos, "a.jpg").readText())
        photos.deleteRecursively()
        can.restore(items.first { it.path.endsWith("odd") })
        assertEquals("it's\nodd", File(photos, "it's\nodd").readText())
        can.delete(items.first { it.directory })
        assertEquals(listOf("${photos.path}/.hidden"), can.list().items.map { it.path })
        store("/media/android/W/a")
        can.empty()
        assertTrue(can.list().items.isEmpty())
        assertTrue(File(folder.root, ".backstage-trash").list()!!.isEmpty())
    }

    @Test fun storageEntriesThatPointElsewhereAreIgnoredAndOldOnesRemoved() = runBlocking {
        assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
        val photos = folder.newFolder("photos")
        val bin = folder.newFolder(".backstage-trash")
        fun entry(id: String, path: String) { File(bin, "$id/item").apply { parentFile!!.mkdir(); writeText("x") }; File(bin, "$id.path").writeText(path) }
        entry("1800000000-00000001", "/etc/item")
        entry("1800000000-00000002", "${photos.path}/../../item")
        entry("1800000000-00000003", "${photos.path}/item")
        entry("1700000000-00000004", "${photos.path}/old")
        entry("bad name", "${photos.path}/item")
        val storage = StorageTrash(LinuxShell(LocalLinuxHost(folder.root), "c1"), mapOf(photos.path to FolderRule.KEEP)) { clock }
        assertEquals(listOf("1800000000-00000003"), storage.list().entries.map { it.id })
        assertFalse(File(bin, "1700000000-00000004").exists() || File(bin, "1700000000-00000004.path").exists())
        assertTrue(File(bin, "1800000000-00000001").exists())
    }

    @Test fun aFailedRestoreKeepsTheEntryAndMissingLinuxKeepsTheList() = runBlocking {
        val entry = store("/media/android/W/a")
        val can = FolderTrashCan({ trash }, { _, _ -> throw IOException("no access") }) { throw LinuxUnavailable("Linux is off") }
        assertTrue(runCatching { can.restore(can.find("a-${entry.id}").single()) }.isFailure)
        val listing = can.list()
        assertEquals(1, listing.items.size)
        assertTrue("Linux is off" in listing.problem!!)
    }

    private val shell by lazy { LinuxShell(LocalLinuxHost(folder.root), "c1") }
    private val photos by lazy { folder.newFolder("photos") }
    private val bin by lazy { File(folder.root, ".backstage-trash").apply { mkdir() } }
    private fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
    private fun storage(vararg roots: File = arrayOf(photos)) = StorageTrash(shell, roots.associate { it.path to FolderRule.KEEP }) { clock }
    private fun entry(number: Int, name: String, bin: File = this.bin, path: String = "${photos.path}/$name", seconds: Long = clock / 1000): String {
        val id = "%010d-%08x".format(seconds, number)
        File(bin, "$id/$name").apply { parentFile!!.mkdirs(); writeText(name) }
        File(bin, "$id.path").writeText(path)
        return id
    }

    @Test fun theSameContentOfAnotherDocumentIsKeptToo() {
        trash.store("/a", "content://one", true, content("text"))
        trash.store("/a", "content://two", true, content("text"))
        assertEquals(setOf("content://one", "content://two"), trash.list().map { it.origin }.toSet())
    }

    @Test fun aContentStoredAgainStaysFromThenOn() {
        val first = store("/a", "text", overwritten = true)
        clock += FolderTrash.KEEP_MS - 5_000
        val again = store("/a", "text", overwritten = true)
        assertEquals(first.id, again.id)
        clock += FolderTrash.KEEP_MS - 5_000
        trash.expire()
        assertEquals(listOf(again), trash.list())
        assertEquals("text", trash.content(again.id)!!.readText())
    }

    @Test fun aFileNameThatLooksLikeAHashIsNotTheSameCopy() {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
        store("/$hash", "old", overwritten = true)
        store("/$hash", "new", overwritten = true)
        assertEquals(listOf("new", "old"), trash.list().map { trash.content(it.id)!!.readText() })
    }

    @Test fun restoringLeavesWhatElseLiesInTheEntry() = runBlocking {
        linuxOnly()
        val id = entry(1, "photo")
        File(bin, "$id/.nomedia").writeText("other")
        val found = storage().find(id).single()
        assertEquals("${photos.path}/photo", storage().restore(found))
        assertEquals("photo", File(photos, "photo").readText())
        assertEquals("other", File(bin, "$id/.nomedia").readText())
        assertTrue(storage().list().entries.isEmpty())
        clock += FolderTrash.KEEP_MS + 1_000
        storage().list()
        assertTrue(bin.list()!!.isEmpty())
    }

    @Test fun anEntryThatIsALinkIsNotFollowed() = runBlocking {
        linuxOnly()
        val id = entry(1, "photo")
        val other = folder.newFolder("other")
        File(bin, id).renameTo(File(other, "slot"))
        java.nio.file.Files.createSymbolicLink(File(bin, id).toPath(), File(other, "slot").toPath())
        assertTrue(storage().list().entries.isEmpty())
        storage().empty()
        assertTrue(File(other, "slot/photo").exists() && bin.list()!!.isEmpty())
    }

    @Test fun onlyTheListedItemIsRestored() = runBlocking {
        linuxOnly()
        val can = FolderTrashCan({ trash }, { _, _ -> error("not an app entry") }) { storage() }
        val id = entry(1, "photo")
        val listed = can.list().items.single()
        File(bin, "$id/photo").writeText("something else")
        assertTrue(runCatching { can.restore(listed) }.isFailure)
        File(bin, "$id/photo").writeText("photo")
        File(bin, "$id.path").writeText("${photos.path}/x/photo")
        assertTrue(runCatching { can.restore(listed) }.isFailure)
        assertTrue(photos.list()!!.isEmpty() && File(bin, "$id/photo").exists())
        File(bin, "$id.path").writeText(listed.path)
        assertEquals(listed.path, can.restore(listed))
        assertTrue(bin.list()!!.isEmpty())
    }

    @Test fun volumesWithTheSameIdStayApart() = runBlocking {
        linuxOnly()
        val two = File(folder.newFolder("card"), "photos").apply { mkdir() }
        val can = FolderTrashCan({ trash }, { _, _ -> error("not an app entry") }) { storage(photos, two) }
        val id = entry(1, "photo")
        entry(1, "photo", File(two.parentFile, ".backstage-trash"), "${two.path}/photo")
        val found = can.find("s-$id")
        assertEquals(2, found.size)
        assertEquals("${two.path}/photo", can.restore(found.first { it.path.startsWith(two.path) }))
        assertTrue(File(two, "photo").exists() && photos.list()!!.isEmpty() && File(bin, "$id/photo").exists())
    }

    @Test fun everyEntryIsReachedHoweverMany() = runBlocking {
        linuxOnly()
        val long = "n".repeat(200)
        repeat(450) { entry(it, "$long$it", seconds = clock / 1000 - it) }
        // Newer entries that are not usable take no place of the others.
        repeat(250) { entry(it, "x", path = "/etc/x", seconds = clock / 1000 + 10) }
        val can = FolderTrashCan({ trash }, { _, _ -> error("not an app entry") }) { storage() }
        assertEquals((0 until 450).map { "$long$it" }, can.list().items.map { it.path.substringAfterLast('/') })
        assertEquals(listOf(100, true), can.list(limit = 100).let { listOf(it.items.size, it.more) })
        val oldest = can.list("${long}449", 10)
        assertEquals(listOf(1, false), listOf(oldest.items.size, oldest.more))
        assertEquals(oldest.items.single().path, can.restore(oldest.items.single()))
        can.empty()
        assertTrue(bin.list()!!.isEmpty())
    }

    @Test fun filesDeletedThroughAnotherNameOfTheFolderCanBeRestored() = runBlocking {
        linuxOnly()
        File(folder.newFolder("real"), "photos").apply { mkdir(); File(this, "a").writeText("a") }
        val named = File(folder.newFolder("named"), "photos")
        java.nio.file.Files.createSymbolicLink(named.toPath(), File(folder.root, "real/photos").toPath())
        val r = shell.run("rm photos/a", File(folder.root, "real").path, FolderGuard.environment(shell, mapOf(named.path to FolderRule.KEEP), true))
        assertEquals(r.output, 0, r.exitCode)
        val found = storage(named).list().entries.single()
        assertEquals("${named.path}/a", found.path)
        storage(named).restore(found)
        assertEquals("a", File(folder.root, "real/photos/a").readText())
    }

    @Test fun recordedNamesOfTheSharedStorageAreEqual() {
        val id = "1800000000-00000001"
        val volume = "${FolderPaths.STORAGE}/${FolderPaths.TRASH}"
        fun parse(path: String) = storage().parse(java.util.Base64.getEncoder().encodeToString("end\u0000$volume\u0000$id 0\u0000f\u00001\u0000$path\u0000".toByteArray())).entries
        assertEquals("${FolderPaths.STORAGE}/DCIM/a", parse("/sdcard/DCIM/a").single().path)
        assertEquals("/storage/emulated/0/DCIM/a", parse("/storage/emulated/0/DCIM/a").single().recorded)
        assertTrue(parse("/sdcard/../sdcard/a").isEmpty() && parse("/storage/ABCD-1234/a").isEmpty())
    }
}
