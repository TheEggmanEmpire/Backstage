package com.eggman.backstage.tools

import android.content.Intent
import android.graphics.Bitmap
import com.eggman.backstage.host.DesktopTask
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenScreensToolTest {
    private class Host(private val opens: Boolean) : HiddenScreenHost {
        val screens = mutableListOf<Screen>()
        override fun hiddenScreenProblem(): String? = null
        override suspend fun openHiddenScreen(owner: String): HiddenScreen = Screen(owner, opens) { screens -= it }.also { screens += it }
        override fun hiddenScreens(): List<HiddenScreen> = screens.toList()
        override suspend fun closeHiddenScreens() = Unit
    }

    private class Screen(override val owner: String, private val opens: Boolean, private val onClose: (Screen) -> Unit) : HiddenScreen {
        override val displayId = 9
        override val width = 1080
        override val height = 2400
        override val densityDpi = 420
        override var open = true
        override val launchProblem get() = "It is open on the phone.".takeUnless { opens }
        override suspend fun captureFrame(): Bitmap? = null
        override suspend fun tap(x: Float, y: Float) = true
        override suspend fun longPress(x: Float, y: Float, durationMs: Long) = true
        override suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) = true
        override suspend fun key(keyCode: Int, metaState: Int) = true
        override suspend fun typeText(text: String) = true
        override fun launchRefusal(packageName: String): String? = null
        override fun launchPackage(packageName: String) = opens
        override fun launchIntent(intent: Intent) = opens
        override fun tasks() = listOf(DesktopTask(1, "a", "Behind", 9, visible = false), DesktopTask(2, "b", "Front", 9, visible = true))
        override suspend fun showOnPhone(taskId: Int) = true
        override suspend fun close() { open = false; onClose(this) }
    }

    @Test fun anOpenedAppKeepsItsScreen() = runBlocking {
        val host = Host(opens = true)
        assertNull(HiddenScreensTool.openForUser(host, "app").problem)
        assertNull(HiddenScreensTool.openForUser(host, "app").problem)
        assertEquals(listOf("user-1", "user-2"), host.screens.map { it.owner })
        assertEquals("Front", HiddenScreensTool.appOn(host.screens.first()))
    }

    @Test fun aScreenWhoseAppDidNotOpenIsRemovedAndSaysWhy() = runBlocking {
        val host = Host(opens = false)
        assertEquals("It is open on the phone.", HiddenScreensTool.openForUser(host, "app").problem)
        assertTrue(host.screens.isEmpty())
    }
}
