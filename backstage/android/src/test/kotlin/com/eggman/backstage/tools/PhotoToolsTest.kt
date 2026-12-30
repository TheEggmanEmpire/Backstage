package com.eggman.backstage.tools

import android.net.Uri
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.exec.ScreenImage
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.media.MediaAlbum
import com.eggman.backstage.media.MediaFilter
import com.eggman.backstage.media.MediaItem
import com.eggman.backstage.media.MediaKinds
import com.eggman.backstage.media.MediaRequests
import com.eggman.backstage.media.MediaType
import com.eggman.backstage.media.PhotoLibrary
import com.eggman.backstage.media.Place
import com.eggman.backstage.media.PlaceIndex
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

/** A library in memory. */
class FakePhotoLibrary : PhotoLibrary {
    override var allowed = true
    override var partial = false
    override var placesAllowed = true
    val items = ArrayList<MediaItem>()
    val places = HashMap<Long, Place>()
    val calls = ArrayList<String>()
    var filter: MediaFilter? = null
    var trashResult: MediaRequests.Result = MediaRequests.Result.Done()
    var pickResult: MediaRequests.Result = MediaRequests.Result.Declined

    override fun list(filter: MediaFilter, limit: Int, offset: Int) = items.drop(offset).take(limit).also { this.filter = filter }
    override fun albums() = items.groupBy { it.album }.map { (n, l) -> MediaAlbum(n, l.size, l.maxOf { it.takenMs }) }
    override fun find(ids: List<Long>) = ids.mapNotNull { id -> items.firstOrNull { it.id == id } }
    override fun view(item: MediaItem, atMs: Long, maxSide: Int) = ScreenImage("eA==", "image/jpeg", 10, 10, 10, 10).also { calls += "view ${item.id} $atMs $maxSide" }
    override fun open(item: MediaItem): InputStream = "bytes of ${item.id}".byteInputStream()
    override fun address(item: MediaItem) = "content://media/${item.id}"
    override fun place(item: MediaItem) = places[item.id]
    override suspend fun geocode(place: String) = if (place == "Berlin") "Berlin, Germany" to Place(52.52, 13.405) else null
    override fun add(file: File, name: String, kind: MediaKinds.Kind, folder: String) = name.also { calls += "add $folder/$name ${kind.mime}" }
    override suspend fun trash(items: List<MediaItem>) = trashResult.also { calls += "trash ${items.map { it.id }}" }
    override suspend fun pick(max: Int, type: MediaType) = pickResult.also { calls += "pick $max $type" }
    override fun openPicked(uri: Uri): Pair<String, InputStream> = throw IOException("gone")
}

/** A tool context whose task was started by [request]. */
class TaskContext(private val base: TestToolContext, override val taskRequest: TaskRequest?) : ToolContext by base

class PhotoToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val library = FakePhotoLibrary()
    private val files by lazy { AgentFiles(folder.root, null) }
    private val tools by lazy { ToolRegistry(PhotoTools.all({ library }, { files }, { PlaceIndex(File(folder.root, "index")) })) }
    private val hooks = RecordingHooks()
    private fun run(name: String, args: String = "{}", ctx: ToolContext = TestToolContext(hooks = hooks)) = runBlocking { tools.execute(ctx, name, JSONObject(args)) }
    private fun item(id: Long, name: String = "IMG_$id.jpg", video: Boolean = false, size: Long = 2_000_000) =
        MediaItem(id, video, name, "Camera", 1_767_000_000_000, 1_767_000_000, size, 4000, 3000, if (video) 12_500 else 0).also { library.items += it }

    @Test fun listDescribesItemsAndPages() {
        (1L..5L).forEach { item(it, video = it == 1L) }
        val r = JSONObject(run("photos_list", """{"limit":2,"from":"2025-12-01","to":"2025-12-31","type":"video","album":"Camera","name":"x"}""").text)
        assertEquals(2, r.getInt("count"))
        assertEquals(2, r.getInt("next_offset"))
        val first = r.getJSONArray("items").getJSONObject(0)
        assertEquals("2025-12-29 10:20", first.getString("date"))
        assertEquals(12.5, first.getDouble("duration_s"), 0.0)
        assertEquals("4000x3000", first.getString("dimensions"))
        assertEquals("1.9 MB", first.getString("size"))
        assertEquals(MediaFilter(MediaType.VIDEO, 1_764_543_600_000, 1_767_222_000_000, "Camera", "x"), library.filter)
        assertFalse(JSONObject(run("photos_list", """{"limit":2,"offset":4}""").text).has("next_offset"))
        assertTrue(run("photos_list", """{"from":"2026-02-01","to":"2026-01-01"}""").isError)
        assertTrue(run("photos_list", """{"type":"music"}""").isError)
    }

    @Test fun longListsStayBelowTheTextLimit() {
        (1L..100L).forEach { item(it, "写".repeat(400) + it) }
        val r = run("photos_list", """{"limit":100}""")
        assertTrue(r.text.length <= MediaToolSupport.MAX_TEXT)
        assertTrue(JSONObject(r.text).getString("left_out").contains("more"))
    }

    @Test fun aShortenedListContinuesWhereItEnded() {
        (1L..100L).forEach { item(it, "写".repeat(400) + it) }
        val ids = ArrayList<Long>()
        var offset = 0
        while (true) {
            val r = JSONObject(run("photos_list", """{"limit":100,"offset":$offset}""").text)
            val items = r.getJSONArray("items")
            assertEquals(items.length(), r.getInt("count"))
            (0 until items.length()).forEach { ids += items.getJSONObject(it).getLong("id") }
            if (!r.has("next_offset")) break
            offset = r.getInt("next_offset")
        }
        assertEquals(library.items.map { it.id }, ids)
    }

    @Test fun toolsNeedAccessExceptThePicker() {
        library.allowed = false
        assertEquals(listOf("photos_pick"), tools.tools.filter { it.offered }.map { it.name })
        assertTrue(run("photos_list").text.contains("Setup checklist"))
        assertTrue(ToolRegistry(PhotoTools.all()).tools.none { it.offered })
    }

    @Test fun partialAccessIsSaid() {
        library.partial = true
        item(1)
        assertTrue(run("photos_list").text.contains("only selected"))
        assertTrue(run("photo_view", """{"id":9}""").text.contains("only selected"))
    }

    @Test fun viewShowsAPictureOrAFrame() {
        item(1); item(2, video = true)
        assertNotNull(run("photo_view", """{"id":1,"second":3}""").image)
        assertNotNull(run("photo_view", """{"id":"2","second":3.5}""").image)
        assertEquals(listOf("view 1 0 1568", "view 2 3500 1568"), library.calls)
        assertTrue(run("photo_view", """{"id":2,"second":13}""").isError)
        listOf("-1", "1.5", "\"x\"", "99999999999999999999").forEach { assertTrue(it, run("photo_view", """{"id":$it}""").isError) }
        assertNull(run("photo_view", """{"id":1}""", TestToolContext(visionEnabled = false)).image)
    }

    @Test fun nearFindsByPlaceAndCountsItemsWithoutOne() {
        item(1); item(2); item(3)
        library.places[1] = Place(52.53, 13.41); library.places[2] = Place(48.1, 11.5)
        val r = JSONObject(run("photos_near", """{"place":"Berlin"}""").text)
        assertEquals(1, r.getInt("found"))
        assertEquals(1, r.getJSONArray("items").getJSONObject(0).getInt("id"))
        assertEquals(1, r.getInt("without_place"))
        assertEquals(3, r.getInt("checked"))
        assertEquals(2, JSONObject(run("photos_near", """{"latitude":50.0,"longitude":12.5,"radius_km":500}""").text).getInt("found"))
        listOf("""{}""", """{"latitude":1}""", """{"latitude":91,"longitude":0}""", """{"place":"Berlin","radius_km":0}""", """{"place":"Atlantis"}""").forEach {
            assertTrue(it, run("photos_near", it).isError)
        }
        library.placesAllowed = false
        assertTrue(run("photos_near", """{"place":"Berlin"}""").isError)
    }

    @Test fun exportCopiesTheUnchangedBytes() {
        item(7, "../a b.jpg"); item(8, size = AgentFiles.MAX_BYTES + 1)
        assertTrue(run("photo_export", """{"id":7}""").text.contains("“a b.jpg”"))
        assertEquals("bytes of 7", files.get("a b.jpg").readText())
        assertTrue(run("photo_export", """{"id":8}""").isError)
        library.placesAllowed = false
        assertTrue(run("photo_export", """{"id":7}""").text.contains("Android removed the place"))
    }

    @Test fun importAcceptsOnlyPicturesAndVideos() {
        files.save("cat.txt", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1).inputStream())
        files.save("evil.jpg", "#!/bin/sh".byteInputStream())
        assertTrue(run("photo_import", """{"name":"cat.txt","album":"Trips"}""").text.contains("Pictures/Trips"))
        assertEquals(listOf("add Pictures/Trips/cat.txt.jpg image/jpeg"), library.calls)
        listOf("""{"name":"evil.jpg"}""", """{"name":"none.jpg"}""", """{"name":"../cat.txt"}""", """{"name":"cat.txt","album":"../x"}""").forEach {
            assertTrue(it, run("photo_import", it).isError)
        }
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun deleteAsksWithEveryNameAndThenAndroidAsks() {
        item(1, "a\nb.jpg"); item(2, video = true)
        val r = run("photo_delete", """{"ids":[1,"2",1]}""")
        assertFalse(r.text, r.isError)
        assertEquals("confirm:Move 2 items to the trash? They can be restored for 30 days.\na b.jpg (Camera, 2025-12-29 10:20)\nIMG_2.jpg (Camera, 2025-12-29 10:20)", hooks.asked.single())
        assertEquals(listOf("trash [1, 2]"), library.calls)
        library.trashResult = MediaRequests.Result.Declined
        assertTrue(run("photo_delete", """{"ids":[1]}""").isError)
        library.trashResult = MediaRequests.Result.Unanswered("Locked.")
        assertTrue(run("photo_delete", """{"ids":[1]}""").text.contains("Nothing was deleted. Locked."))
    }

    @Test fun deleteDoesNothingWithoutAnApproval() {
        item(1)
        hooks.approve = false
        assertTrue(run("photo_delete", """{"ids":[1]}""").isError)
        assertTrue(run("photo_delete", """{"ids":[1]}""", TestToolContext()).isError)
        hooks.approve = true
        val scheduled = TaskContext(TestToolContext(hooks = hooks), TaskRequest("x", Source.SCHEDULE, interactive = false))
        assertTrue(run("photo_delete", """{"ids":[1]}""", scheduled).isError)
        listOf("""{"ids":[]}""", """{"ids":[1,5]}""", """{"ids":"1"}""", """{"ids":[0]}""", """{"ids":${(1..51).toList()}}""").forEach {
            assertTrue(it, run("photo_delete", it).isError)
        }
        (10L..59L).forEach { id -> item(id, "n".repeat(200) + id) }
        assertTrue(run("photo_delete", """{"ids":${(10..59).toList()}}""").text.contains("too long"))
        assertTrue(library.calls.isEmpty())
    }

    @Test fun pickReportsWhatTheUserDid() {
        assertTrue(run("photos_pick", """{"max":99,"type":"photo"}""").isError)
        assertEquals("pick 20 PHOTO", library.calls.single())
        library.pickResult = MediaRequests.Result.Unanswered("Nobody answered.")
        assertEquals("Nobody answered.", run("photos_pick").text)
        val unattended = TaskContext(TestToolContext(hooks = hooks), TaskRequest("x", Source.MCP, interactive = false))
        library.calls.clear()
        assertTrue(run("photos_pick", ctx = unattended).isError)
        assertTrue(library.calls.isEmpty())
    }

    @Test fun someoneElsesMessageCannotAddToTheGalleryUnasked() {
        files.save("c.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()).inputStream())
        hooks.approve = false
        val rule = TaskContext(TestToolContext(hooks = hooks), TaskRequest("x", Source.RULE))
        assertTrue(run("photo_import", """{"name":"c.jpg"}""", rule).isError)
        assertFalse(run("photos_list", ctx = rule).isError)
        assertTrue(library.calls.isEmpty())
    }
}
