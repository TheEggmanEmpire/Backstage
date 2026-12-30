package com.eggman.backstage.media

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** One photo or video of the phone's media library. [width] and [height] are as shown, after rotation. */
data class MediaItem(
    val id: Long,
    val video: Boolean,
    val name: String,
    val album: String,
    /** When it was taken, else when the file was last changed. */
    val takenMs: Long,
    val modifiedS: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long = 0,
    val mime: String = "",
)

data class MediaAlbum(val name: String, val count: Int, val newestMs: Long)

enum class MediaType { PHOTO, VIDEO, ALL }

/** What photos_list and photos_near look for. The dates are instants: [fromMs] is included, [untilMs] is not. */
data class MediaFilter(
    val type: MediaType = MediaType.ALL,
    val fromMs: Long? = null,
    val untilMs: Long? = null,
    val album: String? = null,
    val name: String? = null,
)

/** Builds the media library's selection. Every value travels as an argument, never inside the SQL text. */
object MediaSelection {
    data class Sql(val where: String, val args: List<String>)

    private const val IMAGE = 1 // MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
    private const val VIDEO = 3 // MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
    const val NEWEST_FIRST = "datetaken DESC, date_modified DESC, _id DESC"

    fun of(filter: MediaFilter): Sql {
        val args = ArrayList<String>()
        val where = ArrayList<String>()
        where += when (filter.type) {
            MediaType.PHOTO -> "media_type = $IMAGE"
            MediaType.VIDEO -> "media_type = $VIDEO"
            MediaType.ALL -> "media_type IN ($IMAGE, $VIDEO)"
        }
        // The capture time is unknown for downloads and screenshots of some apps: their file time (seconds) counts then.
        filter.fromMs?.let {
            where += "(datetaken >= ? OR (datetaken IS NULL AND date_modified >= ?))"
            args += it.toString(); args += Math.floorDiv(it + 999, 1000L).toString()
        }
        filter.untilMs?.let {
            where += "(datetaken < ? OR (datetaken IS NULL AND date_modified < ?))"
            args += it.toString(); args += Math.floorDiv(it + 999, 1000L).toString()
        }
        filter.album?.let { where += "bucket_display_name = ? COLLATE NOCASE"; args += it }
        filter.name?.let { where += "_display_name LIKE ? ESCAPE '\\'"; args += "%${escapeLike(it)}%" }
        return Sql(where.joinToString(" AND "), args)
    }

    fun ofIds(ids: List<Long>): Sql =
        Sql("media_type IN ($IMAGE, $VIDEO) AND _id IN (${ids.joinToString(",") { "?" }})", ids.map(Long::toString))

    fun escapeLike(text: String): String = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}

/** Dates as the user says them, in the phone's time zone. */
object MediaDates {
    private val SHOWN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    fun show(ms: Long, zone: ZoneId): String = SHOWN.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** The first instant [text] names; with [end] the first instant after it (a day for a date, a minute for a time). */
    fun parse(text: String, zone: ZoneId, end: Boolean = false): Long {
        val value = text.trim().replace(' ', 'T')
        try {
            val start = if ('T' in value) LocalDateTime.parse(value).let { if (end) it.plusMinutes(1) else it }
                else LocalDate.parse(value).let { if (end) it.plusDays(1) else it }.atStartOfDay()
            return start.atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("“${text.take(40)}” is not a date. Use YYYY-MM-DD or YYYY-MM-DD HH:MM.")
        }
    }
}

/** Names from files and contacts for one line of a question or a list: no line breaks or invisible characters. */
fun oneLine(text: String): String = buildString {
    text.codePoints().forEach { c ->
        when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> append(' ')
            Character.FORMAT -> Unit
            else -> appendCodePoint(c)
        }
    }
}.replace(Regex("\\s+"), " ").trim()

/** Recognises images and videos by their first bytes, whatever the file is called. */
object MediaKinds {
    data class Kind(val mime: String, val extensions: List<String>) {
        val video: Boolean get() = mime.startsWith("video/")
    }

    const val HEAD_BYTES = 64

    private val JPEG = Kind("image/jpeg", listOf("jpg", "jpeg"))
    private val PNG = Kind("image/png", listOf("png"))
    private val GIF = Kind("image/gif", listOf("gif"))
    private val WEBP = Kind("image/webp", listOf("webp"))
    private val HEIC = Kind("image/heic", listOf("heic", "heif"))
    private val AVIF = Kind("image/avif", listOf("avif"))
    private val MP4 = Kind("video/mp4", listOf("mp4", "m4v"))
    private val QUICKTIME = Kind("video/quicktime", listOf("mov"))
    private val THREE_GP = Kind("video/3gpp", listOf("3gp"))
    private val WEBM = Kind("video/webm", listOf("webm"))
    private val MKV = Kind("video/x-matroska", listOf("mkv"))

    fun of(head: ByteArray): Kind? {
        val text = String(head, Charsets.ISO_8859_1)
        return when {
            text.startsWith("\u00FF\u00D8\u00FF") -> JPEG
            text.startsWith("\u0089PNG\r\n\u001A\n") -> PNG
            text.startsWith("GIF87a") || text.startsWith("GIF89a") -> GIF
            text.startsWith("RIFF") && text.startsWith("WEBP", 8) -> WEBP
            text.startsWith("\u001A\u0045\u00DF\u00A3") -> if ("webm" in text) WEBM else MKV
            text.startsWith("ftyp", 4) -> when (text.drop(8).take(4)) {
                "heic", "heix", "heim", "heis", "mif1", "msf1", "hevc" -> if ("avif" in text) AVIF else HEIC
                "avif", "avis" -> AVIF
                "M4A ", "M4B ", "M4P " -> null
                "qt  " -> QUICKTIME
                "3gp4", "3gp5", "3gp6", "3g2a" -> THREE_GP
                else -> MP4
            }
            else -> null
        }
    }

    /** [name] with an extension that fits [kind]. */
    fun fileName(name: String, kind: Kind): String =
        if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) in kind.extensions) name else "$name.${kind.extensions.first()}"
}

/** Where photo_import may put a file. */
object MediaFolders {
    private val TOPS = listOf("Pictures", "DCIM", "Movies")

    /** The library folder for [album] (“Trips”, “DCIM/Trips”; null: Backstage's own). Throws [IllegalArgumentException]. */
    fun of(album: String?, video: Boolean): String {
        val home = if (video) "Movies" else "Pictures"
        if (album.isNullOrBlank()) return "$home/Backstage"
        val parts = album.trim().trim('/').split('/')
        val bad = parts.any { p -> p.isBlank() || p != p.trim() || p.startsWith(".") || p.length > 80 || p.any { it.isISOControl() || it in "\\:*?\"<>|" } }
        require(!bad && parts.size <= 5) { "“${oneLine(album).take(80)}” is not an album name. Use a name such as “Trips” or “DCIM/Trips”." }
        val top = TOPS.firstOrNull { it.equals(parts.first(), ignoreCase = true) } ?: return "$home/${parts.joinToString("/")}"
        require(video || top != "Movies") { "Photos cannot be stored in Movies. Use Pictures or DCIM." }
        return (listOf(top) + parts.drop(1)).joinToString("/")
    }
}
