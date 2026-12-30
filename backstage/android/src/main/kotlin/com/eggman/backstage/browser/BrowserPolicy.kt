package com.eggman.backstage.browser

import com.eggman.backstage.tools.FetchUrlPolicy
import com.eggman.backstage.tools.ToolArgumentException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Which addresses the agent's browser may load. Only http and https; hosts in the local network, on this phone or with
 * reserved addresses need the exact host in the user's own words, and even then only pages of that host may use it.
 *
 * This makes it hard for a website to reach the user's network, not impossible: WebView looks a host up again when it
 * connects, and it does not report where the redirects of pictures, scripts and other embedded requests lead. An answer
 * that allows a host is therefore kept only for a moment, and a host with a private address stays private for a while.
 */
class BrowserPolicy(
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    /** The app's own server on this phone, which no page may talk to. */
    private val ownPort: () -> Int? = { null },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private enum class Kind { PUBLIC, PRIVATE, NEVER, UNKNOWN }
    private class Known(val kind: Kind, val at: Long)

    private val hosts = ConcurrentHashMap<String, Known>()

    private fun known(host: String): Kind? =
        hosts[host]?.takeIf { now() - it.at < if (it.kind == Kind.PUBLIC) PUBLIC_MS else PRIVATE_MS }?.kind

    /** Why [url] may not be shown as a page, or null. Looks the host up: not for the main thread. */
    fun pageProblem(url: String, named: Set<String>): String? {
        val target = url.toHttpUrlOrNull() ?: return "Only http and https pages can be opened."
        return when (kind(target.host)) {
            Kind.PUBLIC -> null
            Kind.UNKNOWN -> "The host ${target.host} was not found."
            Kind.NEVER -> "The address of ${target.host} cannot be opened."
            Kind.PRIVATE -> when {
                target.host !in named -> "Refused: ${target.host} is in the local network or on this phone. That needs this exact host in the user's own request."
                target.port == ownPort() -> "Refused: this is Backstage's own server."
                else -> null
            }
        }
    }

    /** Whether a page of [pageHost] may load [url] (picture, script, frame, request). Looks the host up. */
    fun mayLoad(url: String, pageHost: String?, named: Set<String>): Boolean {
        if (INLINE.any { url.startsWith(it, ignoreCase = true) }) return true
        val target = url.toHttpUrlOrNull() ?: return false
        return when (kind(target.host)) {
            Kind.PUBLIC -> true
            Kind.PRIVATE -> target.host == pageHost && target.host in named && target.port != ownPort()
            else -> false
        }
    }

    /** True when [url]'s host was looked up a moment ago and is a public one. Never blocks. */
    fun knownPublic(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return known(host) == Kind.PUBLIC
    }

    private fun kind(host: String): Kind {
        known(host)?.let { return it }
        val addresses = runCatching { resolve(host) }.getOrDefault(emptyList())
        val kind = when {
            addresses.isEmpty() -> Kind.UNKNOWN
            addresses.any { it.isAnyLocalAddress || it.isMulticastAddress } -> Kind.NEVER
            addresses.any(FetchUrlPolicy::restricted) -> Kind.PRIVATE
            else -> Kind.PUBLIC
        }
        // Public hosts are looked up again anyway; forgetting a private one would let it change its address.
        if (hosts.size > MAX_HOSTS) hosts.values.removeIf { it.kind == Kind.PUBLIC || now() - it.at >= PRIVATE_MS }
        if (kind != Kind.UNKNOWN) hosts[host] = Known(kind, now())
        return kind
    }

    companion object {
        const val MAX_URL = 4_000
        /** Long enough for a navigation and the request that follows it. */
        private const val PUBLIC_MS = 2_000L
        /** Not for ever: a hotel's sign-in page answers for every host with an address of its own network. */
        private const val PRIVATE_MS = 30 * 60_000L
        private const val MAX_HOSTS = 2_000
        private val INLINE = listOf("data:", "blob:", "about:blank", "about:srcdoc")
        private val BARE_HOST = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}.-]*(:\\d{1,5})?([/?#].*)?")

        /** The address meant by [input]; an address without a scheme is https. */
        fun parse(input: String): HttpUrl {
            val text = input.trim()
            if (text.length > MAX_URL) throw ToolArgumentException("The URL is longer than $MAX_URL characters")
            if (text.any { it.isISOControl() || it.isWhitespace() }) throw ToolArgumentException("The URL contains spaces or control characters")
            val url = when {
                text.startsWith("http://", true) || text.startsWith("https://", true) -> text.toHttpUrlOrNull()
                BARE_HOST.matches(text) -> "https://$text".toHttpUrlOrNull()
                else -> null
            } ?: throw ToolArgumentException("Only valid http(s) URLs can be opened")
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw ToolArgumentException("URLs with a user name or password in them are not opened")
            return url
        }

        /** [host] when the user wrote it themselves; then it may be a private one. */
        fun named(host: String, userWords: List<String>?): Set<String> =
            if (FetchUrlPolicy.userNamedHost(host, userWords)) setOf(host) else emptySet()
    }
}
