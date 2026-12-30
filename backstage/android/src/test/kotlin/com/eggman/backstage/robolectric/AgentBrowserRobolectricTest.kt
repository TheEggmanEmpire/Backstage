package com.eggman.backstage.robolectric

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.eggman.backstage.browser.BrowserActivity
import com.eggman.backstage.browser.BrowserPage
import com.eggman.backstage.browser.BrowserPolicy
import com.eggman.backstage.browser.WebViewPage
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.ui.settings.BrowserSection
import com.eggman.backstage.ui.settings.CoreSettingsStore
import com.eggman.backstage.ui.theme.BackstageTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
class AgentBrowserRobolectricTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val policy = BrowserPolicy(resolve = { listOf(InetAddress.getByName(if (it == "site.example") "93.184.216.34" else "192.168.1.1")) })
    private val visited = mutableSetOf<String>()

    private fun page() = runBlocking { WebViewPage.create(app, policy) { visited += it } }
    private fun web(page: WebViewPage) = WebViewPage::class.java.getDeclaredField("view").apply { isAccessible = true }.get(page) as WebView
    private fun request(url: String, main: Boolean = false) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Test fun pagesHaveNoWayToTheDevice() {
        val settings = web(page()).settings
        assertFalse(settings.allowFileAccess)
        assertFalse(settings.allowContentAccess)
        assertFalse(settings.supportMultipleWindows())
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertTrue(settings.javaScriptEnabled)
    }

    @Test fun requestsAndNavigationAreChecked() {
        val page = page()
        val web = web(page)
        val client = web.webViewClient
        assertNull(client.shouldInterceptRequest(web, request("https://site.example/a.js")))
        assertEquals(403, client.shouldInterceptRequest(web, request("http://router.lan/x"))!!.statusCode)
        assertNotNull(client.shouldInterceptRequest(web, request("http://router.lan/", main = true)))
        assertEquals(setOf("https://site.example"), visited)
        assertFalse(client.shouldOverrideUrlLoading(web, request("https://site.example/b", main = true)))
        for (bad in listOf("intent://x#Intent;end", "file:///etc/hosts", "content://x/1", "market://details", "javascript:alert(1)", "data:text/html,x"))
            assertTrue(bad, client.shouldOverrideUrlLoading(web, request(bad, main = true)))
        assertTrue(page.notices().any { "router.lan" in it })
        assertTrue(page.notices().isEmpty())
    }

    @Test fun theSameViewMovesToTheUserAndBack() {
        val page = page()
        val web = web(page)
        val parent = android.widget.FrameLayout(app)
        assertTrue(page.attach(app, parent))
        assertTrue(page.shown && web.parent === parent)
        page.detach(parent, ended = true)
        assertFalse(page.shown)
        assertNull(web.parent as ViewGroup?)
        assertTrue(page.alive)
        runBlocking { page.close() }
        assertFalse(page.alive || page.attach(app, parent))
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Waits for the lookup thread, whose answer then waits on the main thread. */
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) { Thread.sleep(10); idle() }
        assertTrue(done())
    }

    @Test fun aPageWithoutAWindowGoesOnAfterItsAddressCheck() {
        val web = web(page())
        assertTrue(web.webViewClient.shouldOverrideUrlLoading(web, request("https://site.example/next", main = true)))
        until { shadowOf(web).lastLoadedUrl == "https://site.example/next" }
    }

    @Test fun aLateAddressCheckDoesNotReplaceANewerPage() {
        val slow = CountDownLatch(1)
        val asked = CountDownLatch(1)
        val policy = BrowserPolicy(resolve = { if (it == "slow.example") { asked.countDown(); slow.await() }; listOf(InetAddress.getByName("93.184.216.34")) })
        val page = runBlocking { WebViewPage.create(app, policy) { } }
        val web = web(page)
        assertTrue(web.webViewClient.shouldOverrideUrlLoading(web, request("https://slow.example/", main = true)))
        asked.await()
        runBlocking { page.open("https://site.example/new", false, emptySet()) }
        slow.countDown()
        until { policy.knownPublic("https://slow.example/") }
        Thread.sleep(50)
        idle()
        assertEquals("https://site.example/new", shadowOf(web).lastLoadedUrl)
    }

    private fun window(intent: Intent) = Robolectric.buildActivity(BrowserActivity::class.java, intent)

    @Test fun aWindowThatComesTooLateDoesNotGetThePage() {
        val page = page()
        val shown = CoroutineScope(Dispatchers.Main).async { page.show(60_000) }
        idle()
        val intent = shadowOf(app).nextStartedActivity
        idle(7_000)
        assertEquals(BrowserPage.Shown.NOT_OPENED, shown.getCompleted())
        assertTrue(window(intent).create().get().isFinishing)
        assertFalse(page.shown)
    }

    @Test fun aCancelledTaskTakesItsWindowBack() {
        val page = page()
        val shown = CoroutineScope(Dispatchers.Main).async { page.show(60_000) }
        idle()
        val intent = shadowOf(app).nextStartedActivity
        shown.cancel()
        idle()
        assertTrue(window(intent).create().get().isFinishing)
        assertFalse(page.shown)
    }

    @Test fun aRotationKeepsThePageWithTheUser() {
        val page = page()
        val parent = android.widget.FrameLayout(app)
        page.attach(app, parent)
        page.detach(parent, ended = false)
        assertTrue(page.shown)
        assertTrue(page.attach(app, parent))
        page.detach(parent, ended = true)
        assertFalse(page.shown)
    }

    @Test fun desktopAgentsAndPictureSizes() = with(WebViewPage) {
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
            desktopAgent("Mozilla/5.0 (Linux; Android 16; SM-X; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Mobile Safari/537.36"))
        assertEquals(1f, pictureScale(1_236, 2_745), 0f)
        val scale = pictureScale(1_236, 20_000)
        assertTrue(1_236 * scale * 20_000 * scale <= 16_100_000)
    }

    @Test fun onlyTheAppOpensTheBrowsersActivity() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, BrowserActivity::class.java), 0)
        assertFalse(info.exported)
    }

    @Test fun settingsSwitchTheBrowserAndAskBeforeClearing() {
        val settings = Settings(MemoryStore())
        compose.setContent { BackstageTheme { BrowserSection(CoreSettingsStore(settings)) } }
        compose.onNodeWithText("Ask").assertIsSelected()
        compose.onNodeWithText("Auto").performClick()
        assertTrue(settings.browserAutoApprove)
        compose.onNodeWithText("Clear the agent browser's data").performClick()
        compose.onNodeWithText("Clear the agent browser's data?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Clear the agent browser's data?").assertDoesNotExist()
        compose.runOnIdle { settings.browserAutoApprove = false }
        compose.onNodeWithText("Ask").assertIsSelected()
    }
}
