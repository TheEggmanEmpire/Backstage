package com.eggman.backstage.media

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import com.eggman.backstage.R
import com.eggman.backstage.notify.NotifyChannels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Questions only Android itself may ask, in its own windows: the photo picker and the confirmation for the trash. A task
 * has no window, so [MediaRequestActivity] shows them. When Android does not let the app open a window from the
 * background, a notification opens it.
 */
object MediaRequests {
    sealed interface Request {
        data class Confirm(val sender: IntentSender) : Request
        data class Pick(val max: Int, val type: MediaType) : Request
    }

    sealed interface Result {
        /** The user agreed; [uris] are the items they picked. */
        data class Done(val uris: List<Uri> = emptyList()) : Result
        data object Declined : Result
        /** Nobody answered, or nobody can: [why] says so. */
        data class Unanswered(val why: String) : Result
    }

    internal class Pending(val request: Request) {
        private val claimed = AtomicBoolean()
        /** True for the first window of this request only; the direct start and the notification can both open one. */
        fun claim(): Boolean = claimed.compareAndSet(false, true)
        val shown = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Result>()
        @Volatile var activity: MediaRequestActivity? = null
    }

    internal const val EXTRA_TOKEN = "media_request"
    /** The tag of each notification is its request's token, so simultaneous requests keep their own. */
    private const val NOTIFICATION = 0x4253_0006
    private const val SHOW_MS = 3_000L
    const val ANSWER_MS = 5 * 60_000L

    private val pending = ConcurrentHashMap<String, Pending>()
    internal fun get(token: String?): Pending? = token?.let { pending[it] }

    suspend fun ask(context: Context, request: Request, text: String): Result {
        if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
            return Result.Unanswered("The phone is locked, so nobody can answer Android's question.")
        val token = UUID.randomUUID().toString()
        val entry = Pending(request)
        pending[token] = entry
        val intent = Intent(context, MediaRequestActivity::class.java).putExtra(EXTRA_TOKEN, token)
            .setData(Uri.parse("backstage-media://request/$token")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val notifications = context.getSystemService(NotificationManager::class.java)
        try {
            runCatching { context.startActivity(intent) }
            if (withTimeoutOrNull(SHOW_MS) { entry.shown.await() } == null) {
                if (notifications?.areNotificationsEnabled() != true)
                    return Result.Unanswered("Android did not let Backstage open its window. The user must open Backstage first.")
                notifications.notify(token, NOTIFICATION, Notification.Builder(context, NotifyChannels.QUESTIONS)
                    .setSmallIcon(R.drawable.bs_ic_agent)
                    .setContentTitle("The agent needs you")
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setTimeoutAfter(ANSWER_MS)
                    .setContentIntent(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT))
                    .build())
            }
            return withTimeoutOrNull(ANSWER_MS) { entry.result.await() }
                ?: Result.Unanswered("Nobody answered Android's question on the phone within five minutes.")
        } finally {
            pending.remove(token)
            runCatching { notifications?.cancel(token, NOTIFICATION) }
            withContext(NonCancellable + Dispatchers.Main) { entry.activity?.close() }
        }
    }
}

/** Invisible host of one [MediaRequests.Request]. */
class MediaRequestActivity : Activity() {
    private var entry: MediaRequests.Pending? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val e = MediaRequests.get(intent.getStringExtra(MediaRequests.EXTRA_TOKEN)) ?: return finish()
        // A recreated window owns its request already; any other second window must neither ask nor answer.
        if (savedInstanceState?.getBoolean(OWNER) != true && !e.claim()) return finish()
        entry = e
        e.activity = this
        e.shown.complete(Unit)
        if (savedInstanceState != null) return // Android's window is still open and reports to this instance.
        try {
            when (val r = e.request) {
                is MediaRequests.Request.Confirm -> startIntentSenderForResult(r.sender, REQUEST, null, 0, 0, 0)
                is MediaRequests.Request.Pick -> startActivityForResult(pickerIntent(r), REQUEST)
            }
        } catch (_: Exception) {
            answer(MediaRequests.Result.Unanswered("This phone cannot show Android's window for this."))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(OWNER, entry != null)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST) return
        val picking = entry?.request is MediaRequests.Request.Pick
        val uris = picked(data)
        answer(if (resultCode == RESULT_OK && (!picking || uris.isNotEmpty())) MediaRequests.Result.Done(uris) else MediaRequests.Result.Declined)
    }

    private fun answer(result: MediaRequests.Result) {
        entry?.result?.complete(result)
        finish()
    }

    internal fun close() {
        if (isFinishing || isDestroyed) return
        finishActivity(REQUEST)
        finish()
    }

    override fun onDestroy() {
        entry?.let { if (it.activity === this) it.activity = null }
        if (isFinishing) entry?.result?.complete(MediaRequests.Result.Declined)
        super.onDestroy()
    }

    companion object {
        private const val REQUEST = 1
        private const val OWNER = "owner"

        internal fun pickerIntent(r: MediaRequests.Request.Pick): Intent = Intent(MediaStore.ACTION_PICK_IMAGES).apply {
            if (r.max > 1) putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, r.max)
            when (r.type) {
                MediaType.PHOTO -> type = "image/*"
                MediaType.VIDEO -> type = "video/*"
                MediaType.ALL -> Unit
            }
        }

        internal fun picked(data: Intent?): List<Uri> {
            val clip = data?.clipData
            return if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
        }
    }
}
