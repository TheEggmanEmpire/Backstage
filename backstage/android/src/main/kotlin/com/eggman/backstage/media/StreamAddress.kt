package com.eggman.backstage.media

import com.eggman.backstage.tools.FetchUrlPolicy
import com.eggman.backstage.tools.ToolArgumentException
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Follows the redirects of an https address before it goes to the player, because the player cannot check where a
 * redirect leads: every host on the way must be a public one, or one the user named.
 */
internal object StreamAddress {
    private const val MAX_HOPS = 6

    fun resolve(
        url: String, userWords: List<String>?, lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
        redirect: (HttpUrl, List<InetAddress>) -> String? = ::ask,
    ): String {
        var next = url.trim().toHttpUrlOrNull() ?: throw ToolArgumentException("url must be a valid https address")
        repeat(MAX_HOPS) {
            if (!next.isHttps) throw ToolArgumentException("Only https addresses can be played")
            if (next.username.isNotEmpty() || next.password.isNotEmpty()) throw ToolArgumentException("The address must not contain a user name or password")
            val addresses = FetchUrlPolicy.addresses(next.host, userWords, lookup)
            val location = redirect(next, addresses) ?: return next.toString()
            next = next.resolve(location) ?: throw IOException("The stream leads to an address that cannot be played.")
        }
        throw IOException("The stream redirects too often.")
    }

    /** The Location of a redirect, or null for the stream itself. */
    private fun ask(url: HttpUrl, addresses: List<InetAddress>): String? {
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
            .dns(object : Dns { override fun lookup(hostname: String) = addresses }).build()
        try {
            client.newCall(Request.Builder().url(url).header("Range", "bytes=0-1").build()).execute().use { r ->
                return when {
                    r.code in setOf(301, 302, 303, 307, 308) -> r.header("Location") ?: throw IOException("The stream has a broken redirect.")
                    r.isSuccessful || r.code == 416 -> null
                    else -> throw IOException("The server answered ${r.code} for this stream.")
                }
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
