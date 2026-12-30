package com.eggman.backstage.browser

import com.eggman.backstage.exec.ScreenImage
import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/** One page of the agent's browser. [WebViewPage] is the real one. */
interface BrowserPage {
    data class State(val url: String, val title: String, val loading: Boolean, val error: String? = null, val status: Int? = null)
    class Picture(val png: ByteArray, val image: ScreenImage, val cut: Boolean)
    enum class Shown { NOT_OPENED, CLOSED, STILL_OPEN }

    /** False once its process died or it was closed. */
    val alive: Boolean
    /** The user has it on the screen. */
    val shown: Boolean
    val userAgent: String

    /** Starts loading [url]; [named] are the private hosts the user named. */
    suspend fun open(url: String, desktop: Boolean, named: Set<String>)
    /** Waits until nothing loads any more, at most [timeoutMs]. */
    suspend fun settle(timeoutMs: Long): State
    /** The JSON value of [script], or null when it does not parse. */
    suspend fun evaluate(script: String): String?
    suspend fun picture(full: Boolean): Picture
    /** The Cookie header for [url]. */
    fun cookies(url: String): String?
    suspend fun setCookies(url: String, values: List<String>)
    /** What happened in the page since the last call and is not part of its text: dialogs, offered downloads, refused addresses. */
    fun notices(): List<String>
    /** Shows it to the user until they close it, at most [timeoutMs]. */
    suspend fun show(timeoutMs: Long): Shown
    suspend fun close()
}

/** The open pages: one per chat, at most [maxOpen], each closed [idleMs] after its last use. */
class BrowserPages(
    private val scope: CoroutineScope,
    private val maxOpen: Int = 3,
    private val idleMs: Long = 10 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
    private val create: suspend () -> BrowserPage,
) {
    private class Entry(val page: BrowserPage) {
        val turn = Mutex()
        val users = AtomicInteger()
        @Volatile var lastUsed = 0L
    }

    private val lock = Mutex()
    private val entries = LinkedHashMap<String, Entry>()
    private var sweeper: Job? = null

    /** Runs [block] on [chat]'s page, one caller at a time. Without a page: a new one ([openNew]) or a [ToolFailure]. */
    suspend fun <T> use(chat: String, openNew: Boolean = false, block: suspend (BrowserPage) -> T): T {
        val entry = lock.withLock { entry(chat, openNew).also { it.users.incrementAndGet() } }
        try {
            return entry.turn.withLock {
                if (!entry.page.alive) throw ToolFailure("The page was closed. Open it again with browser_open.")
                if (entry.page.shown) throw ToolFailure(SHOWN)
                block(entry.page)
            }
        } finally {
            entry.lastUsed = now()
            entry.users.decrementAndGet()
            startSweeper()
        }
    }

    private suspend fun entry(chat: String, openNew: Boolean): Entry {
        entries[chat]?.let { if (it.page.alive) return it else remove(chat) }
        if (!openNew) throw ToolFailure("No page is open. Open one with browser_open first (pages close after 10 minutes without use).")
        while (entries.size >= maxOpen) {
            val oldest = entries.filterValues { it.users.get() == 0 && !it.page.shown }.minByOrNull { it.value.lastUsed }?.key
                ?: throw ToolFailure("$maxOpen browser pages are in use by other chats. Try again later.")
            remove(oldest)
        }
        return Entry(create()).also { it.lastUsed = now(); entries[chat] = it }
    }

    /** Closes [chat]'s page; false when none is open. */
    suspend fun close(chat: String): Boolean = lock.withLock {
        val entry = entries[chat] ?: return false
        if (entry.users.get() > 0) throw ToolFailure("The page is in use. Wait for the other call to end.")
        if (entry.page.shown) throw ToolFailure(SHOWN)
        remove(chat)
        true
    }

    suspend fun closeAll() = lock.withLock { entries.keys.toList().forEach { remove(it) } }

    /** Closes what was not used for [idleMs]; returns how many pages stay open. */
    internal suspend fun sweep(): Int = lock.withLock {
        entries.filterValues { !it.page.alive || it.users.get() == 0 && !it.page.shown && now() - it.lastUsed >= idleMs }.keys.toList().forEach { remove(it) }
        entries.size
    }

    private suspend fun remove(chat: String) { entries.remove(chat)?.page?.close() }

    @Synchronized private fun startSweeper() {
        if (sweeper?.isActive == true) return
        sweeper = scope.launch {
            do delay(idleMs / 10) while (sweep() > 0)
        }
    }

    private companion object { const val SHOWN = "The user is using this page on the phone. Wait until they close it." }
}
