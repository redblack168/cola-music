package com.colamusic.core.network.bridge

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeModelsAndConfigTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        coerceInputValues = true
    }

    @Test
    fun bridgeConfigRequiresEnabledValidSchemeAndNonBlankKey() {
        assertFalse(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "k", enabled = false).isConfigured)
        assertFalse(BridgeConfig(baseUrl = "ftp://192.168.1.10:8765", apiKey = "k", enabled = true).isConfigured)
        assertFalse(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "  ", enabled = true).isConfigured)
        assertTrue(BridgeConfig(baseUrl = "http://192.168.1.10:8765", apiKey = "secret", enabled = true).isConfigured)
        assertTrue(BridgeConfig(baseUrl = "https://nas.example.com", apiKey = "secret", enabled = true).isConfigured)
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

        val jobPayload = """
            {
              "job_id": "abc123",
              "site_id": "dic",
              "site_name": "DIC Music",
              "torrent_id": "12345",
              "title": "周杰伦 - 叶惠美",
              "query": "晴天",
              "used_coupon": true,
              "coupon_note": "已使用 1 张 DIC 优惠券",
              "status": "ready",
              "progress": 1.0,
              "download_speed_bps": 0,
              "navidrome_song_id": "song-99",
              "navidrome_album_id": "alb-88"
            }
        """.trimIndent()
        val job = json.decodeFromString<PtDownloadJob>(jobPayload)
        assertFalse(job.isActive)
        assertTrue(job.isPlayable)
        assertEquals("song-99", job.navidromeSongId)
        assertEquals("alb-88", job.navidromeAlbumId)
    }
}
