package com.colamusic.core.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Attaches salted-MD5 Subsonic auth params to every request and rewrites the URL
 * to the session's base URL if the relative path starts with /rest.
 *
 * Per call: new random salt + token = MD5(password + salt).
 */
class SubsonicAuthInterceptor(
    private val sessionProvider: () -> SubsonicConfig?,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()

        // Only rewrite Subsonic-bound requests (path contains /rest/). Third-party
        // calls on the shared OkHttpClient — LRCLIB, NetEase, QQ Music for lyric
        // lookups — must pass through untouched. Previously this interceptor
        // rewrote every request to the Navidrome host, which is why LRCLIB
        // silently failed for English (and all) songs before v0.3.7.
        if (!original.url.encodedPath.contains("/rest/")) {
            return chain.proceed(original)
        }

        // Pre-signed URLs built via SubsonicUrls (e.g. cover art, streams, downloads)
        // already carry u/t/s and the reverse-proxy prefix — do not rewrite or double-sign them.
        if (original.url.queryParameter("u") != null &&
            original.url.queryParameter("t") != null &&
            original.url.queryParameter("s") != null
        ) {
            return chain.proceed(original)
        }

        val cfg = sessionProvider() ?: return Response.Builder()
            .request(original)
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("No Subsonic session")
            .body("".toResponseBody(null))
            .build()

        val baseHttpUrl = cfg.baseUrl.trimEnd('/').toHttpUrlOrNull()
            ?: throw java.io.IOException("Invalid server URL: ${cfg.baseUrl}")
        val salt = randomHex(16)
        val token = md5Hex(cfg.password + salt)

        val rewritten = original.url.newBuilder()
            .scheme(baseHttpUrl.scheme)
            .host(baseHttpUrl.host)
            .port(baseHttpUrl.port)
            .addQueryParameter("u", cfg.username)
            .addQueryParameter("t", token)
            .addQueryParameter("s", salt)
            .addQueryParameter("v", cfg.apiVersion)
            .addQueryParameter("c", cfg.clientName)
            .addQueryParameter("f", "json")
            .build()
        // Preserve base URL's path prefix (e.g. if Navidrome is reverse-proxied under /music)
        val basePrefix = baseHttpUrl.encodedPath.trimEnd('/')
        val prefixedPath = if (basePrefix.isBlank() || rewritten.encodedPath.startsWith("$basePrefix/")) {
            rewritten.encodedPath
        } else {
            basePrefix + rewritten.encodedPath
        }
        val finalUrl = rewritten.newBuilder().encodedPath(prefixedPath).build()

        return chain.proceed(original.newBuilder().url(finalUrl).build())
    }

    private fun md5Hex(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val bytes = md.digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString(separator = "") { "%02x".format(it) }
    }

    private fun randomHex(nBytes: Int): String {
        val buf = ByteArray(nBytes)
        SecureRandom().nextBytes(buf)
        return buf.joinToString(separator = "") { "%02x".format(it) }
    }
}
