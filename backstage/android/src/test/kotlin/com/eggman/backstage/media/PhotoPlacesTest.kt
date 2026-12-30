package com.eggman.backstage.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PhotoPlacesTest {
    @get:Rule val folder = TemporaryFolder()
    private val berlin = Place(52.52, 13.405)
    private fun item(id: Long, modified: Long = 1) = MediaItem(id, false, "$id.jpg", "Camera", 0, modified, 1, 1, 1)

    @Test fun distances() {
        assertEquals(504.0, berlin.distanceKm(Place(48.1372, 11.5755)), 2.0) // Munich
        assertEquals(0.0, berlin.distanceKm(berlin), 0.0)
        assertEquals(22.2, Place(0.0, 179.9).distanceKm(Place(0.0, -179.9)), 0.1)
        assertEquals(20015.0, Place(90.0, 0.0).distanceKm(Place(-90.0, 0.0)), 1.0)
    }

    @Test fun placesOfVideosAndMissingFixes() {
        assertEquals(Place(52.52, -13.405), Place.ofVideo("+52.5200-013.4050+034.000/"))
        listOf(null, "", "52.5 13.4", "+99.0000+013.4050/", "+00.0000+000.0000/").forEach { assertNull(it, Place.ofVideo(it)) }
        assertNull(Place.of(0.0, 0.0))
        assertNull(Place.of(Double.NaN, 1.0))
    }

    @Test fun indexSurvivesARestartAndForgetsChangedFiles() {
        val file = File(folder.root, "deep/index")
        PlaceIndex(file).apply { put(item(1), berlin); put(item(2), null); save() }
        val again = PlaceIndex(file)
        assertEquals(berlin, again.place(item(1)))
        assertTrue(again.known(item(2)))
        assertNull(again.place(item(2)))
        assertFalse(again.known(item(1, modified = 2)))
        assertFalse(again.known(item(3)))
        file.writeText("garbage\n5 x\n7 1 1.0\n8 1 52.0 13.0\n")
        assertEquals(Place(52.0, 13.0), PlaceIndex(file).place(item(8)))
    }

    @Test fun indexKeepsOnlyTheNewestEntries() {
        val index = PlaceIndex(File(folder.root, "i"), maxEntries = 2)
        (1L..3L).forEach { index.put(item(it), berlin) }
        assertFalse(index.known(item(1)))
        assertTrue(index.known(item(3)))
    }

    @Test fun searchReadsEachFileOnceAndGoesOnWhereItStopped() = runBlocking {
        val index = PlaceIndex(File(folder.root, "i"))
        val opened = ArrayList<Long>()
        val read: (MediaItem) -> Place? = { opened += it.id; when (it.id) { 1L -> berlin; 2L -> null; 3L -> throw IOException("x"); else -> Place(48.1, 11.5) } }
        val items = (1L..5L).map { item(it) }
        val first = findNearby(items, berlin, 10.0, index, read, maxReads = 3)
        assertEquals(listOf(1L), first.hits.map { it.first.id })
        assertEquals(NearbyResult(first.hits, checked = 2, withoutPlace = 1, unreadable = 1, unchecked = 2), first)
        opened.clear()
        val second = findNearby(items, berlin, 10.0, index, read, maxReads = 3)
        assertEquals(listOf(3L, 4L, 5L), opened)
        assertEquals(0, second.unchecked)
        assertEquals(4, second.checked)
    }

    @Test fun searchStopsOpeningFilesWhenTheTimeIsUp() = runBlocking {
        var now = 0L
        val r = findNearby((1L..5L).map { item(it) }, berlin, 1.0, PlaceIndex(File(folder.root, "i")), { now += 30; berlin }, maxMs = 50, clock = { now })
        assertEquals(2, r.checked)
        assertEquals(3, r.unchecked)
    }

    @Test fun aCancelledSearchKeepsWhatItRead() {
        val file = File(folder.root, "i")
        var n = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { findNearby((1L..5L).map { item(it) }, berlin, 1.0, PlaceIndex(file), { berlin }, beforeRead = { if (++n == 3) throw CancellationException() }) }
        }
        assertTrue(PlaceIndex(file).known(item(2)))
        assertFalse(PlaceIndex(file).known(item(3)))
    }
}
