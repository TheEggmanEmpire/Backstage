package com.eggman.backstage.robolectric

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import com.eggman.backstage.tools.AndroidDeviceControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class DeleteContactRobolectricTest {
    class Contacts : ContentProvider() {
        val deleted = ArrayList<Uri>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
            val c = MatrixCursor(projection)
            val path = uri.path.orEmpty()
            when {
                path.startsWith("/contacts/filter/") || path == "/contacts/lookup/0r5-AB.3789r7-CD/5" -> c.addRow(arrayOf(5L, "Anna K", "0r5-AB.3789r7-CD"))
                path.contains("phones") -> { c.addRow(arrayOf("+49 170 1")); c.addRow(arrayOf(null)) }
            }
            return c
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 1.also { deleted += uri }
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun theIdFromTheSearchDeletesThatEntry() {
        val provider = Robolectric.buildContentProvider(Contacts::class.java).create(ContactsContract.AUTHORITY).get()
        val control = AndroidDeviceControl(app)
        val found = control.searchContacts("anna", 5).single()
        assertEquals("5/0r5-AB.3789r7-CD", found.id)
        assertEquals("Anna K", control.contact(found.id)!!.name)
        assertTrue(control.deleteContact(found.id))
        assertEquals("content://com.android.contacts/contacts/lookup/0r5-AB.3789r7-CD/5", provider.deleted.single().toString())
        listOf("", "5", "x/key", "5/a/b", "-1/key", "5/").forEach {
            assertNull(it, control.contact(it))
            assertFalse(it, control.deleteContact(it))
        }
        assertEquals(1, provider.deleted.size)
    }

    @Test fun deletingNeedsItsOwnPermission() {
        val control = AndroidDeviceControl(app)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertTrue(control.has("contacts"))
        assertFalse(control.has("contacts_delete"))
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_CONTACTS)
        assertTrue(control.has("contacts_delete"))
    }
}
