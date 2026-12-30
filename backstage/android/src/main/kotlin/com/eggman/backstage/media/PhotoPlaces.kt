package com.eggman.backstage.media

import java.io.File
import java.io.IOException
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Place(val latitude: Double, val longitude: Double) {
    val valid: Boolean get() = latitude in -90.0..90.0 && longitude in -180.0..180.0

    /** Great-circle distance in kilometres. */
    fun distanceKm(other: Place): Double {
        val a = Math.toRadians(latitude)
        val b = Math.toRadians(other.latitude)
        val h = sin((b - a) / 2).pow(2) + cos(a) * cos(b) * sin(Math.toRadians(other.longitude - longitude) / 2).pow(2)
        return 2 * 6371.0088 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    companion object {
        private val ISO_6709 = Regex("^([+-]\\d{2}(?:\\.\\d+)?)([+-]\\d{3}(?:\\.\\d+)?)")

        /** The position a video file carries, such as “+52.5200+013.4050/”. */
        fun ofVideo(text: String?): Place? = text?.let { ISO_6709.find(it.trim()) }
            ?.let { Place(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }?.real()

        /** Cameras without a fix write 0, 0. */
        private fun Place.real(): Place? = takeIf { it.valid && !(it.latitude == 0.0 && it.longitude == 0.0) }
        fun of(latitude: Double, longitude: Double): Place? = Place(latitude, longitude).real()
    }
}

/**
 * Remembers where photos were taken, so a search opens each file only once. An entry counts as long as the file's change
 * time is the same; a photo without a position is remembered too. [file] is private to the app; an unreadable one is
 * built again.
 */
class PlaceIndex(private val file: File, private val maxEntries: Int = 50_000) {
    private data class Entry(val modifiedS: Long, val place: Place?)

    private val entries: LinkedHashMap<Long, Entry> by lazy { read() }
    private var changed = false

    @Synchronized fun known(item: MediaItem): Boolean = entries[item.id]?.modifiedS == item.modifiedS

    @Synchronized fun place(item: MediaItem): Place? = entries[item.id]?.takeIf { it.modifiedS == item.modifiedS }?.place

    @Synchronized fun put(item: MediaItem, place: Place?) {
        entries.remove(item.id)
        entries[item.id] = Entry(item.modifiedS, place)
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        changed = true
    }

    @Synchronized fun save() {
        if (!changed) return
        val part = File(file.path + ".part")
        try {
            file.parentFile?.mkdirs()
            part.bufferedWriter().use { out ->
                entries.forEach { (id, e) -> out.write("$id ${e.modifiedS}${e.place?.let { " ${it.latitude} ${it.longitude}" }.orEmpty()}\n") }
            }
            if (part.renameTo(file)) changed = false
        } catch (_: IOException) {
            // Only a cache: the next search reads the files again.
        } finally {
            part.delete()
        }
    }

    private fun read(): LinkedHashMap<Long, Entry> {
        val map = LinkedHashMap<Long, Entry>()
        runCatching {
            file.forEachLine { line ->
                val p = line.split(' ')
                val id = p[0].toLongOrNull()
                val modified = p.getOrNull(1)?.toLongOrNull()
                if (id != null && modified != null && (p.size == 2 || p.size == 4)) {
                    val place = if (p.size == 4) Place.of(p[2].toDoubleOrNull() ?: 0.0, p[3].toDoubleOrNull() ?: 0.0) else null
                    map[id] = Entry(modified, place)
                }
            }
        }
        return map
    }
}

/** The outcome of one search by place. */
data class NearbyResult(
    val hits: List<Pair<MediaItem, Double>>,
    val checked: Int,
    val withoutPlace: Int,
    /** Files that could not be read. */
    val unreadable: Int,
    /** Files left for the next call because the time or the number of files to open ran out. */
    val unchecked: Int,
)

/**
 * Finds the [items] within [radiusKm] of [center]. Opens at most [maxReads] files that [index] does not know and stops
 * opening more after [maxMs]; [beforeRead] runs before each one (cancellation).
 */
suspend fun findNearby(
    items: List<MediaItem>, center: Place, radiusKm: Double, index: PlaceIndex, read: (MediaItem) -> Place?,
    maxReads: Int = 3_000, maxMs: Long = 40_000, clock: () -> Long = System::currentTimeMillis, beforeRead: suspend () -> Unit = {},
): NearbyResult {
    val hits = ArrayList<Pair<MediaItem, Double>>()
    var checked = 0; var without = 0; var unreadable = 0; var unchecked = 0; var reads = 0
    val start = clock()
    try {
        for (item in items) {
            if (!index.known(item)) {
                if (reads >= maxReads || clock() - start > maxMs) { unchecked++; continue }
                beforeRead()
                reads++
                try {
                    index.put(item, read(item))
                } catch (_: IOException) {
                    unreadable++
                    continue
                }
            }
            checked++
            val place = index.place(item)
            if (place == null) without++ else place.distanceKm(center).let { if (it <= radiusKm) hits += item to it }
        }
    } finally {
        index.save()
    }
    return NearbyResult(hits, checked, without, unreadable, unchecked)
}
