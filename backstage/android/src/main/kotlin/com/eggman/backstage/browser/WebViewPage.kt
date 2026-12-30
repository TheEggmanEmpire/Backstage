package com.eggman.backstage.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.eggman.backstage.files.Pictures
import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * A WebView without a window: laid out at a phone's or a desktop's size and drawn by software when a picture is wanted.
 * [show] moves the same view into [BrowserActivity], so the user continues in exactly this page and session. Pages get
 * no way into the app: no script interfaces, no files or content providers, no new windows, no device permissions.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebViewPage private constructor(
    private val app: Context,
    private val policy: BrowserPolicy,
    private val visited: (String) -> Unit,
) : BrowserPage {
    private val wrapper = MutableContextWrapper(app)
    private val density = app.resources.displayMetrics.density
    private var view: WebView? = null
    private var desktop = false
    private var mobileAgent = ""
    /** Counts the page's navigations; main thread. The result of an address check counts only for the latest one. */
    private var navigation = 0
    private val handler = Handler(Looper.getMainLooper())
    private val notes = ArrayDeque<String>()

    @Volatile private var loading = false
    @Volatile private var error: String? = null
    @Volatile private var status: Int? = null
    @Volatile private var named: Set<String> = emptySet()
    /** Host of the page itself; read by the thread that checks requests. */
    @Volatile private var pageHost: String? = null
    @Volatile private var closing: CompletableDeferred<Unit>? = null
    @Volatile override var alive = true
        private set
    @Volatile override var shown = false
        private set
    @Volatile override var userAgent = ""
        private set

    private suspend fun <T> main(block: suspend (WebView) -> T): T = withContext(Dispatchers.Main.immediate) {
        block(view?.takeIf { alive } ?: throw ToolFailure("The page was closed. Open it again with browser_open."))
    }

    private fun build() {
        val web = WebView(wrapper)
        view = web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mobileAgent = userAgentString
        }
        userAgent = mobileAgent
        CookieManager.getInstance().setAcceptCookie(true)
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        web.setDownloadListener { url, _, _, _, _ -> note("The page offers a download: ${url.take(1_000)} (browser_download fetches it)") }
        web.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        layout(web)
        web.onResume()
    }

    private fun layout(web: WebView, height: Int = ((if (desktop) DESKTOP_HEIGHT else PHONE_HEIGHT) * density).toInt()) {
        val width = ((if (desktop) DESKTOP_WIDTH else PHONE_WIDTH) * density).toInt()
        web.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        web.layout(0, 0, width, height)
    }

    private fun note(text: String) = synchronized(notes) {
        if (notes.size >= MAX_NOTES) notes.removeFirst()
        notes.addLast(text)
        Unit
    }

    override fun notices(): List<String> = synchronized(notes) { notes.toList().also { notes.clear() } }

    override suspend fun open(url: String, desktop: Boolean, named: Set<String>) {
        withContext(Dispatchers.IO) { policy.pageProblem(url, named) }?.let { throw ToolFailure(it) }
        main { web ->
            this.named = named
            if (desktop != this.desktop) {
                this.desktop = desktop
                userAgent = if (desktop) desktopAgent(mobileAgent) else mobileAgent
                web.settings.userAgentString = userAgent
                layout(web)
            }
            load(web, url)
        }
    }

    private fun load(web: WebView, url: String) {
        navigation++
        loading = true
        error = null
        status = null
        pageHost = url.toHttpUrlOrNull()?.host
        web.loadUrl(url)
    }

    override suspend fun settle(timeoutMs: Long): BrowserPage.State {
        withTimeoutOrNull(timeoutMs) {
            // A click or script starts its navigation a moment later; a page that finished may go on to another one.
            var quiet = 0
            while (quiet < 4) {
                delay(100)
                quiet = if (loading && alive) 0 else quiet + 1
            }
        }
        return main { web -> BrowserPage.State(web.url.orEmpty(), web.title.orEmpty(), loading, error, status) }
    }

    override suspend fun evaluate(script: String): String? = main { web ->
        suspendCancellableCoroutine { continuation ->
            web.evaluateJavascript(script) { if (continuation.isActive) continuation.resumeWith(Result.success(it)) }
        }
    }?.takeUnless { it == "null" }

    override suspend fun picture(full: Boolean): BrowserPage.Picture {
        val (bitmap, cut) = main { web ->
            val screen = web.height
            // The page's own scale turns its height into the view's pixels.
            @Suppress("DEPRECATION") val content = (web.contentHeight * web.scale).toInt()
            val limit = MAX_PICTURE_HEIGHT
            val wanted = if (full) content.coerceIn(screen, maxOf(screen, limit)) else screen
            val x = web.scrollX
            val y = web.scrollY
            try {
                if (wanted != screen) {
                    layout(web, wanted)
                    web.scrollTo(0, 0)
                }
                // The renderer lays the page out and paints it in its own process.
                withTimeoutOrNull(3_000) {
                    suspendCancellableCoroutine { continuation ->
                        web.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
                        })
                    }
                }
                delay(if (wanted != screen) 500 else 100)
                val scale = pictureScale(web.width, wanted)
                val bitmap = Bitmap.createBitmap(maxOf(1, (web.width * scale).toInt()), maxOf(1, (wanted * scale).toInt()), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                canvas.scale(scale, scale)
                canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
                web.draw(canvas)
                bitmap to (full && content > limit)
            } finally {
                if (wanted != screen) {
                    layout(web)
                    web.scrollTo(x, y)
                }
            }
        }
        return withContext(Dispatchers.Default) {
            try {
                val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                BrowserPage.Picture(png, Pictures.encode(bitmap), cut)
            } finally {
                bitmap.recycle()
            }
        }
    }

    override fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)

    override suspend fun setCookies(url: String, values: List<String>) = withContext(Dispatchers.Main.immediate) {
        val manager = CookieManager.getInstance()
        values.forEach { manager.setCookie(url, it) }
        withContext(Dispatchers.IO) { manager.flush() }
    }

    // ---- shown to the user -------------------------------------------------------------------------

    override suspend fun show(timeoutMs: Long): BrowserPage.Shown {
        val done = CompletableDeferred<Unit>()
        val opened = main {
            closing = done
            val ticket = BrowserActivity.open(app, this)
            try {
                withTimeoutOrNull(OPEN_MS) { while (!shown && !done.isCompleted) delay(50) }
            } finally {
                // Windows take pages on this thread, so from here on either this one has the page or it never gets it.
                if (!shown) { BrowserActivity.cancel(ticket); closing = null }
            }
            shown || done.isCompleted
        }
        if (!opened) return BrowserPage.Shown.NOT_OPENED
        return if (withTimeoutOrNull(timeoutMs) { done.await() } == null) BrowserPage.Shown.STILL_OPEN else BrowserPage.Shown.CLOSED
    }

    /** Puts the page into [parent]; main thread. False when it is closed or shown elsewhere. */
    internal fun attach(activity: Context, parent: ViewGroup): Boolean {
        val web = view?.takeIf { alive } ?: return false
        (web.parent as? ViewGroup)?.removeView(web)
        wrapper.baseContext = activity
        web.setLayerType(View.LAYER_TYPE_NONE, null)
        parent.addView(web, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shown = true
        return true
    }

    /** Takes the page back out of [parent]; [ended]: the user is done with it, else its next window follows at once. */
    internal fun detach(parent: ViewGroup, ended: Boolean) {
        val web = view ?: return
        if (web.parent === parent) {
            parent.removeView(web)
            wrapper.baseContext = app
            web.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            layout(web)
            web.onResume()
            shown = !ended
        }
        if (ended) { closing?.complete(Unit); closing = null }
    }

    internal fun back(): Boolean {
        val web = view ?: return false
        if (!web.canGoBack()) return false
        web.goBack()
        return true
    }

    internal val address: String get() = view?.url.orEmpty()

    override suspend fun close() = withContext(Dispatchers.Main.immediate) { destroy() }

    private fun destroy() {
        alive = false
        loading = false
        shown = false
        closing?.complete(Unit)
        val web = view ?: return
        view = null
        (web.parent as? ViewGroup)?.removeView(web)
        web.stopLoading()
        web.destroy()
    }

    // ---- what a page may do ------------------------------------------------------------------------

    private fun refuse(web: WebView, reason: String) {
        navigation++
        web.stopLoading()
        error = reason
        loading = false
        note(reason)
    }

    /** Reports the site of [url], whose stored data can be cleared later. */
    private fun visit(url: String) { url.toHttpUrlOrNull()?.let { visited(BrowserSession.origin(it)) } }

    /** Checks an address off the main thread and then loads it. */
    private fun checkAndLoad(web: WebView, url: String) {
        loading = true
        val turn = ++navigation
        lookups.execute {
            val problem = policy.pageProblem(url, named)
            // Not View.post: a view without a window keeps such work until it gets one.
            handler.post { if (view === web && navigation == turn) { if (problem == null) load(web, url) else refuse(web, problem) } }
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            val scheme = request.url.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                if (scheme == "about" || !request.isForMainFrame && (scheme == "data" || scheme == "blob")) return false
                note("Refused to leave the browser for “${url.take(300)}”")
                return true
            }
            if (policy.knownPublic(url)) { if (request.isForMainFrame) navigation++; return false }
            if (request.isForMainFrame) { checkAndLoad(view, url); return true }
            // A frame cannot be loaded again from here, so its lookup is waited for, briefly.
            val host = pageHost
            return runCatching { !lookups.submit<Boolean> { policy.mayLoad(url, host, named) }.get(FRAME_LOOKUP_MS, TimeUnit.MILLISECONDS) }.getOrDefault(true)
        }

        /** Android calls this for the first address of a request only, not for those its redirects lead to. */
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            val allowed = if (request.isForMainFrame) url == "about:blank" || policy.pageProblem(url, named) == null
                else policy.mayLoad(url, pageHost, named)
            if (allowed) { visit(url); return null }
            note("Refused to load ${url.take(300)}")
            return refusal()
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            loading = true
            status = null
            pageHost = url.toHttpUrlOrNull()?.host
            visit(url)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            // Whatever way led here, the page that is shown has a checked address.
            if (url == "about:blank" || policy.knownPublic(url)) return
            lookups.execute {
                val problem = policy.pageProblem(url, named) ?: return@execute
                handler.post {
                    if (this@WebViewPage.view === view && view.url?.toHttpUrlOrNull()?.host == url.toHttpUrlOrNull()?.host) { refuse(view, problem); view.loadUrl("about:blank") }
                }
            }
        }

        override fun onPageFinished(view: WebView, url: String) { loading = false }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
            if (request.isForMainFrame) { error = failure.description.toString(); loading = false }
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) status = response.statusCode
        }

        @SuppressLint("WebViewClientOnReceivedSslError") // Always cancelled.
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, failure: SslError) {
            handler.cancel()
            note("Refused an insecure connection: the certificate of ${failure.url.take(300)} is not valid")
        }

        override fun onSafeBrowsingHit(view: WebView, request: WebResourceRequest, threatType: Int, callback: SafeBrowsingResponse) {
            note("Safe Browsing blocked ${request.url.toString().take(300)}")
            callback.backToSafety(true)
        }

        /** The page's process crashed or was ended for memory; without this answer the app would be ended too. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            destroy()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        private fun dialog(kind: String, text: String?, result: JsResult): Boolean {
            if (shown) return false
            note("The page showed a $kind, which was dismissed: ${text.orEmpty().take(300)}")
            result.cancel()
            return true
        }
        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult) = dialog("message", message, result)
        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult) = dialog("question", message, result)
        override fun onJsPrompt(view: WebView, url: String?, message: String?, value: String?, result: JsPromptResult) = dialog("prompt", message, result)
        override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean { result.confirm(); return true }
        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false
        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<android.net.Uri>>, params: FileChooserParams): Boolean {
            callback.onReceiveValue(null)
            note("The page asked for a file, which the browser cannot give it")
            return true
        }
    }

    companion object {
        const val PHONE_WIDTH = 412
        const val PHONE_HEIGHT = 915
        const val DESKTOP_WIDTH = 1280
        const val DESKTOP_HEIGHT = 800
        const val MAX_PICTURE_HEIGHT = 20_000
        private const val MAX_PICTURE_WIDTH = 1_440
        private const val MAX_PIXELS = 16_000_000f
        private const val MAX_NOTES = 20
        private const val OPEN_MS = 6_000L
        private const val FRAME_LOOKUP_MS = 400L

        private val lookups = Executors.newFixedThreadPool(2) { Thread(it, "browser-lookup").apply { isDaemon = true } }

        suspend fun create(context: Context, policy: BrowserPolicy, visited: (String) -> Unit): WebViewPage = withContext(Dispatchers.Main.immediate) {
            WebViewPage(context.applicationContext, policy, visited).also {
                try { it.build() } catch (e: RuntimeException) {
                    throw ToolFailure("The browser is not available: Android System WebView is missing, disabled or being updated.")
                }
            }
        }

        internal fun refusal() = WebResourceResponse("text/plain", "utf-8", 403, "Refused", emptyMap(), ByteArray(0).inputStream())

        /** Shrinks a picture to a readable width and a size that fits into memory. */
        internal fun pictureScale(width: Int, height: Int): Float =
            minOf(1f, MAX_PICTURE_WIDTH / width.toFloat(), sqrt(MAX_PIXELS / (width.toFloat() * height)))

        /** The same browser as a desktop one, as "Desktop site" in a browser's menu does. */
        internal fun desktopAgent(mobile: String): String =
            mobile.replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace(Regex(" Version/\\S+"), "").replace(" Mobile Safari", " Safari")
    }
}
