package com.eggman.backstage.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MessageFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(name: String, size: Int = 10) = folder.newFile(name).apply { writeBytes(ByteArray(size)) }

    @Test fun allFilesAreListedAndUpToFivePicturesSent() {
        val files = listOf(file("report.pdf", 2_048)) + (1..7).map { file("p$it.jpg") }
        val out = MessageFiles.attachments(files, { "type/x" }) { f, _ -> "AA" + f.name.length }
        assertTrue(out.getValue("files").contains("report.pdf (type/x, 2 KB)"))
        assertTrue(out.getValue("files").contains("p7.jpg"))
        assertFalse(out.getValue("files").contains("base64"))
        assertEquals(5, out.count { it.value.startsWith("data:image/jpeg;base64,") })
        assertEquals(emptyMap<String, String>(), MessageFiles.attachments(emptyList()))
    }

    @Test fun picturesShareTheRoomOfOneMessage() {
        val rooms = mutableListOf<Int>()
        val files = (1..5).map { file("p$it.png") }
        val out = MessageFiles.attachments(files, { "" }) { _, room -> rooms += room; if (rooms.size == 1) "A".repeat(room + 1) else "A".repeat(room) }
        assertEquals("a picture that is too large is only listed", 4, out.size - 1)
        assertTrue(out.values.sumOf { it.length } < 750_000)
    }

    @Test fun unreadablePicturesAreOnlyListed() {
        val out = MessageFiles.attachments(listOf(file("broken.heic")), { "image/heic" }) { _, _ -> null }
        assertEquals(setOf("files"), out.keys)
    }

    @Test fun picturesKeepTheirShape() {
        assertEquals(1568 to 784, Pictures.fit(4000, 2000))
        assertEquals(1 to 1568, Pictures.fit(1, 20_000))
        assertEquals(100 to 50, Pictures.fit(100, 50))
    }

    @Test fun sizes() {
        assertEquals(listOf("12 bytes", "2 KB", "1.5 MB"), listOf(12L, 2_048L, 1_572_864L).map(AgentFiles::size))
    }
}
