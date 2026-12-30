package com.eggman.backstage.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class AgentFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { AgentFiles(folder.root, "thread-1") }

    @Test fun takenNamesGetANumber() {
        assertEquals("a.txt", files.save("a.txt", "1".byteInputStream()).name)
        assertEquals("a (2).txt", files.save("a.txt", "2".byteInputStream()).name)
        assertEquals("1", files.get("a.txt").readText())
        assertEquals(listOf("a (2).txt", "a.txt"), files.list().map { it.name })
    }

    @Test fun namesNeverLeaveTheFolder() {
        val saved = files.save("../../etc/.pass\u0000wd", "x".byteInputStream())
        assertEquals(files.folder, saved.parentFile)
        assertEquals("passwd", saved.name)
        for (name in listOf("../a.txt", "/etc/passwd", "..", "", "x/../passwd")) assertThrows(IOException::class.java) { files.get(name) }
        assertTrue(AgentFiles(folder.root, "../..").folder.path.endsWith("agent-files/default"))
    }

    @Test fun tooLargeFilesLeaveNothingBehind() {
        assertThrows(IOException::class.java) { files.save("big", ByteArray(2_000).inputStream(), maxBytes = 1_000) }
        assertEquals(0, files.folder.list()!!.size)
    }

    @Test fun filesMoveToAnotherChatWithoutReplacingAnything() {
        val other = AgentFiles(folder.root, "thread-2")
        files.save("a.txt", "mine".byteInputStream())
        other.save("a.txt", "theirs".byteInputStream())
        assertEquals("a (2).txt", files.move("a.txt", other))
        assertEquals("theirs", other.get("a.txt").readText())
        assertEquals("mine", other.get("a (2).txt").readText())
        assertEquals(null, files.move("a.txt", other))
        assertEquals(null, files.move("../thread-2/a.txt", files))
        other.clear()
        assertEquals(emptyList<Any>(), other.list())
        assertTrue(files.folder.isDirectory)
    }

    @Test fun aNumberedLongNameStaysUsable() {
        val other = AgentFiles(folder.root, "thread-2")
        for (long in listOf("x".repeat(300) + ".pdf", "写".repeat(150) + ".txt", "😀".repeat(100), "a.".repeat(100), "n".repeat(116) + " .txt")) {
            val names = (1..12).map { files.save(long, "$it".byteInputStream()).name }
            assertEquals(12, names.toSet().size)
            for ((i, name) in names.withIndex()) {
                assertTrue(name, name.length <= 120 && name.toByteArray().size <= 255)
                assertEquals(name, AgentFiles.clean(name))
                assertEquals("${i + 1}", files.get(name).readText())
            }
            assertEquals(long.substringAfterLast('.', "").isNotEmpty() && long.endsWith(".pdf"), names.last().endsWith(".pdf"))
            assertEquals(names.last(), files.move(names.last(), other))
            assertTrue(names.dropLast(1).all(files::delete))
        }
    }

    @Test fun cleanNamesStayAsTheyAre() {
        for (name in listOf(". a", " .hidden", "a ", "x".repeat(119) + " y", ".", "..  .b", "a.part~", ".part123")) {
            val clean = AgentFiles.clean(name)
            assertEquals(clean, AgentFiles.clean(clean))
            assertTrue(clean, clean.isNotBlank() && !clean.startsWith("."))
        }
    }

    @Test fun everyStoredNameIsListedAndUnfinishedCopiesAreNot() {
        for (name in listOf("movie.part~", ".part", ".partial.zip", "x.part")) {
            val saved = files.save(name, "x".byteInputStream())
            assertTrue(name, saved.name in files.list().map { it.name })
        }
        var during: List<String>? = null
        val before = files.list().map { it.name }
        files.save("slow.bin", object : java.io.ByteArrayInputStream(ByteArray(10)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int { during = files.list().map { it.name }; return super.read(b, off, len) }
        })
        assertEquals(before, during)
    }

    @Test fun aStoppedCopyLeavesNothing() {
        var parts = 0
        assertThrows(IOException::class.java) { files.save("a", ByteArray(1_000_000).inputStream()) { if (++parts > 3) throw IOException("stopped") } }
        assertEquals(0, files.folder.list()!!.size)
    }

    @Test fun unsentFilesBelongToNoChat() {
        val unsent = AgentFiles.unsent(folder.root)
        unsent.save("a.txt", "x".byteInputStream())
        for (thread in listOf(null, "thread-1", "unsent-files", "../unsent-files")) assertTrue(AgentFiles(folder.root, thread).list().isEmpty())
    }
}
