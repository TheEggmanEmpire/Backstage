package com.eggman.backstage.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.eggman.backstage.shell.ShellLifecycle
import com.eggman.backstage.ui.theme.BackstageTheme
import com.eggman.backstage.ui.theme.MatchSystemBars
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The agent's page on the phone, for what only the user can do: sign in, solve a check. The agent waits meanwhile. */
class BrowserActivity : ComponentActivity(), ShellLifecycle.OverThePhone {
    private var page: WebViewPage? = null
    private lateinit var frame: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        frame = FrameLayout(this)
        val page = waiting[intent.getStringExtra(EXTRA_PAGE)]
        if (page == null || !page.attach(this, frame)) { finish(); return }
        this.page = page
        setContent { BackstageTheme { MatchSystemBars(); Content(page) } }
    }

    override fun onDestroy() {
        // Only a rotation or resize brings this window back at once. When Android removes it for another reason the agent
        // may go on, so the window must not take the page again later.
        val ended = !isChangingConfigurations
        page?.detach(frame, ended)
        if (ended) intent.getStringExtra(EXTRA_PAGE)?.let(waiting::remove)
        super.onDestroy()
    }

    @Composable
    private fun Content(page: WebViewPage) {
        BackHandler { if (!page.back()) finish() }
        val address by produceState(page.address) {
            while (true) { value = page.address; if (!page.alive) finish(); delay(500) }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Agent browser", style = MaterialTheme.typography.titleMedium)
                        Text(site(address), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.StartEllipsis)
                    }
                    Button(onClick = ::finish) { Text("Done") }
                }
                AndroidView({ frame }, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }

    companion object {
        private const val EXTRA_PAGE = "com.eggman.backstage.extra.BROWSER_PAGE"
        private val waiting = ConcurrentHashMap<String, WebViewPage>()

        /** Opens [page] and returns the ticket of its window, with which [cancel] keeps a late window from getting the page. */
        internal fun open(context: Context, page: WebViewPage): String {
            waiting.entries.removeAll { it.value === page || !it.value.alive }
            val id = UUID.randomUUID().toString()
            waiting[id] = page
            runCatching {
                context.startActivity(Intent(context, BrowserActivity::class.java).putExtra(EXTRA_PAGE, id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
            }.onFailure { waiting.remove(id) }
            return id
        }

        internal fun cancel(ticket: String) { waiting.remove(ticket) }

        /** The scheme and host, so the user sees where they sign in. */
        internal fun site(url: String): String = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}" } ?: url.take(100)
    }
}
