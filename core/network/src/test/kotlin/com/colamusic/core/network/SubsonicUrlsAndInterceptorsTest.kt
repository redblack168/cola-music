package com.colamusic.core.network

import com.colamusic.core.network.emby.EmbyAuthInterceptor
import com.colamusic.core.network.emby.EmbyConfig
import com.colamusic.core.network.plex.PlexAuthInterceptor
import com.colamusic.core.network.plex.PlexConfig
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SubsonicUrlsAndInterceptorsTest {

    private val subsonicCfg = SubsonicConfig(
        baseUrl = "http://proxy.lan/music",
        username = "alice",
        password = "secret",
    )

    @Test
    fun `coverArtUrl is stable across repeated calls for Coil cache hits`() {
        val u1 = SubsonicUrls.coverArtUrl(subsonicCfg, "al-123", 640)
        val u2 = SubsonicUrls.coverArtUrl(subsonicCfg, "al-123", 640)
        assertEquals(u1, u2)
        assertTrue(u1.startsWith("http://proxy.lan/music/rest/getCoverArt.view?"))
    }

    @Test
    fun `streamUrl generates fresh salts and encodes CJK safely`() {
        val u1 = SubsonicUrls.streamUrl(subsonicCfg, "歌曲 1", formatRaw = true)
        val u2 = SubsonicUrls.streamUrl(subsonicCfg, "歌曲 1", formatRaw = true)
        assertNotEquals(u1, u2)
        assertTrue(u1.contains("format=raw"))
        assertTrue(u1.contains("%20"))
    }

    @Test
    fun `SubsonicAuthInterceptor passes pre-signed reverse-proxy URL through without doubling`() {
        val ic = SubsonicAuthInterceptor { subsonicCfg }
        val signed = SubsonicUrls.streamUrl(subsonicCfg, "song-9", formatRaw = true)
        val chain = FakeChain(Request.Builder().url(signed).build())
        ic.intercept(chain)
        val fired = chain.fired!!.url
        assertEquals("/music/rest/stream.view", fired.encodedPath)
        assertEquals(1, fired.queryParameterValues("u").size)
        assertEquals(1, fired.queryParameterValues("t").size)
    }

    @Test(expected = IOException::class)
    fun `SubsonicAuthInterceptor throws IOException on invalid baseUrl`() {
        val ic = SubsonicAuthInterceptor { SubsonicConfig("not a url", "u", "p") }
        ic.intercept(FakeChain(Request.Builder().url("http://127.0.0.1/rest/ping.view").build()))
    }

    @Test
    fun `EmbyAuthInterceptor preserves reverse-proxy path prefix`() {
        val cfg = EmbyConfig(
            baseUrl = "https://home.example.com/jellyfin",
            accessToken = "tok123",
            userId = "u1",
            username = "bob",
            deviceId = "dev1",
        )
        val ic = EmbyAuthInterceptor({ cfg }, { null })
        val chain = FakeChain(Request.Builder().url("http://127.0.0.1/Users/u1/Items").build())
        ic.intercept(chain)
        val fired = chain.fired!!
        assertEquals("https", fired.url.scheme)
        assertEquals("home.example.com", fired.url.host)
        assertEquals("/jellyfin/Users/u1/Items", fired.url.encodedPath)
        assertEquals("tok123", fired.header("X-Emby-Token"))
        assertEquals("tok123", fired.url.queryParameter("api_key"))
    }

    @Test
    fun `EmbyAuthInterceptor synthesizes 401 when no session`() {
        val ic = EmbyAuthInterceptor({ null }, { null })
        val chain = FakeChain(Request.Builder().url("http://127.0.0.1/Users/u1/Items").build())
        val resp = ic.intercept(chain)
        assertEquals(401, resp.code)
        assertEquals(null, chain.fired)
    }

    @Test
    fun `PlexAuthInterceptor preserves reverse-proxy path and blocks spoofed plex tv suffix`() {
        val cfg = PlexConfig(
            baseUrl = "https://media.example.com/plex",
            token = "ptok",
            username = "carol",
            musicSectionKey = "1",
            clientIdentifier = "cid",
        )
        val ic = PlexAuthInterceptor { cfg }

        // Real plex.tv passes through
        val realPlexTv = FakeChain(Request.Builder().url("https://plex.tv/users/sign_in.json").build())
        ic.intercept(realPlexTv)
        assertEquals("plex.tv", realPlexTv.fired!!.url.host)

        // Spoofed evilplex.tv must NOT bypass rewrite
        val spoofed = FakeChain(Request.Builder().url("http://evilplex.tv/library/sections").build())
        ic.intercept(spoofed)
        assertEquals("media.example.com", spoofed.fired!!.url.host)
        assertEquals("/plex/library/sections", spoofed.fired!!.url.encodedPath)
        assertEquals("ptok", spoofed.fired!!.header("X-Plex-Token"))
    }

    private class FakeChain(private val req: Request) : Interceptor.Chain {
        var fired: Request? = null
        override fun request(): Request = req
        override fun proceed(request: Request): Response {
            fired = request
            return Response.Builder()
                .request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").build()
        }
        override fun connection() = null
        override fun call() = throw UnsupportedOperationException()
        override fun connectTimeoutMillis() = 0
        override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
        override fun readTimeoutMillis() = 0
        override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
        override fun writeTimeoutMillis() = 0
        override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
    }
}
