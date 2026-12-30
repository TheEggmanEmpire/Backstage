package com.eggman.backstage.robolectric

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import com.eggman.backstage.media.MediaRequestActivity
import com.eggman.backstage.media.MediaRequests
import com.eggman.backstage.media.MediaType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class MediaRequestRobolectricTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Main)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun ask(request: MediaRequests.Request = MediaRequests.Request.Pick(3, MediaType.PHOTO)): Deferred<MediaRequests.Result> =
        scope.async { MediaRequests.ask(app, request, "Choose") }.also { idle() }
    private fun open(): ActivityController<MediaRequestActivity> {
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(MediaRequestActivity::class.java.name, intent.component!!.className)
        return Robolectric.buildActivity(MediaRequestActivity::class.java, intent).create().start().resume().also { idle() }
    }
    private fun answer(activity: Activity, code: Int, data: Intent?) {
        val shadow = shadowOf(activity)
        shadow.receiveResult(shadow.nextStartedActivityForResult.intent, code, data)
        idle()
    }

    @Test fun pickedItemsComeBack() {
        val result = ask()
        val activity = open().get()
        val picker = shadowOf(activity).peekNextStartedActivityForResult().intent
        assertEquals(MediaStore.ACTION_PICK_IMAGES, picker.action)
        assertEquals("image/*", picker.type)
        assertEquals(3, picker.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 0))
        val uris = listOf(Uri.parse("content://media/picker/1"), Uri.parse("content://media/picker/2"))
        answer(activity, Activity.RESULT_OK, Intent().apply { clipData = ClipData.newRawUri("", uris[0]).apply { addItem(ClipData.Item(uris[1])) } })
        assertEquals(MediaRequests.Result.Done(uris), result.getCompleted())
        assertTrue(activity.isFinishing)
    }

    @Test fun backAndEmptyResultsAreADecline() {
        val back = ask()
        answer(open().get(), Activity.RESULT_CANCELED, null)
        assertEquals(MediaRequests.Result.Declined, back.getCompleted())
        val empty = ask()
        answer(open().get(), Activity.RESULT_OK, Intent())
        assertEquals(MediaRequests.Result.Declined, empty.getCompleted())
        val closed = ask()
        open().also { it.get().finish() }.pause().stop().destroy()
        idle()
        assertEquals(MediaRequests.Result.Declined, closed.getCompleted())
    }

    @Test fun aLockedPhoneIsNotAsked() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        assertTrue((ask().getCompleted() as MediaRequests.Result.Unanswered).why.contains("locked"))
        assertEquals(null, shadowOf(app).nextStartedActivity)
    }

    @Test fun aNotificationOpensTheWindowWhenAndroidDoesNot() {
        val nm = app.getSystemService(NotificationManager::class.java)
        com.eggman.backstage.notify.Notifications.ensureChannels(app)
        val result = ask()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        val note = shadowOf(nm).allNotifications.single()
        assertNotNull(note.contentIntent)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MediaRequests.ANSWER_MS + 1_000))
        assertTrue(result.getCompleted() is MediaRequests.Result.Unanswered)
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    @Test fun simultaneousRequestsKeepTheirOwnNotifications() {
        val nm = app.getSystemService(NotificationManager::class.java)
        com.eggman.backstage.notify.Notifications.ensureChannels(app)
        val first = ask()
        val second = ask()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(2, shadowOf(nm).allNotifications.size)
        first.cancel()
        idle()
        assertEquals(1, shadowOf(nm).allNotifications.size)
        second.cancel()
        idle()
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    @Test fun aSecondWindowOfARequestNeitherAsksNorAnswers() {
        val result = ask()
        val first = open().get()
        val asked = shadowOf(first).nextStartedActivityForResult.intent
        val second = Robolectric.buildActivity(MediaRequestActivity::class.java, first.intent).create()
        assertTrue(second.get().isFinishing)
        assertNotEquals(1, shadowOf(second.get()).peekNextStartedActivityForResult()?.requestCode)
        second.destroy()
        idle()
        assertTrue(result.isActive)
        shadowOf(first).receiveResult(asked, Activity.RESULT_OK, Intent().setData(Uri.parse("content://media/picker/1")))
        idle()
        assertTrue(result.getCompleted() is MediaRequests.Result.Done)
    }

    @Test fun aRotatedWindowStillAnswers() {
        val result = ask()
        val controller = open()
        shadowOf(controller.get()).nextStartedActivityForResult
        controller.recreate()
        idle()
        val activity = controller.get()
        assertTrue(!activity.isFinishing && result.isActive)
        assertNotEquals("Android's window is not opened twice", 1, shadowOf(activity).peekNextStartedActivityForResult()?.requestCode)
        MediaRequestActivity::class.java.getDeclaredMethod("onActivityResult", Int::class.java, Int::class.java, Intent::class.java).apply { isAccessible = true }
            .invoke(activity, 1, Activity.RESULT_OK, Intent().setData(Uri.parse("content://media/picker/1")))
        idle()
        assertTrue(result.getCompleted() is MediaRequests.Result.Done)
    }

    @Test fun cancellingTheTaskClosesTheWindow() {
        val result = ask()
        val activity = open().get()
        result.cancel()
        idle()
        assertTrue(activity.isFinishing)
        // A late start of the same window finds no question any more.
        val late = Robolectric.buildActivity(MediaRequestActivity::class.java, activity.intent).create().get()
        assertTrue(late.isFinishing)
    }
}
