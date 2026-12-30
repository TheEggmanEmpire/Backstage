package com.eggman.backstage.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.location.Geocoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import com.eggman.backstage.exec.ScreenImage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/** The phone's photos and videos, as far as the user lets the app see them. Failures are [IOException]s with a readable text. */
interface PhotoLibrary {
    /** The user allowed access to all photos and videos, or to some of them ([partial]). */
    val allowed: Boolean
    val partial: Boolean
    /** The app may read where a photo was taken. */
    val placesAllowed: Boolean

    /** Newest first. */
    fun list(filter: MediaFilter, limit: Int, offset: Int = 0): List<MediaItem>
    fun albums(): List<MediaAlbum>
    fun find(ids: List<Long>): List<MediaItem>
    /** The picture, or the frame [atMs] into a video, with its longer side at most [maxSide] pixels. */
    fun view(item: MediaItem, atMs: Long, maxSide: Int): ScreenImage
    /** The unchanged file, with its position when [placesAllowed]. */
    fun open(item: MediaItem): InputStream
    /** The content: address of [item] for a player. */
    fun address(item: MediaItem): String
    fun place(item: MediaItem): Place?
    suspend fun geocode(place: String): Pair<String, Place>?
    /** Adds [file] to the library folder [folder] and returns the name it got. */
    fun add(file: File, name: String, kind: MediaKinds.Kind, folder: String): String
    /** Android asks its user to move [items] to the trash. */
    suspend fun trash(items: List<MediaItem>): MediaRequests.Result
    /** The user chooses up to [max] items in Android's photo picker. */
    suspend fun pick(max: Int, type: MediaType): MediaRequests.Result
    fun openPicked(uri: Uri): Pair<String, InputStream>
}

