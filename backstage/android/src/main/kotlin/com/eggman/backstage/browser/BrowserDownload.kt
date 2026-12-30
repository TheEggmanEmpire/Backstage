package com.eggman.backstage.browser

import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.tools.FetchUrlPolicy
import com.eggman.backstage.tools.ToolArgumentException
import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URLDecoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Downloads a file with the browser's cookies into the chat's files. Each address on the way, redirects included, is
 * looked up and checked once and then connected to exactly as checked.
 */
class BrowserDownload(
    private val ownPort: () -> Int? = { null },
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    /** The connection in use, so that it can be ended from outside; after that none starts any more. */
    private class Connection {
        private var call: Call? = null
        private var stopped = false
        @Synchronized fun use(next: Call) { call = next; if (stopped) next.cancel() }
        @Synchronized fun stop() { stopped = true; call?.cancel() }
    }

    suspend fun fetch(
        url: HttpUrl, cookies: (String) -> String?, userAgent: String, userWords: List<String>?, files: AgentFiles,
        name: String? = null, maxBytes: Long = AgentFiles.MAX_BYTES,
    ): File = withContext(Dispatchers.IO) {
        val current = Connection()
        // Blocking reads do not notice a cancelled task; ending the connection makes them fail.
        val watch = launch { try { awaitCancellation() } finally { current.stop() } }
        try {
            follow(url, cookies, userAgent, userWords, files, name, maxBytes, current)
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            watch.cancel()
        }
    }

    private fun follow(
        url: HttpUrl, cookies: (String) -> String?, userAgent: String, userWords: List<String>?, files: AgentFiles,
        name: String?, maxBytes: Long, current: Connection,
    ): File {
        val base = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).proxy(Proxy.NO_PROXY)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(15, TimeUnit.MINUTES).build()
        try {
            var target = url
            for (hop in 0..MAX_REDIRECTS) {
                val addresses = FetchUrlPolicy.addresses(target.host, userWords, resolve)
                if (target.port == ownPort() && addresses.any(FetchUrlPolicy::restricted)) throw ToolArgumentException("Refused: this is Backstage's own server.")
                val host = target.host
                val client = base.newBuilder().dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        if (hostname == host) addresses else throw UnknownHostException("Unexpected host $hostname")
                }).build()
                val request = Request.Builder().url(target).header("User-Agent", userAgent)
                    .apply { cookies(target.toString())?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }.build()
                val next = client.newCall(request).also(current::use).execute().use { response ->
                    if (response.code in REDIRECTS) {
                        response.header("Location")?.let(target::resolve) ?: throw ToolFailure("The server's redirect has no valid address.")
                    } else {
                        if (!response.isSuccessful) throw ToolFailure("HTTP ${response.code} for $target")
                        val body = response.body ?: throw ToolFailure("The server sent no file.")
                        if (body.contentLength() > maxBytes) throw ToolFailure("The file is larger than ${maxBytes / 1_048_576} MB.")
                        return files.save(name ?: fileName(target, response.header("Content-Disposition"), response.header("Content-Type")), body.byteStream(), maxBytes)
                    }
                }
                target = next
            }
            throw ToolFailure("Too many redirects.")
        } finally {
            base.connectionPool.evictAll()
            base.dispatcher.executorService.shutdown()
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 8
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** The server's name for the file, else the last part of its address, with an ending that fits its type. */
        fun fileName(url: HttpUrl, disposition: String?, type: String?): String {
            val given = disposition?.let { d ->
                Regex("filename\\*\\s*=\\s*(?:UTF-8|ISO-8859-1)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
                    ?.let { runCatching { URLDecoder.decode(it.trim().replace("+", "%2B"), "UTF-8") }.getOrNull() }
                    ?: Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
                    ?: Regex("filename\\s*=\\s*([^;\\s]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)
            }
            val name = AgentFiles.clean(given ?: url.pathSegments.lastOrNull { it.isNotEmpty() } ?: url.host)
            if ('.' in name.drop(1) && (given != null || url.pathSegments.any { it.isNotEmpty() })) return name
            return name + (ENDINGS[type?.substringBefore(';')?.trim()?.lowercase()] ?: "")
        }

        private val ENDINGS = mapOf("text/html" to ".html", "text/plain" to ".txt", "text/csv" to ".csv", "application/pdf" to ".pdf",
            "application/json" to ".json", "application/zip" to ".zip", "image/jpeg" to ".jpg", "image/png" to ".png", "image/webp" to ".webp",
            "image/gif" to ".gif", "audio/mpeg" to ".mp3", "video/mp4" to ".mp4")
    }
}
