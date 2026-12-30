package com.eggman.backstage.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MediaItemsTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun ms(text: String) = LocalDateTime.parse(text).atZone(berlin).toInstant().toEpochMilli()

    @Test fun selectionKeepsEveryValueOutOfTheSql() {
        val sql = MediaSelection.of(MediaFilter(MediaType.PHOTO, 1_500, 3_000, "O'Brien\" OR 1=1 --", "50%_\\x"))
        assertFalse("Brien" in sql.where || "50" in sql.where)
        assertEquals(listOf("1500", "2", "3000", "3", "O'Brien\" OR 1=1 --", "%50\\%\\_\\\\x%"), sql.args)
        assertEquals(sql.args.size, sql.where.count { it == '?' })
        assertEquals("media_type IN (1, 3)", MediaSelection.of(MediaFilter()).where)
        assertEquals(MediaSelection.Sql("media_type IN (1, 3) AND _id IN (?,?)", listOf("4", "9")), MediaSelection.ofIds(listOf(4, 9)))
    }

    @Test fun datesAreLocalAndTheEndIsIncluded() {
        assertEquals(ms("2026-03-29T00:00"), MediaDates.parse("2026-03-29", berlin))
        // The day the clocks go forward has 23 hours.
        assertEquals(23 * 3_600_000L, MediaDates.parse("2026-03-29", berlin, end = true) - MediaDates.parse("2026-03-29", berlin))
        assertEquals(ms("2026-07-01T18:31"), MediaDates.parse(" 2026-07-01 18:30 ", berlin, end = true))
        assertEquals("2026-07-01 18:30", MediaDates.show(ms("2026-07-01T18:30"), berlin))
        listOf("yesterday", "2026-02-30", "01.02.2026", "").forEach { assertThrows(IllegalArgumentException::class.java) { MediaDates.parse(it, berlin) } }
    }

    @Test fun namesStayOnOneLineWithoutInvisibleCharacters() {
        assertEquals("a b c.jpg", oneLine("a\nb\u2028 \tc\u202E.jpg\u0000"))
        assertEquals("Žofie 🎉 写真", oneLine("Žofie 🎉 写真"))
    }

    private fun head(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }
    private fun box(brand: String, more: String = "") = head(0, 0, 0, 24) + "ftyp$brand".toByteArray() + ByteArray(4) + more.toByteArray()

    @Test fun kindsComeFromTheContentNotFromTheName() {
        assertEquals("image/jpeg", MediaKinds.of(head(0xFF, 0xD8, 0xFF, 0xE0))?.mime)
        assertEquals("image/png", MediaKinds.of(head(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))?.mime)
        assertEquals("image/webp", MediaKinds.of("RIFF1234WEBPVP8 ".toByteArray())?.mime)
        assertEquals("image/heic", MediaKinds.of(box("heic"))?.mime)
        assertEquals("image/avif", MediaKinds.of(box("mif1", "avifmiaf"))?.mime)
        assertEquals("video/mp4", MediaKinds.of(box("isom", "iso2avc1mp41"))?.mime)
        assertEquals("video/quicktime", MediaKinds.of(box("qt  "))?.mime)
        assertEquals("video/webm", MediaKinds.of(head(0x1A, 0x45, 0xDF, 0xA3) + "....webm".toByteArray())?.mime)
        listOf("", "PK\u0003\u0004", "<html>", "#!/bin/sh", "RIFF1234WAVEfmt ").forEach { assertNull(it, MediaKinds.of(it.toByteArray())) }
        assertNull(MediaKinds.of(box("M4A ")))
        val jpeg = MediaKinds.of(head(0xFF, 0xD8, 0xFF))!!
        assertEquals("a.JPG", MediaKinds.fileName("a.JPG", jpeg))
        assertEquals("a.exe.jpg", MediaKinds.fileName("a.exe", jpeg))
    }

    @Test fun albumsStayInTheMediaFolders() {
        assertEquals("Pictures/Backstage", MediaFolders.of(null, false))
        assertEquals("Movies/Backstage", MediaFolders.of(" ", true))
        assertEquals("Pictures/Été 2026", MediaFolders.of("Été 2026", false))
        assertEquals("DCIM/Trips/Rome", MediaFolders.of("/dcim/Trips/Rome/", true))
        listOf("..", "DCIM/../Download", "a//b", ".hidden", "a\nb", "a:b", "a/b/c/d/e/f", "x".repeat(81), "Movies/x").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { MediaFolders.of(it, false) }
        }
    }

    @Test fun picturesAreOnlyMadeSmaller() {
        assertEquals(1568 to 1176, AndroidPhotoLibrary.fit(4000, 3000, 1568))
        assertEquals(800 to 600, AndroidPhotoLibrary.fit(800, 600, 1568))
        assertEquals(1 to 1568, AndroidPhotoLibrary.fit(1, 90_000, 1568))
        assertTrue(AndroidPhotoLibrary.fit(0, 0, 1568).first >= 1)
    }
}
