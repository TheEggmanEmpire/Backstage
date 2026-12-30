package com.eggman.backstage.browser

import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.tools.ToolArgumentException
import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class BrowserDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val files by lazy { AgentFiles(folder.root, "t") }
    private val words = listOf("get the file from localhost")

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun url(path: String): HttpUrl = "http://localhost:${server.port}$path".toHttpUrl()
    private suspend fun get(path: String, words: List<String>? = this.words, name: String? = null, max: Long = 1_000_000, port: Int? = null) =
        BrowserDownload(ownPort = { port }).fetch(url(path), { if ("/private" in it) "sid=1" else null }, "TestBrowser/1", words, files, name, max)

    @Test fun sendsTheCookiesOfEachAddressAndFollowsRedirects() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/private/report"))
        server.enqueue(MockResponse().setBody("content").setHeader("Content-Disposition", "attachment; filename=\"../Report 1.pdf\""))
        val file = get("/start")
        assertEquals("Report 1.pdf", file.name)
        assertEquals("content", file.readText())
        assertNull(server.takeRequest().getHeader("Cookie"))
        val second = server.takeRequest()
        assertEquals("sid=1", second.getHeader("Cookie"))
        assertEquals("TestBrowser/1", second.getHeader("User-Agent"))
    }

    @Test fun localServersNeedTheUsersWordsAndOwnServerIsRefused() = runBlocking {
        for (attempt in listOf(suspend { get("/x", words = listOf("get the file")) }, suspend { get("/x", words = null) }, suspend { get("/x", port = server.port) })) {
            try { attempt(); fail("downloaded") } catch (_: ToolArgumentException) { }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun aRedirectToAnotherLocalAddressIsRefused() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${server.port}/secret"))
        try { get("/x"); fail("followed") } catch (_: ToolArgumentException) { }
        assertEquals(1, server.requestCount)
    }

    @Test fun failuresAndLargeFilesLeaveNothing() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("x".repeat(3_000)))
        server.enqueue(MockResponse().setChunkedBody("x".repeat(3_000), 500))
        try { get("/a"); fail() } catch (e: ToolFailure) { assertTrue(e.message!!.contains("404")) }
        repeat(2) { try { get("/a", max = 2_000); fail() } catch (_: ToolFailure) { } catch (_: java.io.IOException) { } }
        assertEquals(emptyList<Any>(), files.folder.listFiles().orEmpty().toList())
    }

    @Test fun cancellingStopsTheTransfer() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(500_000))).throttleBody(1_000, 1, TimeUnit.SECONDS))
        val job = async(Dispatchers.Default) { get("/slow") }
        while (server.requestCount == 0) delay(10)
        delay(200)
        val start = System.nanoTime()
        job.cancel()
        try { job.await(); fail() } catch (_: CancellationException) { }
        job.join()
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 5)
        assertFalse(files.folder.listFiles().orEmpty().any())
    }

    @Test fun fileNames() {
        fun name(url: String, disposition: String? = null, type: String? = null) = BrowserDownload.fileName(url.toHttpUrl(), disposition, type)
        assertEquals("a b.zip", name("https://x.example/files/a%20b.zip?x=1"))
        assertEquals("Übersicht.csv", name("https://x.example/dl", "attachment; filename=\"x.csv\"; filename*=UTF-8''%C3%9Cbersicht.csv"))
        assertEquals("plain.txt", name("https://x.example/dl", "attachment; filename=plain.txt; size=3"))
        assertEquals("export.pdf", name("https://x.example/export", null, "application/pdf; charset=x"))
        assertEquals("passwd", name("https://x.example/dl", "attachment; filename=\"../../etc/passwd\""))
        assertEquals("x.example.html", name("https://x.example/", null, "text/html"))
    }
}
