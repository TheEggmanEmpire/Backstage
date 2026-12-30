package com.eggman.backstage.browser

import okhttp3.HttpUrl

/** Reading and expiring cookies through the only form Android offers them in: the Cookie header of an address. */
object CookieText {
    /** Name and value of each cookie in a Cookie [header]. */
    fun parse(header: String?): List<Pair<String, String>> = header.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }
        .map { part -> if ('=' in part) part.substringBefore('=').trim() to part.substringAfter('=').trim() else "" to part }

    /**
     * Set-Cookie values that remove the cookie [name] of [url]. The header does not say for which domain and path a
     * cookie was set, so every combination that reaches [url] is covered.
     */
    fun expire(name: String, url: HttpUrl): List<String> {
        val secure = if (url.isHttps) "; Secure" else ""
        val end = "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT$secure"
        // A __Host- cookie is only accepted without a domain and for the whole host.
        if (name.startsWith("__Host-")) return listOf("$name$end; Path=/")
        val labels = url.host.split('.')
        val isName = ':' !in url.host && url.host.any { it.isLetter() }
        val domains = listOf<String?>(null) + if (isName) (0..labels.size - 2).map { labels.drop(it).joinToString(".") } else emptyList()
        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val paths = (0..segments.size).flatMap { n -> val p = "/" + segments.take(n).joinToString("/"); if (n == 0) listOf(p) else listOf(p, "$p/") }
        return domains.flatMap { d -> paths.map { p -> "$name$end; Path=$p" + (d?.let { "; Domain=$it" } ?: "") } }
    }
}
