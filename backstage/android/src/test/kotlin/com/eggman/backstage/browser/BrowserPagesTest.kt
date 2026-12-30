package com.eggman.backstage.browser

import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A page whose scripts are answered by [answer]. */
open class FakePage(var address: String = "https://site.example/") : BrowserPage {
    override var alive = true
    override var shown = false
    override val userAgent = "TestBrowser/1"
    val scripts = mutableListOf<String>()
    val opened = mutableListOf<String>()
    var state: () -> BrowserPage.State = { BrowserPage.State(address, "Title", loading = false) }
    var answer: suspend (String) -> String? = { "null" }
    var jar = ""
    val set = mutableListOf<String>()
    val notes = mutableListOf<String>()
    var showing: suspend () -> BrowserPage.Shown = { BrowserPage.Shown.CLOSED }
    override suspend fun open(url: String, desktop: Boolean, named: Set<String>) { opened += "$url $desktop $named"; address = url }
    override suspend fun settle(timeoutMs: Long) = state()
    override suspend fun evaluate(script: String): String? { scripts += script; return answer(script) }
    override suspend fun picture(full: Boolean) = BrowserPage.Picture(byteArrayOf(1, 2, 3), com.eggman.backstage.exec.ScreenImage("SU1H", "image/jpeg", 10, 20, 10, 20), full)
    override fun cookies(url: String): String? = jar
    override suspend fun setCookies(url: String, values: List<String>) { set += values; if (values.any { "Max-Age=0" in it }) jar = "" }
    override fun notices() = notes.toList().also { notes.clear() }
    override suspend fun show(timeoutMs: Long) = showing()
    override suspend fun close() { alive = false }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserPagesTest {
    private val made = mutableListOf<FakePage>()
    private fun TestScope.pages() = BrowserPages(backgroundScope, now = { testScheduler.currentTime }) { FakePage().also { made += it } }

    private suspend fun fails(block: suspend () -> Unit): String = try { block(); fail("no failure"); "" } catch (e: ToolFailure) { e.message!! }

    @Test fun aChatKeepsItsPage() = runTest {
        val pages = pages()
        assertTrue(fails { pages.use("a") { } }.contains("browser_open"))
        val first = pages.use("a", openNew = true) { it }
        assertSame(first, pages.use("a", openNew = true) { it })
        assertNotSame(first, pages.use("b", openNew = true) { it })
    }

    @Test fun theLeastRecentlyUsedPageMakesRoomButNeverABusyOne() = runTest {
        val pages = pages()
        val hold = CompletableDeferred<Unit>()
        launch { pages.use("a", openNew = true) { hold.await() } }
        runCurrent()
        for (chat in listOf("b", "c")) { advanceTimeBy(1_000); pages.use(chat, openNew = true) { } }
        advanceTimeBy(1_000)
        pages.use("d", openNew = true) { }
        assertEquals(listOf(true, false, true, true), made.map { it.alive })
        hold.complete(Unit)
    }

    @Test fun nothingIsClosedWhenAllPagesAreInUse() = runTest {
        val pages = pages()
        val hold = CompletableDeferred<Unit>()
        listOf("a", "b", "c").forEach { launch { pages.use(it, openNew = true) { hold.await() } } }
        runCurrent()
        assertTrue(fails { pages.use("d", openNew = true) { } }.contains("in use"))
        assertTrue(made.all { it.alive })
        hold.complete(Unit)
    }

    @Test fun unusedPagesCloseAfterTenMinutes() = runTest {
        val pages = pages()
        pages.use("a", openNew = true) { }
        advanceTimeBy(9 * 60_000L)
        assertTrue(made[0].alive)
        pages.use("a") { }
        advanceTimeBy(9 * 60_000L)
        assertTrue(made[0].alive)
        advanceTimeBy(3 * 60_000L)
        assertFalse(made[0].alive)
        assertTrue(fails { pages.use("a") { } }.contains("No page is open"))
    }

    @Test fun aPageTheUserLooksAtStaysAndIsNotTouched() = runTest {
        val pages = pages()
        pages.use("a", openNew = true) { }
        made[0].shown = true
        advanceTimeBy(30 * 60_000L)
        assertTrue(made[0].alive)
        assertTrue(fails { pages.use("a") { } }.contains("user is using"))
        assertTrue(fails { pages.close("a") }.contains("user is using"))
        assertTrue(made[0].alive)
        made[0].shown = false
        advanceTimeBy(12 * 60_000L)
        assertFalse(made[0].alive)
    }

    @Test fun callsOnOnePageWaitForEachOther() = runTest {
        val pages = pages()
        val hold = CompletableDeferred<Unit>()
        val order = mutableListOf<Int>()
        launch { pages.use("a", openNew = true) { order += 1; hold.await(); order += 2 } }
        runCurrent()
        val second = async { pages.use("a") { order += 3 } }
        runCurrent()
        assertEquals(listOf(1), order)
        hold.complete(Unit)
        second.await()
        assertEquals(listOf(1, 2, 3), order)
    }

    @Test fun aCrashedPageIsReplaced() = runTest {
        val pages = pages()
        pages.use("a", openNew = true) { }
        made[0].alive = false
        assertTrue(fails { pages.use("a") { } }.contains("browser_open"))
        pages.use("a", openNew = true) { }
        assertEquals(2, made.size)
        assertTrue(pages.close("a"))
        assertFalse(pages.close("a"))
    }
}
