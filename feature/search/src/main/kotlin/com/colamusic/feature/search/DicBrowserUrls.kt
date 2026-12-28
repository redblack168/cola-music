package com.colamusic.feature.search

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Strict official DIC Music system-browser URL builder & allowlist.
 *
 * Phone-only browser workflow:
 * - Never embeds WebViews, cookies, scripts, DOM scraping, or credentials.
 * - Opens ONLY official `https://dicmusic.com/login.php` or
 *   `https://dicmusic.com/torrents.php?searchstr=<encoded query>` on explicit user tap.
 */
object DicBrowserUrls {
    const val LOGIN_URL = "https://dicmusic.com/login.php"
    private const val SEARCH_PREFIX = "https://dicmusic.com/torrents.php?searchstr="

    fun searchUrl(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
        return "$SEARCH_PREFIX$encoded"
    }

    fun isAllowedUrl(url: String): Boolean {
        if (url.contains('\n') || url.contains('\r') || url.contains('@')) return false
        if (url == LOGIN_URL) return true
        if (!url.startsWith(SEARCH_PREFIX)) return false
        return url.length > SEARCH_PREFIX.length
    }
}
