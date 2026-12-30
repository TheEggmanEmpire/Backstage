package com.eggman.backstage.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class TextFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(bytes: ByteArray): File = folder.newFile().apply { writeBytes(bytes) }

    private fun all(file: File, chars: Int): String = buildString {
        var at = 0L
        do { val part = TextFiles.read(file, at, chars); append(part.text); check(part.next > at || part.next == part.size); at = part.next } while (at < part.size)
    }

    @Test fun partsJoinToTheWholeTextInEveryEncoding() {
        val text = "Grüße 😀 日本語\r\n".repeat(400)
        assertEquals(text, all(file(text.toByteArray()), 201))
        assertEquals(text, all(file(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()), 333))
        assertEquals(text, all(file(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)), 200))
        assertEquals(text, all(file(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)), 201))
        assertEquals("Grüße\n", TextFiles.read(file("Grüße\n".toByteArray(charset("windows-1252"))), 0, 200).text)
    }

    @Test fun longFilesWhoseSampleEndsInsideACharacterAreText() {
        for (shift in 0..3) {
            val text = "a".repeat(shift) + "😀".repeat(20_000)
            assertEquals(text, all(file(text.toByteArray()), 30_000))
        }
    }

    @Test fun offsetsInsideACharacterAndPastTheEnd() {
        val f = file("äöü".toByteArray())
        assertEquals("öü", TextFiles.read(f, 1, 200).text)
        assertEquals("", TextFiles.read(f, 99, 200).text)
        assertEquals("", TextFiles.read(file(ByteArray(0)), 0, 200).text)
    }

    @Test fun binaryFilesAreRefused() {
        for (bytes in listOf("%PDF-1.7 text".toByteArray(), byteArrayOf(1, 0, 2), ByteArray(3_000) { (it * 7 % 251 + 1).toByte() }))
            assertThrows(IOException::class.java) { TextFiles.read(file(bytes), 0, 200) }
    }
}
