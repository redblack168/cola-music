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

    @Test
    fun statusDefaultsCapabilitiesFalseOnOlderBridgeAndParsesWhenPresent() {
        val older = json.decodeFromString<BridgeStatusResponse>(
            """{"ok":true,"version":"catalog-only-1.0","qbittorrent_ok":false,"navidrome_ok":false,"sites":[]}""",
        )
        assertFalse(older.manualImport)
        assertFalse(older.selectedDownload)
        assertNull(older.resolvedMusicDestination)

        val newer = json.decodeFromString<BridgeStatusResponse>(
            """
            {
              "ok": true,
              "version": "cola-bridge-2.0",
              "manual_import": true,
              "selected_download": true,
              "music_destination": "Server Music Library",
              "sites": []
            }
            """.trimIndent(),
        )
        assertTrue(newer.manualImport)
        assertTrue(newer.selectedDownload)
        assertEquals("Server Music Library", newer.resolvedMusicDestination)
    }

    @Test
    fun selectDownloadSendsConfirmHeaderJsonBodyAndAccepts200And202AndRejectsWriteRedirects() = runTest {
        var capturedMethod: String? = null
        var capturedPath: String? = null
        var capturedConfirm: String? = null
        var capturedKey: String? = null
        var capturedBody: String? = null
        var statusCodeToReturn = 202
        var redirectLocation: String? = null

        val loggedLines = mutableListOf<String>()
        val loggingInterceptor = okhttp3.logging.HttpLoggingInterceptor { line -> loggedLines += line }.apply {
            level = okhttp3.logging.HttpLoggingInterceptor.Level.BODY
        }

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(loggingInterceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                capturedMethod = req.method
                capturedPath = req.url.encodedPath
                capturedConfirm = req.header("X-Cola-Confirm")
                capturedKey = req.header("X-Bridge-Key")
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()
                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(statusCodeToReturn)
                    .message("Mock")
                if (redirectLocation != null) {
                    builder.header("Location", redirectLocation!!)
                        .body("".toResponseBody("text/plain".toMediaType()))
                } else {
                    builder.body(
                        """{"id":"job-1","state":"queued","name":"Album FLAC","progress":0.0,"tracks":[]}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                }
                builder.build()
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig(
            baseUrl = "https://bridge.example.local:8765",
            apiKey = "top-secret-bridge-key",
            enabled = true,
        )
        val client = BridgeClient(mockHttp, json, store)

        // Blank selection_id fails locally with zero network calls
        assertTrue(client.selectDownload("   ") is Outcome.Failure)
        assertNull(capturedPath)

        // HTTP 202 Accepted
        val res202 = client.selectDownload("sel-opaque-42") as Outcome.Success
        assertEquals("POST", capturedMethod)
        assertEquals("/api/v1/cola/select", capturedPath)
        assertEquals("1", capturedConfirm)
        assertEquals("top-secret-bridge-key", capturedKey)
        assertEquals("""{"selection_id":"sel-opaque-42"}""", capturedBody)
        assertEquals("job-1", res202.value.id)
        assertEquals("queued", res202.value.state)
        // HttpLoggingInterceptor was stripped -> zero lines logged
        assertTrue(loggedLines.isEmpty())

        // HTTP 200 OK
        statusCodeToReturn = 200
        val res200 = client.selectDownload("sel-opaque-43") as Outcome.Success
        assertEquals("job-1", res200.value.id)

        // Even same-host 302 redirect on POST must be rejected
        statusCodeToReturn = 302
        redirectLocation = "/api/v1/cola/select"
        val redirFail = client.selectDownload("sel-opaque-44") as Outcome.Failure
        assertFalse((redirFail.message ?: "").contains("top-secret-bridge-key"))
    }

    @Test
    fun importTorrentSendsRawBittorrentBytesConfirmHeaderEnforces4MiBCapAndRejectsRedirects() = runTest {
        var capturedContentType: String? = null
        var capturedConfirm: String? = null
        var capturedBytes: ByteArray? = null
        var callCount = 0
        var returnCode = 202

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callCount += 1
                val req = chain.request()
                capturedContentType = req.body?.contentType()?.toString()
                capturedConfirm = req.header("X-Cola-Confirm")
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedBytes = buf.readByteArray()
                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(returnCode)
                    .message("Mock")
                if (returnCode == 307) {
                    builder.header("Location", "/api/v1/cola/import")
                        .body("".toResponseBody("text/plain".toMediaType()))
                } else if (returnCode == 400) {
                    builder.body("""{"detail":"Invalid torrent metadata"}""".toResponseBody("application/json".toMediaType()))
                } else {
                    builder.body(
                        """{"id":"imp-9","state":"queued","name":"Imported.torrent","progress":0.0,"tracks":[]}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                }
                builder.build()
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig(
            baseUrl = "https://bridge.example.local:8765",
            apiKey = "secret-key",
            enabled = true,
        )
        val client = BridgeClient(mockHttp, json, store)

        // > 4 MiB rejected locally with zero network calls
        val oversized = ByteArray(TorrentFileReader.MAX_TORRENT_BYTES + 1) { 'a'.code.toByte() }
        assertTrue(client.importTorrent(oversized) is Outcome.Failure)
        assertEquals(0, callCount)

        // Valid bencode torrent bytes
        val sampleTorrent = "d8:announce15:https://t.local4:infod4:name4:testee".toByteArray()
        val ok = client.importTorrent(sampleTorrent) as Outcome.Success
        assertEquals(1, callCount)
        assertEquals("application/x-bittorrent", capturedContentType)
        assertEquals("1", capturedConfirm)
        assertTrue(sampleTorrent.contentEquals(capturedBytes))
        assertEquals("imp-9", ok.value.id)

        // Error detail surfaced cleanly
        returnCode = 400
        val err = client.importTorrent(sampleTorrent) as Outcome.Failure
        assertTrue((err.message ?: "").contains("Invalid torrent metadata"))

        // Write redirect rejected
        returnCode = 307
        assertTrue(client.importTorrent(sampleTorrent) is Outcome.Failure)
    }

    @Test
    fun listColaJobsParsesAllStatesProgressDetailAndTracks() = runTest {
        val jobsJson = """
            [
              {"id":"j1","state":"queued","name":"A","progress":0.0,"tracks":[]},
              {"id":"j2","state":"downloading","name":"B","progress":0.42,"tracks":[]},
              {"id":"j3","state":"indexing","name":"C","progress":0.95,"tracks":[]},
              {
                "id":"j4",
                "state":"ready",
                "name":"D",
                "progress":1.0,
                "tracks":[{"id":"nd-song-99","title":"青花瓷","artist":"周杰伦"}]
              },
              {"id":"j5","state":"error","name":"E","progress":0.1,"detail":"Disk full","tracks":[]}
            ]
        """.trimIndent()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jobsJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig("https://bridge.example.local:8765", "k", enabled = true)
        val client = BridgeClient(mockHttp, json, store)

        val jobs = (client.listColaJobs() as Outcome.Success).value
        assertEquals(5, jobs.size)
        assertTrue(jobs[0].isActive)
        assertTrue(jobs[1].isActive)
        assertEquals(0.42f, jobs[1].progress, 0.001f)
        assertTrue(jobs[2].isActive)
        assertTrue(jobs[3].isReady)
        assertFalse(jobs[3].isActive)
        assertEquals("nd-song-99", jobs[3].tracks.single().id)
        assertEquals("青花瓷", jobs[3].tracks.single().title)
        assertTrue(jobs[4].isError)
        assertEquals("Disk full", jobs[4].detail)
    }

    @Test
    fun torrentFileReaderValidatesBencodeAndEnforces4MiBLimit() {
        val valid = "d4:infod4:name4:testee".toByteArray()
        val ok = TorrentFileReader.readBounded(ByteArrayInputStream(valid)) as Outcome.Success
        assertTrue(valid.contentEquals(ok.value))

        assertTrue(TorrentFileReader.readBounded(ByteArrayInputStream(ByteArray(0))) is Outcome.Failure)
        assertTrue(TorrentFileReader.readBounded(ByteArrayInputStream("not-a-torrent".toByteArray())) is Outcome.Failure)

        val tooBig = ByteArray(TorrentFileReader.MAX_TORRENT_BYTES + 10).apply {
            this[0] = 'd'.code.toByte()
            this[lastIndex] = 'e'.code.toByte()
        }
        val limitFail = TorrentFileReader.readBounded(ByteArrayInputStream(tooBig)) as Outcome.Failure
        assertTrue((limitFail.message ?: "").contains("4 MiB"))
    }

    @Test
    fun parsesFourSitesIncludingDicDisabledPhoneBackupAndDicNasEnabledNormalStatus() {
        val statusJson = """
            {
              "ok": true,
              "version": "cola-bridge-2.1",
              "manual_import": true,
              "selected_download": true,
              "sites": [
                {"id": "mteam", "name": "M-Team", "enabled": true, "ok": true, "message": "ok"},
                {"id": "1ptba", "name": "1PTBA", "enabled": true, "ok": true, "message": "ok"},
                {"id": "52pt", "name": "52PT", "enabled": true, "ok": true, "message": "ok"},
                {"id": "dic", "name": "DIC Music", "enabled": false, "ok": false, "message": ""}
              ]
            }
        """.trimIndent()
        val parsed = json.decodeFromString<BridgeStatusResponse>(statusJson)
        assertEquals(4, parsed.sites.size)
        assertFalse(parsed.sites[0].isPhoneOnly)
        assertFalse(parsed.sites[1].isPhoneOnly)
        assertFalse(parsed.sites[2].isPhoneOnly)
        // id=="dic" && enabled==false -> friendly phone-only backup (no red error)
        assertTrue(parsed.sites[3].isPhoneOnly)

        // When NAS later enables its own authorized DIC session (enabled==true), normal ok/message applies
        val nasDicEnabledOk = BridgeSiteStatus(id = "dic", name = "DIC Music", enabled = true, ok = true, message = "已连接")
        assertFalse(nasDicEnabledOk.isPhoneOnly)
        val nasDicEnabledExpired = BridgeSiteStatus(id = "dic", name = "DIC Music", enabled = true, ok = false, message = "会话已过期")
        assertFalse(nasDicEnabledExpired.isPhoneOnly)

        // Concise non-duplicative Bridge error formatting
        assertEquals("Selection expired", BridgeClient.formatBridgeError(410, "Selection expired"))
        assertEquals("认证失败：invalid key", BridgeClient.formatBridgeError(401, "invalid key"))
        assertEquals("认证失败：已过期", BridgeClient.formatBridgeError(401, "认证失败：已过期"))
        assertTrue(BridgeClient.formatBridgeError(410, null).contains("过期"))
    }

    @Test
    fun torrentIntentValidatorEnforcesStrictMimeContentSchemeReadGrantAndBlocksPrivateSources() {
        // Strict MIME matching only application/x-bittorrent
        assertTrue(TorrentIntentValidator.isSupportedMimeType("application/x-bittorrent"))
        assertTrue(TorrentIntentValidator.isSupportedMimeType("APPLICATION/X-BITTORRENT; charset=utf-8"))
        assertFalse(TorrentIntentValidator.isSupportedMimeType("*/*"))
        assertFalse(TorrentIntentValidator.isSupportedMimeType("application/octet-stream"))
        assertFalse(TorrentIntentValidator.isSupportedMimeType("text/plain"))
        assertFalse(TorrentIntentValidator.isSupportedMimeType(null))

        // Valid external content:// document with temporary read grant
        assertNull(
            TorrentIntentValidator.validateUriParts(
                scheme = "content",
                authority = "com.android.providers.downloads.documents",
                path = "/document/123",
                ownPackageName = "com.colamusic.debug",
                hasReadGrant = true,
            ),
        )

        // Rejects non-content schemes (file://, https://)
        assertTrue(
            TorrentIntentValidator.validateUriParts("file", "", "/sdcard/a.torrent", "com.colamusic.debug", true) != null,
        )
        assertTrue(
            TorrentIntentValidator.validateUriParts("https", "dicmusic.com", "/dl.torrent", "com.colamusic.debug", true) != null,
        )

        // Rejects own/self authorities & sensitive system providers
        assertTrue(
            TorrentIntentValidator.validateUriParts("content", "com.colamusic.debug.fileprovider", "/a", "com.colamusic.debug", true) != null,
        )
        assertTrue(
            TorrentIntentValidator.validateUriParts("content", "com.colamusic.fileprovider", "/a", "com.colamusic.debug", true) != null,
        )
        assertTrue(
            TorrentIntentValidator.validateUriParts("content", "com.android.contacts", "/raw", "com.colamusic.debug", true) != null,
        )

        // Rejects path traversal and missing temporary read grant
        assertTrue(
            TorrentIntentValidator.validateUriParts("content", "com.android.providers.downloads.documents", "/../secret", "com.colamusic.debug", true) != null,
        )
        assertTrue(
            TorrentIntentValidator.validateUriParts("content", "com.android.providers.downloads.documents", "/document/123", "com.colamusic.debug", false) != null,
        )

        // Single-consumer inbox prevents replay after consume
        val inbox = TorrentHandoffInbox()
        val f = StagedTorrentFile("a.torrent", 10L, "d4:name1:ae".toByteArray())
        assertFalse(f.toString().contains("d4:name"))
        inbox.publish(listOf(f), emptyList())
        val first = inbox.pending.value!!
        assertEquals(1, first.files.size)
        inbox.consume(first.id)
        assertNull(inbox.pending.value)
    }

    @Test
    fun ptSearchResponseParsesSiteResultsFallsBackToGroupByAndMatchesSiteErrorsByIdOrDisplayName() {
        val withSiteResults = json.decodeFromString<PtSearchResponse>(
            """
            {
              "query": "夜曲",
              "results": [
                {"site_id":"mteam","site_name":"M-Team","torrent_id":"m1","title":"夜曲 24bit","selection_id":"sel-m1"},
                {"site_id":"dic","site_name":"DIC Music","torrent_id":"d1","title":"夜曲 FLAC","selection_id":"sel-d1","will_use_coupon":true,"is_freeleech":false,"coupon_note":"可使用令牌"}
              ],
              "site_results": {
                "mteam": [
                  {"site_id":"mteam","site_name":"M-Team","torrent_id":"m1","title":"夜曲 24bit","selection_id":"sel-m1"}
                ],
                "dic": [
                  {"site_id":"dic","site_name":"DIC Music","torrent_id":"d1","title":"夜曲 FLAC","selection_id":"sel-d1","will_use_coupon":true}
                ],
                "1ptba": [
                  {"site_id":"1ptba","site_name":"1PTBA","torrent_id":"p1","title":"夜曲 1PTBA","selection_id":"sel-p1"}
                ],
                "52pt": []
              },
              "site_errors": {
                "52PT": "站点暂时超时",
                "dic": "令牌余量未知"
              }
            }
            """.trimIndent(),
        )
        val resolved = withSiteResults.resolvedSiteResults()
        assertEquals(listOf("sel-m1"), resolved["mteam"]?.map { it.selectionId })
        assertEquals(listOf("sel-d1"), resolved["dic"]?.map { it.selectionId })
        assertEquals(listOf("sel-p1"), resolved["1ptba"]?.map { it.selectionId })
        assertEquals(emptyList<PtTorrentCandidate>(), resolved["52pt"])
        assertEquals("站点暂时超时", withSiteResults.siteErrorFor("52pt", "52PT"))
        assertEquals("令牌余量未知", withSiteResults.siteErrorFor("dic", "DIC Music"))
        assertNull(withSiteResults.siteErrorFor("mteam", "M-Team"))

        // Older server without site_results falls back to results.groupBy(siteId)
        val legacy = json.decodeFromString<PtSearchResponse>(
            """
            {
              "query": "晴天",
              "results": [
                {"site_id":"MTeam","site_name":"M-Team","torrent_id":"m2","title":"晴天 FLAC","selection_id":"sel-m2"},
                {"site_id":"1ptba","site_name":"1PTBA","torrent_id":"p2","title":"晴天 CD","selection_id":"sel-p2"}
              ]
            }
            """.trimIndent(),
        )
        assertTrue(legacy.siteResults.isEmpty())
        val fallback = legacy.resolvedSiteResults()
        assertEquals(listOf("sel-m2"), fallback["mteam"]?.map { it.selectionId })
        assertEquals(listOf("sel-p2"), fallback["1ptba"]?.map { it.selectionId })
        assertNull(fallback["52pt"])
    }

    @Test
    fun selectDownloadWithCouponSendsExactUseCouponTrueBodyAndNeverRetriesOrFallsBackOnError() = runTest {
        val capturedBodies = mutableListOf<String>()
        val capturedConfirmHeaders = mutableListOf<String?>()
        var returnCode = 202
        var returnBody = """{"id":"job-dic-1","state":"queued","name":"DIC Album","progress":0.0,"tracks":[]}"""
        var redirectLocation: String? = null

        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedConfirmHeaders += req.header("X-Cola-Confirm")
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedBodies += buf.readUtf8()
                val builder = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(returnCode)
                    .message("Mock")
                if (redirectLocation != null) {
                    builder.header("Location", redirectLocation!!)
                        .body("".toResponseBody("text/plain".toMediaType()))
                } else {
                    builder.body(returnBody.toResponseBody("application/json".toMediaType()))
                }
                builder.build()
            }
            .build()

        val store = mockk<BridgeConfigStore>()
        every { store.current() } returns BridgeConfig(
            baseUrl = "https://bridge.example.local:8765",
            apiKey = "secret-dic-key",
            enabled = true,
        )
        val client = BridgeClient(mockHttp, json, store)

        // Normal selectDownload preserves exact legacy body without use_coupon
        val normalRes = client.selectDownload("sel-normal-1") as Outcome.Success
        assertEquals("job-dic-1", normalRes.value.id)
        assertEquals("""{"selection_id":"sel-normal-1"}""", capturedBodies.last())
        assertEquals("1", capturedConfirmHeaders.last())

        // Dedicated selectDownloadWithCoupon sends exact {"selection_id":"...","use_coupon":true}
        val couponRes = client.selectDownloadWithCoupon("sel-dic-99") as Outcome.Success
        assertEquals("job-dic-1", couponRes.value.id)
        assertEquals("""{"selection_id":"sel-dic-99","use_coupon":true}""", capturedBodies.last())
        assertEquals("1", capturedConfirmHeaders.last())

        // Server rejects stale/unavailable token -> surfaces detail, ZERO retries, ZERO silent regular fallback
        val countBeforeError = capturedBodies.size
        returnCode = 409
        returnBody = """{"detail":"DIC 免费令牌已耗尽或已失效"}"""
        val errRes = client.selectDownloadWithCoupon("sel-dic-stale") as Outcome.Failure
        assertEquals(countBeforeError + 1, capturedBodies.size)
        assertEquals("""{"selection_id":"sel-dic-stale","use_coupon":true}""", capturedBodies.last())
        assertEquals("DIC 免费令牌已耗尽或已失效", errRes.message)
        assertFalse((errRes.message ?: "").contains("secret-dic-key"))

        // Redirects on coupon POST are rejected
        returnCode = 302
        redirectLocation = "/api/v1/cola/select"
        val redirRes = client.selectDownloadWithCoupon("sel-dic-redir") as Outcome.Failure
        assertFalse((redirRes.message ?: "").contains("secret-dic-key"))
    }

    @Test
    fun networkFailureAndHttpErrorFormattingAndCompletedJobStatesAreNormalized() {
        assertTrue(BridgeClient.formatNetworkFailure(java.net.SocketTimeoutException("timed out"), null).contains("超时"))
        assertTrue(BridgeClient.formatNetworkFailure(java.net.UnknownHostException("nas.local"), null).contains("解析"))
        assertTrue(BridgeClient.formatNetworkFailure(java.net.ConnectException("refused"), null).contains("连接"))
        assertTrue(BridgeClient.formatNetworkFailure(javax.net.ssl.SSLException("cert"), null).contains("HTTPS"))

        assertTrue(BridgeClient.formatBridgeError(408, null).contains("超时"))
        assertTrue(BridgeClient.formatBridgeError(409, null).contains("409"))
        assertTrue(BridgeClient.formatBridgeError(410, null).contains("过期"))
        assertTrue(BridgeClient.formatBridgeError(429, null).contains("频繁"))
        assertTrue(BridgeClient.formatBridgeError(502, null).contains("异常"))

        for (s in listOf("ready", "completed", "done", "finished", "seeding", "imported", "success", "succeeded", "READY")) {
            val job = ColaJob(id = "j-$s", state = s, name = "Album")
            assertTrue("Expected $s to be ready", job.isReady)
            assertFalse("Expected $s not to be active", job.isActive)
        }
        assertTrue(ColaJob(id = "j-err", state = "failed", name = "Err").isError)
    }

    @Test
    fun ptSearchResponseNormalizesExtraSiteKeysMergesDuplicatesSkipsBlankAndMatchesErrors() {
        val payload = """
            {
              "query": "富士山下",
              "results": [
                {"site_id":"  LunaCD ","site_name":"LunaCD","torrent_id":"l1","title":"富士山下 FLAC","selection_id":"sel-l1"}
              ],
              "site_results": {
                "  ": [],
                "\t\n": [],
                "LunaCD": [
                  {"site_id":"lunacd","site_name":"LunaCD","torrent_id":"l1","title":"富士山下 FLAC","selection_id":"sel-l1"}
                ],
                " lunacd ": [
                  {"site_id":"lunacd","site_name":"LunaCD","torrent_id":"l2","title":"富士山下 24bit","selection_id":"sel-l2"}
                ],
                "empty_extra": []
              },
              "site_errors": {
                " LunaCD ": "站点响应超时",
                " ": "ignored"
              }
            }
        """.trimIndent()
        val parsed = json.decodeFromString<PtSearchResponse>(payload)
        val resolved = parsed.resolvedSiteResults()
        assertEquals(setOf("lunacd", "empty_extra"), resolved.keys)
        assertEquals(listOf("sel-l1", "sel-l2"), resolved["lunacd"]?.map { it.selectionId })
        assertEquals(emptyList<PtTorrentCandidate>(), resolved["empty_extra"])
        assertEquals("站点响应超时", parsed.siteErrorFor("lunacd", "LunaCD"))

        // Older server without site_results drops blank site_id entries and groups valid extra site
        val legacy = PtSearchResponse(
            query = "富士山下",
            results = listOf(
                PtTorrentCandidate("   ", "", "bad", "Malformed"),
                PtTorrentCandidate(" LunaCD ", "LunaCD", "l3", "富士山下 CD", selectionId = "sel-l3"),
            ),
        )
        val legacyGrouped = legacy.resolvedSiteResults()
        assertEquals(setOf("lunacd"), legacyGrouped.keys)
        assertEquals(listOf("sel-l3"), legacyGrouped["lunacd"]?.map { it.selectionId })
    }

    @Test
    fun bridgeSiteStatusDecodesOptionalRecentOnlyFlag() {
        val status = json.decodeFromString<BridgeStatusResponse>(
            """
            {
              "ok": true,
              "version": "2.4",
              "sites": [
                {"id":"pthive","name":"PTHive","enabled":true,"ok":true,"recent_only":true},
                {"id":"lunacd","name":"LunaCD","enabled":true,"ok":true,"recent_only":false},
                {"id":"1ptba","name":"1PTBA","enabled":true,"ok":true}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(true, status.sites[0].recentOnly)
        assertEquals(false, status.sites[1].recentOnly)
        assertNull(status.sites[2].recentOnly)
    }
}
