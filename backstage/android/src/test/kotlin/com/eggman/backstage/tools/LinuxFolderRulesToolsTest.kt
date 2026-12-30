package com.eggman.backstage.tools

import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.testutil.LinuxRig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The agent's file tools in folders with a rule, and with files that need care with memory. */
class LinuxFolderRulesToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val rig by lazy { LinuxRig(folder.newFolder("home")) }
    private val ctx = LinuxRig.context(RecordingHooks())
    private val keep by lazy { folder.newFolder("Keep it's") }
    private val trash get() = File(folder.root, ".backstage-trash")

    @Before fun linuxOnly() = LinuxRig.assumeLinux()

    private fun protect(trash: Boolean) { rig.settings = rig.settings.copy(folderRules = mapOf(keep.path to FolderRule.KEEP), folderTrash = trash) }
    private fun kept() = trash.walkTopDown().filter { it.isFile && !it.name.endsWith(".path") }.map { it.readText() }.toSet()

    @Test fun writingAndEditingKeepTheEarlierContent() = runBlocking {
        protect(trash = true)
        val file = File(keep, "ü -a\"b.txt").apply { writeText("first") }
        val written = rig.call(ctx, "linux_write_file", "path" to file.path, "content" to "second")
        assertTrue(written.text, !written.isError && "earlier content is in the Trash" in written.text)
        assertFalse(rig.call(ctx, "linux_edit_file", "path" to file.path, "old_text" to "second", "new_text" to "third").isError)
        assertEquals("third", file.readText())
        assertEquals(setOf("first", "second"), kept())
    }

    @Test fun withoutTheTrashOnlyNewAndEmptyFilesAreWritten() = runBlocking {
        protect(trash = false)
        val file = File(keep, "a").apply { writeText("first") }
        File(keep, "empty").writeText("")
        for (r in listOf(rig.call(ctx, "linux_write_file", "path" to file.path, "content" to "second"),
            rig.call(ctx, "linux_edit_file", "path" to file.path, "old_text" to "first", "new_text" to "second"))) assertTrue(r.text, r.isError && "protected" in r.text)
        assertEquals("first", file.readText())
        for (name in listOf("empty", "new", "sub/new")) assertFalse(name, rig.call(ctx, "linux_write_file", "path" to "${keep.path}/$name", "content" to "x").isError)
        assertFalse(trash.exists())
    }

    @Test fun anEditThatWouldGrowTooMuchIsRefusedBeforeItIsBuilt() = runBlocking {
        rig.call(ctx, "linux_list_files")
        val file = File(rig.chat, "many").apply { writeText("a".repeat(1_000_000)) }
        // Built first, the text would have 100 billion characters.
        val r = rig.call(ctx, "linux_edit_file", "path" to "many", "old_text" to "a", "new_text" to "é".repeat(100_000), "replace_all" to true)
        assertTrue(r.text, r.isError && "would be larger" in r.text)
        assertEquals(1_000_000L, file.length())
        assertFalse(rig.call(ctx, "linux_edit_file", "path" to "many", "old_text" to "aa", "new_text" to "é", "replace_all" to true).isError)
        assertEquals("é".repeat(500_000), file.readText())
    }

    @Test fun linesAreFoundInAFileOfLineBreaks() = runBlocking {
        rig.call(ctx, "linux_list_files")
        File(rig.chat, "lines").writeText("\n".repeat(3_000_000) + "last\r\n")
        assertEquals("3000001\tlast", rig.call(ctx, "linux_read_file", "path" to "lines", "offset" to 3_000_001).text)
        assertEquals("\n[Lines 5 to 5 of 3000001. Go on with offset=6.]", rig.call(ctx, "linux_read_file", "path" to "lines", "offset" to 5, "limit" to 1, "line_numbers" to false).text)
        assertTrue("only 3000001 lines" in rig.call(ctx, "linux_read_file", "path" to "lines", "offset" to 3_000_002).text)
        File(rig.chat, "one").writeText("\n")
        assertEquals("     1\t", rig.call(ctx, "linux_read_file", "path" to "one").text)
    }
}
