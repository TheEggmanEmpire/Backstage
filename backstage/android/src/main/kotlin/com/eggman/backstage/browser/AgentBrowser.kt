package com.eggman.backstage.browser

import android.content.Context
import android.webkit.CookieManager
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import com.eggman.backstage.init.Backstage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** The process's agent browser: its pages, its address rules and its stored website data. */
object AgentBrowser {
    private const val PREFS = "backstage_browser"
    private const val HOSTS = "hosts"
    private const val MAX_HOSTS = 3_000

    val ownPort: () -> Int? = { runCatching { Backstage.environment.settings.mcpPort }.getOrNull() }
    val policy by lazy { BrowserPolicy(ownPort = ownPort) }
    val pages by lazy {
        BrowserPages(CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
            guardServiceWorkers()
            WebViewPage.create(Backstage.context, policy) { remember(Backstage.context, it) }
        }
    }

    /** Whether this phone has a WebView to browse with. */
    fun available(): Boolean = runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)

    private var guarded = false

    /** Requests of a website's service worker do not pass the page's own checks; they may reach public hosts only. */
    private suspend fun guardServiceWorkers() = withContext(Dispatchers.Main.immediate) {
        if (guarded) return@withContext
        guarded = true
        runCatching {
            ServiceWorkerController.getInstance().apply {
                serviceWorkerWebSettings.allowFileAccess = false
                serviceWorkerWebSettings.allowContentAccess = false
                setServiceWorkerClient(object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest) =
                        if (policy.mayLoad(request.url.toString(), null, emptySet())) null else WebViewPage.refusal()
                })
            }
        }
    }

    // ---- stored data -------------------------------------------------------------------------------

    private val hosts = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var loaded = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Notes an [origin] the browser talked to: Android's website storage is shared by the app and cleared per origin. */
    private fun remember(context: Context, origin: String) {
        if (!loaded) synchronized(this) {
            if (!loaded) { hosts += prefs(context).getStringSet(HOSTS, emptySet()).orEmpty(); loaded = true }
        }
        if (hosts.size < MAX_HOSTS && hosts.add(origin)) prefs(context).edit().putStringSet(HOSTS, hosts.toSet()).apply()
    }

    /**
     * Closes all pages and removes cookies, website storage and cache. Cookies go as a whole, because only this browser
     * has any: the app's other web page is a local file. Fails when Android still reports stored data afterwards.
     */
    suspend fun clear(context: Context) {
        pages.closeAll()
        val known = hosts + prefs(context).getStringSet(HOSTS, emptySet()).orEmpty().toSet()
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { done -> CookieManager.getInstance().removeAllCookies { if (done.isActive) done.resumeWith(Result.success(Unit)) } }
            val storage = WebStorage.getInstance()
            WebView(context.applicationContext).apply { clearCache(true); destroy() }
            WebsiteStorage({ answer -> storage.getOrigins { map -> answer(map.orEmpty().values.filterIsInstance<WebStorage.Origin>().filter { it.usage > 0 }.mapNotNull { it.origin }) } },
                storage::deleteOrigin).clear(known)
        }
        withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
        hosts.clear()
        prefs(context).edit().clear().apply()
    }
}

/**
 * Clears Android's website storage. Deleting has no answer of its own, so this asks which origins still hold data
 * ([list]) until there is none. Android does not list plain local storage there; its deletion is only requested.
 */
internal class WebsiteStorage(private val list: ((Collection<String>) -> Unit) -> Unit, private val delete: (String) -> Unit) {
    /** Deletes the data of [known] and of every website Android lists. An entry without a scheme is a host. */
    suspend fun clear(known: Collection<String>) {
        known.flatMap { if ("://" in it) listOf(it) else listOf("https://$it", "http://$it") }.forEach(delete)
        withTimeoutOrNull(WAIT_MS) {
            while (true) {
                val left = suspendCancellableCoroutine { done -> list { if (done.isActive) done.resumeWith(Result.success(it)) } }.filter { it.startsWith("http") }
                if (left.isEmpty()) break
                left.forEach(delete)
                delay(200)
            }
        } ?: throw IOException("Android still reports stored data of some websites. Try again.")
    }

    private companion object { const val WAIT_MS = 10_000L }
}
