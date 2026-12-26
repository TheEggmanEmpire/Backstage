package com.eggman.backstage.exec

import android.content.Intent
import android.graphics.Bitmap
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.a11y.TextInputSession
import com.eggman.backstage.a11y.TextVerification
import com.eggman.backstage.cursor.AgentCursor
import com.eggman.backstage.cursor.CursorEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

abstract class SecondaryDisplayExecutor(ownPackages: Set<String>) : A11yExecutorBase(ownPackages) {
    protected abstract suspend fun captureOwnFrame(): Bitmap?
    protected abstract suspend fun typeOnDisplay(text: String): Boolean
    protected abstract fun launchUriIntent(intent: Intent): Boolean
    protected open fun launchUriProblem(): String? = null
    protected open fun screenshotAllowed(): Boolean = true

    final override suspend fun grabScreenshot(): ScreenImage? {
        if (!screenshotAllowed()) return null
        // The agent never sees its own cursor.
        val frame = AgentCursor.hiddenDuring(displayId) {
            val local = if (PLAY_DISTRIBUTION) null else try { captureOwnFrame() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            local ?: a11y()?.screenshot(displayId)
        } ?: return null
        return try { encode(frame, width, height, screenshotQuality, screenshotScale) } finally { frame.recycle() }
    }

    protected suspend fun enterText(element: UiElement?, text: String): ActionResult = TextInputSession.withSession { session ->
        withContext(Dispatchers.IO) {
            cursor(CursorEvent.Type(displayId, element?.centerX?.toFloat(), element?.centerY?.toFloat()))
            element?.let(::elementGone)?.let { return@withContext ActionResult.fail(it) }
            val s = a11y()
            if (s != null && s.setText(element?.handle, displayId, text)) return@withContext ActionResult.ok("Entered text (verified)")
            session.failureHint?.let { return@withContext ActionResult.fail(it) }
            var status = s?.textVerification(element?.handle, displayId, text)
            if (status in setOf(TextVerification.LENGTH_LIMIT, TextVerification.FILTERED)) {
                return@withContext ActionResult.fail("Text entry failed: ${status!!.message}")
            }
            if (element != null) {
                tap(element.centerX.toFloat(), element.centerY.toFloat())
                if (s != null && s.setText(null, displayId, text)) return@withContext ActionResult.ok("Entered text (verified)")
                session.failureHint?.let { return@withContext ActionResult.fail(it) }
                status = s?.textVerification(null, displayId, text)
            }
            if (status in setOf(TextVerification.LENGTH_LIMIT, TextVerification.FILTERED)) {
                return@withContext ActionResult.fail("Text entry failed: ${status!!.message}")
            }
            if (PLAY_DISTRIBUTION) return@withContext ActionResult.fail(
                "Backstage Agent could not enter text: ${status?.message ?: "tap the input field first"}",
            )
            if (!key("ctrl+a").ok) return@withContext ActionResult.fail("Text entry failed: could not select the field contents")
            if (!typeOnDisplay(text)) return@withContext ActionResult.fail("Text entry failed: ${status?.message ?: "nothing taken; tap the input field first"}")
            when (val verified = s?.textVerification(null, displayId, text)) {
                TextVerification.VERIFIED -> ActionResult.ok("Typed text via keyboard input (verified)")
                null -> ActionResult.ok("Typed text via keyboard input; verification unavailable")
                else -> ActionResult.fail("Text entry failed: ${verified.message}")
            }
        }.let { result ->
            session.clipboardNotice?.let { result.copy(message = "${result.message}. $it") } ?: result
        }
    }

    protected suspend fun openDisplayUri(uri: String, where: String): ActionResult = withContext(Dispatchers.IO) {
        val service = a11y()?.service
        val pm = service?.packageManager
        val intent = runCatching {
            SafeIntents.forUri(uri, ownPackageSet, { i -> pm?.resolveActivity(i, 0)?.activityInfo?.packageName }) { i ->
                // No default for this link: the desktop would show a chooser; open it in the default app's place instead.
                service?.let { DefaultAppsCache.pinForLink(it, i, ownPackageSet) }
            }
        }.getOrElse { return@withContext ActionResult.fail("Cannot open $uri: ${it.message}") }
        val note = service?.let { DefaultAppsCache.pinnedNote(it, intent, uri) }.orEmpty()
        if (launchUriIntent(intent)) ActionResult.ok("Opened $uri on $where$note")
        else ActionResult.fail(launchUriProblem() ?: "No app on $where could open $uri")
    }
}