class AndroidPhotoLibrary(private val context: Context) : PhotoLibrary {
    private val resolver: ContentResolver get() = context.contentResolver
    private val all: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    override val allowed: Boolean get() = full || partial
    private val full get() = granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO)
    @get:SuppressLint("InlinedApi")
    override val partial: Boolean
        get() = Build.VERSION.SDK_INT >= 34 && !full && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    override val placesAllowed: Boolean get() = granted(Manifest.permission.ACCESS_MEDIA_LOCATION)

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun list(filter: MediaFilter, limit: Int, offset: Int): List<MediaItem> = query(MediaSelection.of(filter), limit, offset)

    override fun find(ids: List<Long>): List<MediaItem> {
        if (ids.isEmpty()) return emptyList()
        val found = query(MediaSelection.ofIds(ids), ids.size, 0).associateBy { it.id }
        return ids.mapNotNull { found[it] }
    }

    override fun albums(): List<MediaAlbum> {
        val sql = MediaSelection.of(MediaFilter())
        val columns = arrayOf(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED)
        val albums = LinkedHashMap<String, MediaAlbum>()
        rows(columns, sql, null, 0) { c ->
            val name = c.getString(0).orEmpty()
            val at = if (c.isNull(1)) c.getLong(2) * 1000 else c.getLong(1)
            albums.merge(name, MediaAlbum(name, 1, at)) { a, b -> a.copy(count = a.count + 1, newestMs = max(a.newestMs, b.newestMs)) }
        }
        return albums.values.sortedByDescending { it.newestMs }
    }

    private fun query(sql: MediaSelection.Sql, limit: Int, offset: Int): List<MediaItem> {
        val items = ArrayList<MediaItem>()
        rows(COLUMNS, sql, limit, offset) { c ->
            val turned = c.getInt(10) % 180 != 0
            val width = c.getInt(7)
            val height = c.getInt(8)
            items += MediaItem(
                id = c.getLong(0),
                video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO,
                name = c.getString(2).orEmpty(),
                album = c.getString(3).orEmpty(),
                takenMs = if (c.isNull(4)) c.getLong(5) * 1000 else c.getLong(4),
                modifiedS = c.getLong(5),
                sizeBytes = c.getLong(6),
                width = if (turned) height else width,
                height = if (turned) width else height,
                durationMs = c.getLong(9),
                mime = c.getString(11).orEmpty(),
            )
        }
        return items
    }

    private fun rows(columns: Array<String>, sql: MediaSelection.Sql, limit: Int?, offset: Int, row: (Cursor) -> Unit) {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sql.where)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, sql.args.toTypedArray())
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaSelection.NEWEST_FIRST)
            if (limit != null) {
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            }
        }
        val cursor = guard { resolver.query(all, columns, args, null) } ?: throw IOException("The media library does not answer. Try again.")
        cursor.use { while (it.moveToNext()) row(it) }
    }

    private fun uri(item: MediaItem): Uri = ContentUris.withAppendedId(
        if (item.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, item.id)

    override fun address(item: MediaItem): String = uri(item).toString()

    /** Without the permission for positions Android hands out the file with its position removed. */
    private fun original(item: MediaItem): Uri = uri(item).let { if (placesAllowed) MediaStore.setRequireOriginal(it) else it }

    override fun open(item: MediaItem): InputStream =
        guard { resolver.openInputStream(original(item)) } ?: throw IOException("${item.name} cannot be opened")

    override fun view(item: MediaItem, atMs: Long, maxSide: Int): ScreenImage {
        val bitmap = guard {
            if (item.video) frame(item, atMs, maxSide)
            else ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri(item))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (w, h) = fit(info.size.width, info.size.height, maxSide)
                decoder.setTargetSize(w, h)
            }
        } ?: throw IOException("${item.name} cannot be shown")
        try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            return ScreenImage(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), "image/jpeg", bitmap.width, bitmap.height, bitmap.width, bitmap.height)
        } finally {
            bitmap.recycle()
        }
    }

    private fun frame(item: MediaItem, atMs: Long, maxSide: Int): Bitmap? = retriever(uri(item)) { r ->
        val (w, h) = if (item.width > 0 && item.height > 0) fit(item.width, item.height, maxSide) else maxSide to maxSide
        r.getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
    }

    private fun <T> retriever(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            return block(r)
        } finally {
            r.release()
        }
    }

    override fun place(item: MediaItem): Place? = guard {
        if (item.video) Place.ofVideo(retriever(original(item)) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) })
        else open(item).use { input ->
            val at = FloatArray(2)
            if (ExifInterface(input).getLatLong(at)) Place.of(at[0].toDouble(), at[1].toDouble()) else null
        }
    }

    override suspend fun geocode(place: String): Pair<String, Place>? {
        if (!Geocoder.isPresent()) throw IOException("This phone has no service that finds places by name. Give latitude and longitude.")
        val found = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { result ->
                Geocoder(context).getFromLocationName(place, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<android.location.Address>) { if (result.isActive) result.resume(Result.success(addresses.toList())) }
                    override fun onError(message: String?) { if (result.isActive) result.resume(Result.failure(IOException())) }
                })
            }
        }?.getOrNull() ?: throw IOException("Places cannot be looked up right now. Give latitude and longitude, or try again.")
        val a = found.firstOrNull() ?: return null
        return (a.getAddressLine(0) ?: a.featureName ?: place) to Place(a.latitude, a.longitude)
    }

    override fun add(file: File, name: String, kind: MediaKinds.Kind, folder: String): String {
        val collection = if (kind.video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, kind.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = guard { resolver.insert(collection, values) } ?: throw IOException("Android did not accept $name for $folder")
        var done = false
        try {
            guard { resolver.openOutputStream(uri) }?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw IOException("$name cannot be stored in $folder")
            guard { resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
            done = true
        } finally {
            if (!done) runCatching { resolver.delete(uri, null, null) }
        }
        return resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
    }

    override suspend fun trash(items: List<MediaItem>): MediaRequests.Result {
        val request = guard { MediaStore.createTrashRequest(resolver, items.map(::uri), true) }
        return MediaRequests.ask(context, MediaRequests.Request.Confirm(request.intentSender), "Confirm in Android's dialog to move ${items.size} item(s) to the trash.")
    }

    override suspend fun pick(max: Int, type: MediaType): MediaRequests.Result =
        MediaRequests.ask(context, MediaRequests.Request.Pick(max.coerceAtMost(MediaStore.getPickImagesMaxLimit()), type), "Choose the photos the agent may use.")

    override fun openPicked(uri: Uri): Pair<String, InputStream> {
        val name = guard { resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null) }
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "photo"
        return name to (guard { resolver.openInputStream(uri) } ?: throw IOException("$name cannot be opened"))
    }

    /** Media code throws many kinds of exceptions for unreadable files and missing access. */
    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (_: SecurityException) {
        throw IOException("Android refused access to this item. The user may have limited which photos Backstage sees.")
    } catch (e: RuntimeException) {
        throw IOException("The media library could not do this: ${e.message ?: e.javaClass.simpleName}")
    }

    companion object {
        private val COLUMNS = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.ORIENTATION, MediaStore.MediaColumns.MIME_TYPE,
        )

        /** [width] x [height] made smaller, never larger, so that its longer side is at most [maxSide]. */
        fun fit(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
            val scale = (maxSide.toDouble() / max(width, height).coerceAtLeast(1)).coerceAtMost(1.0)
            return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
        }
    }
}
