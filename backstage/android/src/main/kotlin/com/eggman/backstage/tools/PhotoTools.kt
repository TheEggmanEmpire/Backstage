package com.eggman.backstage.tools

import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.media.AndroidPhotoLibrary
import com.eggman.backstage.media.MediaDates
import com.eggman.backstage.media.MediaFilter
import com.eggman.backstage.media.MediaFolders
import com.eggman.backstage.media.MediaItem
import com.eggman.backstage.media.MediaKinds
import com.eggman.backstage.media.MediaRequests
import com.eggman.backstage.media.MediaType
import com.eggman.backstage.media.PhotoLibrary
import com.eggman.backstage.media.Place
import com.eggman.backstage.media.PlaceIndex
import com.eggman.backstage.media.findNearby
import com.eggman.backstage.media.oneLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.Locale

/** What the media tools share: longest answer to the model and the chat's files. */
internal object MediaToolSupport {
    const val MAX_TEXT = 30_000

    val files: (ToolContext) -> AgentFiles = { ctx -> AgentFiles.of(Backstage.context.filesDir, ctx.taskRequest) }

    /** Runs [block] off the main thread; an [IOException] becomes an error the model can read. */
    suspend fun io(block: suspend () -> ToolResult): ToolResult = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: IOException) {
            ToolResult.error(e.message ?: "The file could not be read.")
        } catch (e: IllegalArgumentException) {
            throw e as? ToolArgumentException ?: ToolArgumentException(e.message ?: "Invalid value")
        }
    }

    fun zone(ctx: ToolContext): ZoneId = ZoneId.of(ctx.services.timeZoneId())
}

/** The phone's photos and videos. */
object PhotoTools {
    const val VIEW_SIDE = 1568
    const val MAX_DELETE = 50
    const val MAX_PICK = 20
    private const val LIST_MAX = 100
    private const val NEAR_ITEMS = 20_000

    private val androidLibrary: () -> PhotoLibrary? = { runCatching { AndroidPhotoLibrary(Backstage.context) }.getOrNull() }
    private val placeIndex by lazy { PlaceIndex(File(Backstage.context.cacheDir, "photo-places")) }

    fun all(): List<Tool> = all(androidLibrary, MediaToolSupport.files) { placeIndex }

    internal fun all(library: () -> PhotoLibrary?, files: (ToolContext) -> AgentFiles, index: () -> PlaceIndex): List<Tool> {
        fun tool(
            name: String, description: String, schema: JSONObject, mutating: Boolean = false, guarded: Boolean = true,
            needsAccess: Boolean = true, body: suspend (ToolContext, Args, PhotoLibrary) -> ToolResult,
        ): Tool = object : Tool {
            override val name = name
            override val description = description
            override val schema = schema
            override val targets = emptySet<TargetKind>()
            override val mutating = mutating
            override val guarded = guarded
            override val offered: Boolean get() = runCatching { library()?.let { !needsAccess || it.allowed } }.getOrNull() == true
            override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
                val lib = library() ?: return ToolResult.error("Photos are not available here.")
                if (needsAccess && !lib.allowed)
                    return ToolResult.error("Backstage may not see the photos. The user can allow it in Settings → Setup checklist → Photos and videos.")
                return MediaToolSupport.io { body(ctx, args, lib) }
            }
        }

        val type = "type" to Schema.enum("What to look for. Default: all", "photo", "video", "all")
        val from = "from" to Schema.str("First day or time, YYYY-MM-DD or YYYY-MM-DD HH:MM")
        val to = "to" to Schema.str("Last day or time (included)")

