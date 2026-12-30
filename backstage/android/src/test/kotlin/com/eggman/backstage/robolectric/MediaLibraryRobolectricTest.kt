package com.eggman.backstage.robolectric

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import com.eggman.backstage.media.AndroidPhotoLibrary
import com.eggman.backstage.media.MediaFilter
import com.eggman.backstage.media.MediaKinds
import com.eggman.backstage.media.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException

/** The photo library against a media provider that runs its queries in a real database. */
@RunWith(RobolectricTestRunner::class)
class MediaLibraryRobolectricTest {
    class MediaProvider : ContentProvider() {
        val db: SQLiteDatabase = SQLiteDatabase.create(null)
        val inserted = ArrayList<ContentValues>()
        val deleted = ArrayList<Uri>()
        val opened = ArrayList<Uri>()
        lateinit var file: File
        var refuseWrites = false

        override fun onCreate(): Boolean {
            db.execSQL("CREATE TABLE files (_id INTEGER, media_type INTEGER, _display_name TEXT, bucket_display_name TEXT, datetaken INTEGER, " +
                "date_modified INTEGER, _size INTEGER, width INTEGER, height INTEGER, duration INTEGER, orientation INTEGER, mime_type TEXT)")
            return true
        }

        override fun query(uri: Uri, projection: Array<out String>?, args: Bundle?, signal: CancellationSignal?): Cursor {
            if (args == null) return db.rawQuery("SELECT 'stored.jpg' AS _display_name", null)
            val limit = args.getInt(ContentResolver.QUERY_ARG_LIMIT, -1).takeIf { it >= 0 }?.let { "${args.getInt(ContentResolver.QUERY_ARG_OFFSET)},$it" }
            return db.query("files", projection, args.getString(ContentResolver.QUERY_ARG_SQL_SELECTION),
                args.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS), null, null, args.getString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER), limit)
        }
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor = query(uri, p, null, null)
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri { inserted += ContentValues(values); return ContentUris.withAppendedId(uri, 77) }
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 1.also { inserted += ContentValues(values) }
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 1.also { deleted += uri }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opened += uri
            if (refuseWrites) throw SecurityException("no")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private lateinit var provider: MediaProvider
    private val library get() = AndroidPhotoLibrary(app)

    @Before fun setUp() {
        provider = Robolectric.buildContentProvider(MediaProvider::class.java).create("media").get()
        provider.file = File(app.cacheDir, "original")
    }

    private fun row(id: Int, type: Int, name: String, album: String, taken: Long?, modifiedS: Long, orientation: Int = 0) = provider.db.execSQL(
        "INSERT INTO files VALUES (?,?,?,?,?,?,?,?,?,?,?,?)", arrayOf(id, type, name, album, taken, modifiedS, 5_000, 4000, 3000, 1_500, orientation, "image/jpeg"))

    @Test fun filtersRunInTheDatabase() {
        row(1, 1, "IMG_100%.jpg", "Camera", 10_000, 99)
        row(2, 3, "clip.mp4", "camera", 20_000, 99)
        row(3, 1, "no date.jpg", "Downloads", null, 15)
        row(4, 2, "song.mp3", "Music", 15_000, 15)
        row(5, 1, "IMG_1000.jpg", "It's", 30_000, 99, orientation = 90)
        assertEquals(listOf(5L, 2L, 1L, 3L), library.list(MediaFilter(), 10).map { it.id })
        assertEquals(listOf(2L, 1L), library.list(MediaFilter(), 2, 1).map { it.id })
        assertEquals(listOf(1L, 3L), library.list(MediaFilter(MediaType.PHOTO, 10_000, 20_000), 10).map { it.id })
        assertEquals(listOf(2L, 1L), library.list(MediaFilter(album = "CAMERA"), 10).map { it.id })
        assertEquals(listOf(1L), library.list(MediaFilter(name = "img_100%"), 10).map { it.id })
        assertEquals(listOf(5L), library.list(MediaFilter(album = "It's"), 10).map { it.id })
        assertEquals(listOf(3L, 1L), library.find(listOf(3, 4, 1, 99)).map { it.id })
        val turned = library.find(listOf(5)).single()
        assertEquals(3000 to 4000, turned.width to turned.height)
        assertEquals(15_000, library.find(listOf(3)).single().takenMs)
        val albums = library.albums()
        assertEquals("It's", albums.first().name)
        assertEquals(4, albums.sumOf { it.count })
    }

    @Test fun addingWritesAPendingItemAndPublishesIt() {
        val source = File(app.cacheDir, "in").apply { writeText("picture") }
        provider.file.writeText("")
        val jpeg = MediaKinds.of(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))!!
        assertEquals("stored.jpg", library.add(source, "a.jpg", jpeg, "Pictures/Trips"))
        assertEquals("Pictures/Trips/", provider.inserted[0].getAsString("relative_path"))
        assertEquals(1, provider.inserted[0].getAsInteger("is_pending"))
        assertEquals(0, provider.inserted[1].getAsInteger("is_pending"))
        assertEquals("picture", provider.file.readText())
        provider.refuseWrites = true
        assertThrows(IOException::class.java) { library.add(source, "a.jpg", jpeg, "Pictures") }
        assertEquals(1, provider.deleted.size)
    }

    @Test fun theOriginalWithItsPlaceNeedsItsPermission() {
        provider.file.writeText("x")
        row(1, 1, "a.jpg", "Camera", 1, 1)
        val item = library.find(listOf(1)).single()
        library.open(item).close()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION)
        library.open(item).close()
        assertEquals(listOf(null, "1"), provider.opened.map { it.getQueryParameter("requireOriginal") })
        provider.refuseWrites = true
        assertTrue(assertThrows(IOException::class.java) { library.open(item) }.message!!.contains("refused"))
    }

    @Test fun accessIsFullPartialOrMissing() {
        assertFalse(library.allowed)
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        assertTrue(library.allowed && library.partial)
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        assertTrue(library.allowed && !library.partial)
    }
}
