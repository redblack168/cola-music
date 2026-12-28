package com.colamusic.core.network.bridge

import com.colamusic.core.common.Outcome
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class BridgeModelsAndConfigTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun bridgeConfigRequiresEnabledValidSchemeAndNonBlankKey() {
        assertFalse(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "k", enabled = false).isConfigured)
        assertFalse(BridgeConfig(baseUrl = "ftp://192.168.1.10:8765", apiKey = "k", enabled = true).isConfigured)
        assertFalse(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "  ", enabled = true).isConfigured)
        assertTrue(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "secret", enabled = true).isConfigured)
        assertTrue(BridgeConfig(baseUrl = "https://nas.example.com", apiKey = "secret", enabled = true).isConfigured)
        // Auto PT sharing defaults to off
        assertFalse(BridgeConfig().autoSearchPtWhenMissing)
    }

    @Test
    fun decodesColaBridgeSearchAndJobPayloads() {
        val searchPayload = """
            {
              "query": "晴天",
              "resolved_albums": ["周杰伦 - 叶惠美"],
              "recommended": {
                "site_id": "dic",
                "site_name": "DIC Music",
                "torrent_id": "12345",
                "title": "周杰伦 - 叶惠美",
                "format": "FLAC",
                "encoding": "24bit Lossless",
                "quality_badge": "Hi-Res 24/96k FLAC",
                "quality_tier": "hi_res",
                "is_split_tracks": true,
                "quality_score": 1120,
                "size_bytes": 524288000,
                "seeders": 32,
                "leechers": 2,
                "is_freeleech": false,
                "will_use_coupon": true,
                "coupon_note": "使用 DIC 优惠券 (余 18)",
                "is_recommended": true
              },
              "results": [],
              "site_errors": {}
            }
        """.trimIndent()

        val parsed = json.decodeFromString<PtSearchResponse>(searchPayload)
        assertEquals("晴天", parsed.query)
        assertEquals(listOf("周杰伦 - 叶惠美"), parsed.resolvedAlbums)
        val rec = parsed.recommended!!
        assertEquals("dic", rec.siteId)
        assertEquals("dic:12345", rec.uniqueKey)
        assertTrue(rec.willUseCoupon)
        assertTrue(rec.isRecommended)
        assertEquals(true, rec.isSplitTracks)
    }

    @Test
    fun pairingParserAcceptsValidJsonAndExtractsHostOnly() {
        val raw = """{"baseUrl":"http://nas.local:8765/","apiKey":"example-pairing-token"}""".toByteArray()
        val parsed = BridgePairingParser.parse(raw, json) as Outcome.Success
        assertEquals("http://nas.local:8765", parsed.value.baseUrl)
        assertEquals("example-pairing-token", parsed.value.apiKey)
        assertEquals("nas.local:8765", parsed.value.displayHost)

        val httpsDefault = """{"baseUrl":"https://bridge.example.org","apiKey":"abc"}""".toByteArray()
        val parsedHttps = BridgePairingParser.parse(httpsDefault, json) as Outcome.Success
        assertEquals("bridge.example.org", parsedHttps.value.displayHost)
    }

    @Test
    fun pairingParserRejectsOversizedCredentialsInvalidUrlsAndBadKeysWithoutEchoingKey() {
        val huge = ByteArray(BridgePairingParser.MAX_BYTES + 1) { 'a'.code.toByte() }
        assertNull(BridgePairingParser.readBoundedBytes(ByteArrayInputStream(huge)))
        assertTrue(BridgePairingParser.parse(huge, json) is Outcome.Failure)

        val withCreds = """{"baseUrl":"http://user:pass@nas.local:8765","apiKey":"secret-val"}""".toByteArray()
        val credErr = BridgePairingParser.parse(withCreds, json) as Outcome.Failure
        assertFalse((credErr.message ?: "").contains("secret-val"))

        val badScheme = """{"baseUrl":"ftp://nas.local:8765","apiKey":"secret-val"}""".toByteArray()
        assertTrue(BridgePairingParser.parse(badScheme, json) is Outcome.Failure)

        val withQuery = """{"baseUrl":"http://nas.local:8765?x=1","apiKey":"secret-val"}""".toByteArray()
        assertTrue(BridgePairingParser.parse(withQuery, json) is Outcome.Failure)

        val blankKey = """{"baseUrl":"http://nas.local:8765","apiKey":"   "}""".toByteArray()
        assertTrue(BridgePairingParser.parse(blankKey, json) is Outcome.Failure)

        val ctrlKey = """{"baseUrl":"http://nas.local:8765","apiKey":"bad\nkey"}""".toByteArray()
        val ctrlErr = BridgePairingParser.parse(ctrlKey, json) as Outcome.Failure
        assertFalse((ctrlErr.message ?: "").contains("bad"))
    }

    @Test
    fun bridgeClientRejectsCrossHostRedirectsAndNeverForwardsKey() = runTest {
        val contactedHosts = mutableListOf<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                contactedHosts += req.url.host
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://evil.example.org/steal")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        val cfg = BridgeConfig(baseUrl = "http://nas.local:8765", apiKey = "super-secret-key", enabled = true)
        every { store.current() } returns cfg

        val client = BridgeClient(mockHttp, json, store)
        val res = client.status()
        assertTrue(res is Outcome.Failure)
        val fail = res as Outcome.Failure
        assertFalse((fail.message ?: "").contains("super-secret-key"))
        assertEquals(listOf("nas.local"), contactedHosts)
    }

    @Test
    fun bridgeClientAllowsSameHostRedirect() = runTest {
        var calls = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                calls += 1
                if (calls == 1) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "/api/v1/status")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"ok":true,"version":"1.0.0"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig(baseUrl = "http://nas.local:8765", apiKey = "k", enabled = true)

        val client = BridgeClient(mockHttp, json, store)
        val res = client.status()
        assertTrue(res is Outcome.Success)
        assertEquals(2, calls)
    }

    @Test
    fun bridgeClientHandlesCatalogOnlyStatusAndHttp503MissingSiteKeysDetail() = runTest {
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.url.encodedPath.endsWith("/api/v1/status")) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """
                            {
                              "ok": true,
                              "version": "catalog-only-1.0",
                              "qbittorrent_ok": false,
                              "navidrome_ok": false,
                              "sites": [
                                {"id": "dic", "name": "DIC Music", "enabled": true, "ok": false, "message": "API key missing"}
                              ]
                            }
                            """.trimIndent().toResponseBody("application/json".toMediaType())
                        )
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(503)
                        .message("Service Unavailable")
                        .body(
                            """{"detail":"Missing site keys for PT metadata search"}"""
                                .toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig(
            baseUrl = "http://nas.local:8765",
            apiKey = "never-log-this-key",
            enabled = true,
        )

        val client = BridgeClient(mockHttp, json, store)

        val statusRes = client.status() as Outcome.Success
        assertTrue(statusRes.value.ok)
        assertEquals("catalog-only-1.0", statusRes.value.version)
        assertFalse(statusRes.value.qbittorrentOk)
        assertFalse(statusRes.value.navidromeOk)
        assertEquals(1, statusRes.value.sites.size)
        assertFalse(statusRes.value.sites[0].ok)

        val searchRes = client.search("晴天") as Outcome.Failure
        assertEquals("Missing site keys for PT metadata search", searchRes.message)
        assertFalse((searchRes.message ?: "").contains("never-log-this-key"))
    }
}