        return listOf(
            tool("photos_list", "List photos and videos of the phone, newest first: id, name, album, date, size, dimensions and duration.", Schema.obj(
                type, from, to, "album" to Schema.str("Exact album name from photos_albums"), "name" to Schema.str("Part of the file name"),
                "limit" to Schema.int("1-$LIST_MAX, default 30"), "offset" to Schema.int("Items to skip, for the next page"),
            )) { ctx, a, lib ->
                val zone = MediaToolSupport.zone(ctx)
                val limit = (a.optInt("limit") ?: 30).coerceIn(1, LIST_MAX)
                val offset = (a.optInt("offset") ?: 0).coerceAtLeast(0)
                val found = lib.list(filter(a, zone), limit + 1, offset)
                val more = found.size > limit
                val o = JSONObject().put("count", minOf(found.size, limit))
                    .put("items", JSONArray(found.take(limit).map { describe(it, zone) }))
                if (more) o.put("next_offset", offset + limit)
                listed(o, lib, offset)
            },
            tool("photos_albums", "List the albums (folders) with photos and videos, with their number of items and newest date.", Schema.obj()) { ctx, _, lib ->
                val zone = MediaToolSupport.zone(ctx)
                val albums = lib.albums()
                val o = JSONObject().put("count", albums.size).put("albums", JSONArray(albums.take(200).map {
                    JSONObject().put("name", oneLine(it.name)).put("items", it.count).put("newest", MediaDates.show(it.newestMs, zone))
                }))
                if (albums.size > 200) o.put("note", "Only the 200 most recent albums are shown.")
                listed(o, lib)
            },
            tool("photo_view", "Look at one photo, or at one frame of a video.", Schema.obj(
                "id" to Schema.int("Id from photos_list or photos_near"), "second" to Schema.num("Video only: the second to show. Default 0"),
                required = listOf("id"),
            )) { ctx, a, lib ->
                if (!ctx.visionEnabled) return@tool ToolResult.error("The model cannot see images. The user can turn on screenshots in Settings → Screen & screenshots.")
                val item = one(lib, a)
                val at = ((a.optDouble("second") ?: 0.0) * 1000).toLong().coerceAtLeast(0)
                if (item.video && item.durationMs in 1..at) throw ToolArgumentException("the video is only ${item.durationMs / 1000.0} s long")
                val zone = MediaToolSupport.zone(ctx)
                ToolResult(describe(item, zone).toString(), image = lib.view(item, if (item.video) at else 0, VIEW_SIDE))
            },
            tool("photos_near", "Find photos and videos taken near a place. Uses the position stored in the files, so items without one are not found.", Schema.obj(
                "place" to Schema.str("Name of a place or an address"), "latitude" to Schema.num("Instead of place"), "longitude" to Schema.num("Instead of place"),
                "radius_km" to Schema.num("0.05-500, default 5"), type, from, to, "limit" to Schema.int("1-$LIST_MAX, default 30"),
            ), body = { ctx, a, lib -> near(ctx, a, lib, index()) }),
            tool("photo_export", "Copy the unchanged file of a photo or video to this chat's files, to work on it or send it.", Schema.obj(
                "id" to Schema.int("Id from photos_list or photos_near"), required = listOf("id"),
            ), mutating = true) { ctx, a, lib ->
                val item = one(lib, a)
                if (item.sizeBytes > AgentFiles.MAX_BYTES) return@tool ToolResult.error("${oneLine(item.name)} is larger than ${AgentFiles.MAX_BYTES / 1_048_576} MB.")
                val saved = lib.open(item).use { files(ctx).save(item.name, it) }
                ToolResult("Saved as “${saved.name}” (${size(saved.length())}) in this chat's files." +
                    if (lib.placesAllowed) "" else " Android removed the place it was taken at, because Backstage may not read places.")
            },
            tool("photo_import", "Add a photo or video from this chat's files to the phone's gallery.", Schema.obj(
                "name" to Schema.str("File name from files_list"),
                "album" to Schema.str("Album such as “Trips” or “DCIM/Trips”. Default: Backstage"), required = listOf("name"),
            ), mutating = true, guarded = false) { ctx, a, lib ->
                val file = files(ctx).get(a.string("name"))
                val head = file.inputStream().use { it.readNBytes(MediaKinds.HEAD_BYTES) }
                val kind = MediaKinds.of(head) ?: return@tool ToolResult.error("“${file.name}” is not a photo or video Android's gallery knows.")
                val folder = MediaFolders.of(a.optString("album"), kind.video)
                val name = lib.add(file, MediaKinds.fileName(file.name, kind), kind, folder)
                ToolResult("Added “${oneLine(name)}” to $folder.")
            },
            tool("photo_delete", "Move photos or videos to the phone's trash, where they can be restored for 30 days. The phone asks its user, " +
                "first with the names and then in Android's own window, so do not call confirm_action first.", Schema.obj(
                "ids" to Schema.arr("Up to $MAX_DELETE ids from photos_list or photos_near", Schema.int("Id")), required = listOf("ids"),
            ), mutating = true) { ctx, a, lib -> delete(ctx, a, lib) },
            tool("photos_pick", "Let the user choose photos or videos in Android's photo picker; the chosen files are copied to this chat's files.", Schema.obj(
                "max" to Schema.int("1-$MAX_PICK, default 1"), type,
            ), mutating = true, needsAccess = false) { ctx, a, lib ->
                if (ctx.taskRequest?.interactive == false) return@tool ToolResult.error("Nobody is at the phone to choose photos in this task.")
                val max = (a.optInt("max") ?: 1).coerceIn(1, MAX_PICK)
                when (val r = lib.pick(max, type(a))) {
                    is MediaRequests.Result.Declined -> ToolResult.error("The user chose nothing. Do not ask again unless the user wants to.")
                    is MediaRequests.Result.Unanswered -> ToolResult.error(r.why)
                    is MediaRequests.Result.Done -> {
                        val names = ArrayList<String>()
                        val failed = ArrayList<String>()
                        r.uris.take(max).forEach { uri ->
                            currentCoroutineContext().ensureActive()
                            try {
                                val (name, input) = lib.openPicked(uri)
                                names += input.use { files(ctx).save(name, it) }.name
                            } catch (e: IOException) {
                                failed += e.message ?: "One item could not be read."
                            }
                        }
                        val text = (if (names.isEmpty()) "" else "In this chat's files: ${names.joinToString { "“$it”" }}.") +
                            failed.joinToString("") { "\nNot copied: $it" }
                        ToolResult(text.trim(), isError = names.isEmpty())
                    }
                }
            },
        )
    }

    private fun type(a: Args): MediaType = when (a.optString("type")?.lowercase(Locale.ROOT)) {
        null, "all" -> MediaType.ALL
        "photo" -> MediaType.PHOTO
        "video" -> MediaType.VIDEO
        else -> throw ToolArgumentException("type must be photo, video or all")
    }

    private fun filter(a: Args, zone: ZoneId): MediaFilter {
        val from = a.optString("from")?.let { MediaDates.parse(it, zone) }
        val until = a.optString("to")?.let { MediaDates.parse(it, zone, end = true) }
        if (from != null && until != null && from >= until) throw ToolArgumentException("from is after to")
        return MediaFilter(type(a), from, until, a.optString("album"), a.optString("name"))
    }

    private fun one(lib: PhotoLibrary, a: Args): MediaItem {
        val id = id(a.json.opt("id"))
        return lib.find(listOf(id)).firstOrNull() ?: throw IOException(gone(listOf(id), lib))
    }

    private fun id(value: Any?): Long = when (value) {
        is Int, is Long -> (value as Number).toLong()
        else -> value?.toString()?.trim()?.toBigDecimalOrNull()?.let { runCatching { it.longValueExact() }.getOrNull() }
    }?.takeIf { it > 0 } ?: throw ToolArgumentException("an id from photos_list is a positive number")

    private fun gone(ids: List<Long>, lib: PhotoLibrary) = "No photo or video with id ${ids.joinToString()}." +
        (if (lib.partial) " The user lets Backstage see only selected items." else "") + " photos_list shows the current ids."

    private fun describe(item: MediaItem, zone: ZoneId): JSONObject = JSONObject().put("id", item.id).put("type", if (item.video) "video" else "photo")
        .put("name", oneLine(item.name)).put("album", oneLine(item.album)).put("date", MediaDates.show(item.takenMs, zone))
        .put("size", size(item.sizeBytes)).put("dimensions", "${item.width}x${item.height}")
        .apply { if (item.video) put("duration_s", item.durationMs / 1000.0) }

    private fun size(bytes: Long): String =
        if (bytes < 1_048_576) "${(bytes + 1023) / 1024} KB" else String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)

    /** [offset]: where a list that can be continued starts; its count and next offset then follow from what is returned. */
    private fun listed(o: JSONObject, lib: PhotoLibrary, offset: Int? = null): ToolResult {
        if (lib.partial) o.put("access", "The user lets Backstage see only selected photos and videos; there may be more on the phone.")
        // Fewer items rather than text cut in the middle of one.
        val items = o.optJSONArray("items") ?: o.optJSONArray("albums")
        var cut = 0
        while (items != null && items.length() > 1 && o.toString().length > MediaToolSupport.MAX_TEXT) {
            items.remove(items.length() - 1)
            cut++
            if (offset != null) o.put("count", items.length()).put("next_offset", offset + items.length())
        }
        if (cut > 0) o.put("left_out", "$cut more, because the answer would be too long. " +
            if (offset != null) "Continue with next_offset." else "Ask for fewer or narrow the search.")
        return ToolResult(o.toString(), data = o)
    }

    private suspend fun near(ctx: ToolContext, a: Args, lib: PhotoLibrary, index: PlaceIndex): ToolResult {
        if (!lib.placesAllowed) return ToolResult.error("Backstage may not read where photos were taken. The user can allow it in Settings → Setup checklist → Photos and videos.")
        val latitude = a.optDouble("latitude")
        val longitude = a.optDouble("longitude")
        val radius = a.optDouble("radius_km") ?: 5.0
        if (!(radius >= 0.05 && radius <= 500.0)) throw ToolArgumentException("radius_km must be 0.05 to 500")
        val zone = MediaToolSupport.zone(ctx)
        val filter = filter(a, zone)
        val name = a.optString("place")?.trim()?.take(200)
        val (label, center) = when {
            latitude != null && longitude != null -> "$latitude, $longitude" to Place(latitude, longitude)
            latitude != null || longitude != null -> throw ToolArgumentException("give both latitude and longitude")
            name.isNullOrEmpty() -> throw ToolArgumentException("give place, or latitude and longitude")
            else -> lib.geocode(name) ?: return ToolResult.error("No place called “${oneLine(name)}” was found. Try a more exact name, or latitude and longitude.")
        }
        if (!center.valid) throw ToolArgumentException("latitude must be -90 to 90 and longitude -180 to 180")
        val items = lib.list(filter, NEAR_ITEMS + 1)
        val job = currentCoroutineContext()
        val r = findNearby(items.take(NEAR_ITEMS), center, radius, index, lib::place, beforeRead = { job.ensureActive() })
        val limit = (a.optInt("limit") ?: 30).coerceIn(1, LIST_MAX)
        val o = JSONObject().put("place", oneLine(label)).put("latitude", center.latitude).put("longitude", center.longitude).put("radius_km", radius)
            .put("found", r.hits.size)
            .put("items", JSONArray(r.hits.take(limit).map { (item, km) -> describe(item, zone).put("distance_km", Math.round(km * 100) / 100.0) }))
            .put("checked", r.checked).put("without_place", r.withoutPlace)
        if (r.unreadable > 0) o.put("unreadable", r.unreadable)
        if (r.unchecked > 0) o.put("not_checked_yet", "${r.unchecked} older items. Call again to go on, or narrow the dates.")
        if (items.size > NEAR_ITEMS) o.put("note", "Only the newest $NEAR_ITEMS items are searched. Use from and to for older ones.")
        return listed(o, lib)
    }

    private suspend fun delete(ctx: ToolContext, a: Args, lib: PhotoLibrary): ToolResult {
        val given = a.optArray("ids") ?: throw ToolArgumentException("ids must be a list of ids")
        val ids = (0 until given.length()).map { id(given.opt(it)) }.distinct()
        if (ids.isEmpty() || ids.size > MAX_DELETE) throw ToolArgumentException("give 1 to $MAX_DELETE ids")
        val items = lib.find(ids)
        if (items.size < ids.size) return ToolResult.error(gone(ids - items.map { it.id }.toSet(), lib) + " Nothing was deleted.")
        val zone = MediaToolSupport.zone(ctx)
        val what = "${items.size} ${if (items.none { it.video }) "photo" else if (items.all { it.video }) "video" else "item"}${if (items.size == 1) "" else "s"}"
        val question = "Move $what to the trash? They can be restored for 30 days.\n" +
            items.joinToString("\n") { "${oneLine(it.name)} (${oneLine(it.album)}, ${MediaDates.show(it.takenMs, zone)})" }
        if (question.length > MAX_QUESTION) return ToolResult.error("The names are too long to show in one question. Delete fewer items at once.")
        if (ctx.taskRequest?.interactive == false) return ToolResult.error("Nobody is at the phone to confirm this in Android's window. Nothing was deleted.")
        ctx.approveOrRefuse(question) { false }?.let { return it }
        return when (val r = lib.trash(items)) {
            is MediaRequests.Result.Done -> ToolResult("Moved $what to the trash. The user can restore them in the gallery's trash for 30 days.")
            is MediaRequests.Result.Declined -> ToolResult.error("Not done: the user declined in Android's window. Do not retry it unless the user asks again.")
            is MediaRequests.Result.Unanswered -> ToolResult.error("Nothing was deleted. ${r.why}")
        }
    }

    private const val MAX_QUESTION = 3_900
}
