package com.colamusic.feature.search

import android.content.Context
import com.colamusic.core.common.LibrarySyncTrigger
import com.colamusic.core.common.Outcome
import com.colamusic.core.database.dao.AlbumSearchDao
import com.colamusic.core.database.dao.CachedAlbumDao
import com.colamusic.core.database.entity.CachedAlbumEntity
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.model.LibraryScanStatus
import com.colamusic.core.model.SearchResult
import com.colamusic.core.model.Song
import com.colamusic.core.network.MusicServerRepository
import com.colamusic.core.network.bridge.BridgeClient
import com.colamusic.core.network.bridge.BridgeConfig
import com.colamusic.core.network.bridge.BridgeConfigStore
import com.colamusic.core.network.bridge.BridgeSiteStatus
import com.colamusic.core.network.bridge.BridgeStatusResponse
import com.colamusic.core.network.bridge.ColaJob
import com.colamusic.core.network.bridge.ColaTrackRef
import com.colamusic.core.network.bridge.PtSearchResponse
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.network.bridge.StagedTorrentFile
import com.colamusic.core.network.bridge.TorrentFileReader
import com.colamusic.core.network.bridge.TorrentHandoffInbox
import java.io.ByteArrayInputStream
import com.colamusic.core.player.PlayerController
import com.colamusic.core.player.StreamPolicy
import io.mockk.Called
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelLocalFirstTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var appContext: Context
    private lateinit var repo: MusicServerRepository
    private lateinit var ftsDao: AlbumSearchDao
    private lateinit var cachedAlbumDao: CachedAlbumDao
    private lateinit var syncTrigger: LibrarySyncTrigger
    private lateinit var history: SearchHistoryStore
    private lateinit var controller: PlayerController
    private lateinit var streamPolicy: StreamPolicy
    private lateinit var bridgeClient: BridgeClient
    private lateinit var bridgeConfigStore: BridgeConfigStore
    private lateinit var torrentHandoffInbox: TorrentHandoffInbox

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        appContext = mockk(relaxed = true)
        repo = mockk(relaxed = true)
        ftsDao = mockk(relaxed = true)
        cachedAlbumDao = mockk(relaxed = true)
        syncTrigger = mockk(relaxed = true)
        history = mockk(relaxed = true)
        controller = mockk(relaxed = true)
        streamPolicy = mockk(relaxed = true)
        bridgeClient = mockk(relaxed = true)
        bridgeConfigStore = mockk(relaxed = true)
        torrentHandoffInbox = TorrentHandoffInbox()

        every { repo.selectedMusicFolderId } returns MutableStateFlow(null)
        every { history.recent } returns MutableStateFlow(emptyList())
        every { history.rememberHistory } returns MutableStateFlow(true)
        every { history.currentEpoch() } returns 0L
        every { controller.currentSong } returns MutableStateFlow(null)
        every { bridgeConfigStore.config } returns MutableStateFlow(BridgeConfig(enabled = false))
        every { bridgeConfigStore.current() } returns BridgeConfig(enabled = false)
        coEvery { ftsDao.searchMatch(any(), any()) } returns emptyList()
        coEvery { cachedAlbumDao.searchNormalized(any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm() = SearchViewModel(
        appContext = appContext,
        repo = repo,
        normalizer = TextNormalizer(),
        ftsDao = ftsDao,
        cachedAlbumDao = cachedAlbumDao,
        syncTrigger = syncTrigger,
        history = history,
        controller = controller,
        streamPolicy = streamPolicy,
        bridgeClient = bridgeClient,
        bridgeConfigStore = bridgeConfigStore,
        torrentHandoffInbox = torrentHandoffInbox,
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
    )

    private fun cachedAlbum(id: String, name: String, artist: String) = CachedAlbumEntity(
        id = id,
        name = name,
        nameNormalized = name.lowercase(),
        artist = artist,
        artistId = "art-1",
        artistNormalized = artist.lowercase(),
        year = 2003,
        coverArt = null,
        songCount = 10,
        duration = 2400,
        starred = false,
        updatedAtMs = 1L,
    )

    @Test
    fun slowBackendShowsLocalCachedAlbumsImmediatelyBeforeRemoteCompletes() = runTest(testDispatcher) {
        val localHit = cachedAlbum("alb-local", "叶惠美", "周杰伦")
        val remoteSong = Song(
            id = "s-flac",
            title = "晴天",
            album = "叶惠美",
            albumId = "alb-local",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 269,
            bitRate = 2800,
            sampleRate = 96_000,
            bitDepth = 24,
            suffix = "flac",
        )
        coEvery { ftsDao.searchMatch("叶惠美*", any()) } returns listOf(localHit)
        coEvery { repo.search("叶惠美") } coAnswers {
            delay(3_000L) // Simulate slow remote Navidrome response
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(remoteSong)))
        }

        val vm = createVm()
        vm.updateQuery("叶惠美")

        // Local cache resolves after brief 60ms local debounce, WELL BEFORE the 250ms remote debounce.
        advanceTimeBy(SearchViewModel.LOCAL_DEBOUNCE_MS)
        runCurrent()
        assertFalse(vm.state.value.localBusy)
        assertTrue(vm.state.value.remoteBusy)
        assertFalse(vm.state.value.isConfirmedEmpty)
        assertEquals(listOf("alb-local"), vm.state.value.result.albums.map { it.id })
        assertTrue(vm.state.value.rankedSongs.isEmpty())
        // Exact CJK FTS hit still allows single escaped substring lookup (deduped by ID).
        coVerify(exactly = 1) { cachedAlbumDao.searchNormalized("叶惠美") }

        // Remote still pending at t=1000ms -> cached albums stay visible
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(vm.state.value.remoteBusy)
        assertEquals(listOf("alb-local"), vm.state.value.result.albums.map { it.id })

        // Remote completes -> Navidrome songs appear and local albums stay merged
        advanceUntilIdle()
        assertFalse(vm.state.value.remoteBusy)
        assertTrue(vm.state.value.searched)
        assertEquals(listOf("s-flac"), vm.state.value.rankedSongs.map { it.best.id })
        assertEquals(listOf("alb-local"), vm.state.value.result.albums.map { it.id })
        coVerify(exactly = 1) { repo.search("叶惠美") }
        verify { bridgeClient wasNot Called }
    }

    @Test
    fun staleSlowQueryCannotOverwriteNewerFastQuery() = runTest(testDispatcher) {
        val staleSong = Song(id = "stale-1", title = "旧结果", album = null, albumId = null, artist = "周杰伦", artistId = null, duration = 200, suffix = "mp3", bitRate = 320)
        val freshSong = Song(id = "fresh-1", title = "富士山下", album = null, albumId = null, artist = "陈奕迅", artistId = null, duration = 259, suffix = "flac", bitDepth = 16, sampleRate = 44_100)

        coEvery { repo.search("周杰伦") } coAnswers {
            delay(2_000L)
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(staleSong)))
        }
        coEvery { repo.search("陈奕迅") } coAnswers {
            delay(50L)
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(freshSong)))
        }

        val vm = createVm()
        // Query 1 starts and fires remote search after debounce
        vm.updateQuery("周杰伦")
        advanceTimeBy(300L)
        runCurrent()

        // While Query 1 is still in-flight, user switches to Query 2
        vm.updateQuery("陈奕迅")
        advanceUntilIdle()

        assertEquals("陈奕迅", vm.state.value.query)
        assertEquals(listOf("fresh-1"), vm.state.value.rankedSongs.map { it.best.id })
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun remoteDebounceTrimsRedundantSearchesAndBlankCancelsCleanly() = runTest(testDispatcher) {
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val vm = createVm()
        vm.updateQuery("周")
        advanceTimeBy(30L)
        vm.updateQuery("周杰")
        advanceTimeBy(30L)
        vm.updateQuery("周杰伦")
        advanceUntilIdle()

        // Both local (60ms) and remote (250ms) debounces trimmed rapid intermediate keystrokes.
        coVerify(exactly = 0) { ftsDao.searchMatch("周*", any()) }
        coVerify(exactly = 0) { ftsDao.searchMatch("周杰*", any()) }
        coVerify(exactly = 1) { ftsDao.searchMatch("周杰伦*", any()) }
        coVerify(exactly = 0) { repo.search("周") }
        coVerify(exactly = 0) { repo.search("周杰") }
        coVerify(exactly = 1) { repo.search("周杰伦") }

        // Clearing query cancels cleanly and resets state
        vm.updateQuery("")
        runCurrent()
        assertFalse(vm.state.value.busy)
        assertFalse(vm.state.value.searched)
        assertFalse(vm.state.value.isConfirmedEmpty)
        assertTrue(vm.state.value.rankedSongs.isEmpty())
    }

    @Test
    fun remoteFailureSurfacesErrorWhilePreservingLocalCachedAlbumsAndNeverLooksConfirmedEmpty() = runTest(testDispatcher) {
        coEvery { cachedAlbumDao.searchNormalized("范特西") } returns listOf(cachedAlbum("alb-ftx", "范特西", "周杰伦"))
        coEvery { repo.search("范特西") } returns Outcome.Failure(RuntimeException("timeout"), "网络超时")

        val vm = createVm()
        vm.updateQuery("范特西")
        advanceUntilIdle()

        assertEquals("网络超时", vm.state.value.searchError)
        assertEquals(listOf("alb-ftx"), vm.state.value.result.albums.map { it.id })
        assertFalse(vm.state.value.searched)
        assertFalse(vm.state.value.isConfirmedEmpty)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun neverAutoSharesQueriesWithPtEvenWhenBridgeConfiguredAndOnlyRunsOnExplicitClick() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig(
            baseUrl = "http://nas.local:8765",
            apiKey = "test-key",
            enabled = true,
            autoSearchPtWhenMissing = true, // Even if flag were true, SearchViewModel must never auto-share
        )
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { repo.search("未收录曲目") } returns Outcome.Success(SearchResult.Empty)
        coEvery { bridgeClient.search("未收录曲目") } returns Outcome.Success(
            PtSearchResponse(
                query = "未收录曲目",
                results = listOf(
                    PtTorrentCandidate(
                        siteId = "dic",
                        siteName = "DIC Music",
                        torrentId = "901",
                        title = "未收录专辑 FLAC",
                        qualityBadge = "FLAC 16/44.1k",
                    )
                ),
            )
        )

        val vm = createVm()
        vm.updateQuery("未收录曲目")
        advanceUntilIdle()

        // Library returned empty, yet PT was NEVER auto-queried!
        assertTrue(vm.state.value.searched)
        assertTrue(vm.state.value.isConfirmedEmpty)
        assertFalse(vm.state.value.ptPanelOpen)
        verify { bridgeClient wasNot Called }

        // User explicitly clicks PT 搜索 -> metadata search runs
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.ptPanelOpen)
        assertTrue(vm.state.value.ptSearched)
        assertEquals(1, vm.state.value.ptResults.size)
        coVerify(exactly = 1) { bridgeClient.search("未收录曲目") }
    }

    @Test
    fun explicitPtClickWhenUnconfiguredOpensStatusPanelWithZeroNetworkCalls() = runTest(testDispatcher) {
        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()

        vm.searchPt()
        runCurrent()
        assertTrue(vm.state.value.ptPanelOpen)
        assertFalse(vm.state.value.bridgeConfigured)
        assertNull(vm.state.value.ptError)
        verify { bridgeClient wasNot Called }
    }

    @Test
    fun largeLibraryRankingDeduplicatesOffMainAndPlaysHighestQuality() = runTest(testDispatcher) {
        val songs = buildList {
            add(Song("f1-mp3", "晴天", "叶惠美", "alb-1", "周杰伦", "art-1", duration = 269, bitRate = 320, suffix = "mp3"))
            add(Song("f2-flac", "晴天", "葉惠美", "alb-2", "周杰倫", "art-1", duration = 269, bitRate = 2800, sampleRate = 96_000, bitDepth = 24, suffix = "flac"))
            for (i in 1..198) {
                add(Song("s-$i", "歌曲 $i", "专辑 $i", "alb-$i", "歌手 $i", "art-$i", duration = 200, bitRate = 1000, suffix = "flac"))
            }
        }
        coEvery { repo.search("晴天") } returns Outcome.Success(SearchResult(emptyList(), emptyList(), songs))

        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()

        assertEquals(199, vm.state.value.rankedSongs.size)
        assertEquals("f2-flac", vm.state.value.rankedSongs[0].best.id)
        assertEquals("Hi-Res 24/96k", vm.state.value.rankedSongs[0].badge)

        vm.playGroup(0)
        verify { controller.playQueue(match { it.first().id == "f2-flac" && it.size == 199 }, 0) }
    }

    @Test
    fun scanAndRefreshTriggersNavidromeScanResyncsCacheAndFindsNewlyImportedChineseSong() = runTest(testDispatcher) {
        val importedSong = Song(
            id = "new-import-1",
            title = "青花瓷",
            album = "我很忙",
            albumId = "alb-new",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 239,
            bitRate = 1050,
            sampleRate = 44_100,
            bitDepth = 16,
            suffix = "flac",
        )

        coEvery { repo.search("青花瓷") } returnsMany listOf(
            Outcome.Success(SearchResult.Empty),
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(importedSong))),
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = false, count = 36_296, supported = true)
        )

        val vm = createVm()
        vm.updateQuery("青花瓷")
        advanceUntilIdle()
        assertTrue(vm.state.value.rankedSongs.isEmpty())

        vm.scanAndRefresh()
        advanceUntilIdle()

        coVerify(exactly = 1) { repo.triggerScan() }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = true) }
        assertEquals(listOf("new-import-1"), vm.state.value.rankedSongs.map { it.best.id })
        assertFalse(vm.state.value.scanning)
        assertNotNull(vm.state.value.actionBanner)
        verify { bridgeClient wasNot Called }
    }

    @Test
    fun cjkSearchWithExactAndManyPrefixFtsHitsStillFindsDistinctInfixAlbumAndDedupesById() = runTest(testDispatcher) {
        val exact = cachedAlbum("a-exact", "青色", "歌手甲")
        val prefix1 = cachedAlbum("a-pref1", "青色测试专辑", "歌手甲")
        val morePrefix = (2..6).map { i -> cachedAlbum("a-pref$i", "青色合集$i", "歌手乙") }
        val infix = cachedAlbum("a-infix", "专辑青色测试", "歌手丙")

        // FTS4 returns exact match + 6 prefix matches (7 total) — MUST still run single escaped LIKE for infix.
        coEvery { ftsDao.searchMatch("青色*", any()) } returns (listOf(exact, prefix1) + morePrefix)
        coEvery { cachedAlbumDao.searchNormalized("青色") } returns listOf(exact, prefix1, infix)
        coEvery { repo.search("青色") } returns Outcome.Success(SearchResult.Empty)

        val vm = createVm()
        vm.updateQuery("青色")
        advanceUntilIdle()

        val ids = vm.state.value.result.albums.map { it.id }
        // Prefix FTS hits preserved first, deduped by ID, and distinct infix album included.
        assertEquals(listOf("a-exact", "a-pref1", "a-pref2", "a-pref3", "a-pref4", "a-pref5", "a-pref6", "a-infix"), ids)
        coVerify(exactly = 1) { ftsDao.searchMatch("青色*", any()) }
        coVerify(exactly = 1) { cachedAlbumDao.searchNormalized("青色") }
    }

    @Test
    fun nonCjkFtsHitKeepsFastPathWithoutLikeScanWhileNonCjkMissFallsBack() = runTest(testDispatcher) {
        val engAlbum = cachedAlbum("a-eng", "blue moon", "miles davis")
        coEvery { ftsDao.searchMatch("blue*", any()) } returns listOf(engAlbum)
        coEvery { ftsDao.searchMatch("moon*", any()) } returns emptyList()
        coEvery { cachedAlbumDao.searchNormalized("moon") } returns listOf(engAlbum)
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val vm = createVm()
        vm.updateQuery("blue")
        advanceUntilIdle()
        assertEquals(listOf("a-eng"), vm.state.value.result.albums.map { it.id })
        coVerify(exactly = 0) { cachedAlbumDao.searchNormalized(any()) }

        vm.updateQuery("moon")
        advanceUntilIdle()
        assertEquals(listOf("a-eng"), vm.state.value.result.albums.map { it.id })
        coVerify(exactly = 1) { cachedAlbumDao.searchNormalized("moon") }
    }

    @Test
    fun daoCancellationRethrowsBeforeSubstringFallbackAndPreventsStaleLocalOverwrite() = runTest(testDispatcher) {
        val staleInfix = cachedAlbum("a-stale", "专辑青色测试", "旧歌手")
        val freshAlbum = cachedAlbum("a-fresh", "红色高跟鞋", "蔡健雅")

        coEvery { ftsDao.searchMatch("青色*", any()) } coAnswers {
            delay(500L) // Cancelled while suspended inside DAO!
            listOf(cachedAlbum("a-old-fts", "青色", "旧歌手"))
        }
        coEvery { cachedAlbumDao.searchNormalized("青色") } returns listOf(staleInfix)
        coEvery { ftsDao.searchMatch("红色*", any()) } returns listOf(freshAlbum)
        coEvery { cachedAlbumDao.searchNormalized("红色") } returns listOf(freshAlbum)
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val vm = createVm()
        vm.updateQuery("青色")
        advanceTimeBy(SearchViewModel.LOCAL_DEBOUNCE_MS + 10L)
        runCurrent()

        // Switch query while first FTS DAO call is suspended -> CancellationException must rethrow,
        // so LIKE fallback for "青色" is NEVER invoked and stale results never overwrite "红色".
        vm.updateQuery("红色")
        advanceUntilIdle()

        coVerify(exactly = 0) { cachedAlbumDao.searchNormalized("青色") }
        assertEquals("红色", vm.state.value.query)
        assertEquals(listOf("a-fresh"), vm.state.value.result.albums.map { it.id })
    }

    @Test
    fun ptManualSearchReportsPartialProviderFailureAlongsideResultsAndDistinguishesAllProviderFailure() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig(baseUrl = "https://bridge.example.local:8765", apiKey = "test-key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { repo.search("青色") } returns Outcome.Success(SearchResult.Empty)

        val mteamCandidate = PtTorrentCandidate(
            siteId = "mteam",
            siteName = "M-Team",
            torrentId = "777",
            title = "青色 FLAC",
            qualityBadge = "FLAC 16/44.1k",
        )

        // Case 1: Partial failure — M-Team succeeds while DIC Music authorization fails.
        coEvery { bridgeClient.search("青色") } returns Outcome.Success(
            PtSearchResponse(
                query = "青色",
                results = listOf(mteamCandidate),
                siteErrors = mapOf("dic" to "DIC 授权失败 (401)"),
            )
        )

        val vm = createVm()
        vm.updateQuery("青色")
        advanceUntilIdle()
        // Never auto-runs PT search.
        verify { bridgeClient wasNot Called }

        vm.searchPt()
        advanceUntilIdle()
        assertEquals(listOf("mteam:777"), vm.state.value.ptResults.map { it.uniqueKey })
        assertEquals(mapOf("dic" to "DIC 授权失败 (401)"), vm.state.value.ptSiteErrors)
        assertTrue(vm.state.value.hasPartialPtFailure)
        assertFalse(vm.state.value.isPtAllProvidersFailed)
        assertFalse(vm.state.value.isPtConfirmedEmpty)
        coVerify(exactly = 0) { bridgeClient.startDownload(any()) }

        // Case 2: All providers fail — must NOT look like confirmed no matches.
        coEvery { bridgeClient.search("青色") } returns Outcome.Success(
            PtSearchResponse(
                query = "青色",
                results = emptyList(),
                siteErrors = mapOf("dic" to "API key missing", "mteam" to "HTTP 503"),
            )
        )
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.ptResults.isEmpty())
        assertTrue(vm.state.value.isPtAllProvidersFailed)
        assertFalse(vm.state.value.isPtConfirmedEmpty)
        assertFalse(vm.state.value.hasPartialPtFailure)
        coVerify(exactly = 0) { bridgeClient.startDownload(any()) }
    }

    @Test
    fun scopedMusicFolderSkipsGlobalCacheAndClearsStaleResultsOnFolderChange() = runTest(testDispatcher) {
        val folderFlow = MutableStateFlow<String?>(null)
        every { repo.selectedMusicFolderId } returns folderFlow
        coEvery { ftsDao.searchMatch("晴天*", any()) } returns listOf(cachedAlbum("global-alb", "晴天", "周杰伦"))
        val folder1Song = Song("s-f1", "晴天", "叶惠美", "alb-f1", "周杰伦", "art-1", duration = 269, suffix = "flac")
        coEvery { repo.search("晴天") } returnsMany listOf(
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(folder1Song))),
            Outcome.Success(SearchResult.Empty),
        )

        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()
        assertEquals(listOf("global-alb"), vm.state.value.result.albums.map { it.id })
        assertEquals(listOf("s-f1"), vm.state.value.rankedSongs.map { it.best.id })

        // Switch to scoped folder "2" -> stale songs/albums clear immediately and global Room cache is NOT queried.
        folderFlow.value = "2"
        runCurrent()
        assertTrue(vm.state.value.localAlbums.isEmpty())
        assertTrue(vm.state.value.rankedSongs.isEmpty())
        advanceUntilIdle()
        assertTrue(vm.state.value.result.albums.isEmpty())
        assertTrue(vm.state.value.rankedSongs.isEmpty())
        coVerify(exactly = 1) { ftsDao.searchMatch(any(), any()) }
        coVerify(exactly = 1) { cachedAlbumDao.searchNormalized("晴天") }
    }

    @Test
    fun blankIncompleteFailedAndCancelledQueriesCannotLookConfirmedEmpty() = runTest(testDispatcher) {
        coEvery { repo.search("慢查询") } coAnswers {
            delay(1_000L)
            Outcome.Success(SearchResult.Empty)
        }
        coEvery { repo.search("失败查询") } returns Outcome.Failure(RuntimeException("503"), "服务暂不可用")

        val vm = createVm()
        // Blank initial state
        assertFalse(vm.state.value.isConfirmedEmpty)

        // Incomplete in-flight query
        vm.updateQuery("慢查询")
        advanceTimeBy(300L)
        runCurrent()
        assertTrue(vm.state.value.remoteBusy)
        assertFalse(vm.state.value.isConfirmedEmpty)

        // Cancelled by clearing to blank
        vm.updateQuery("   ")
        runCurrent()
        assertFalse(vm.state.value.isConfirmedEmpty)

        // Failed remote query with zero local hits
        vm.updateQuery("失败查询")
        advanceUntilIdle()
        assertEquals("服务暂不可用", vm.state.value.searchError)
        assertFalse(vm.state.value.searched)
        assertFalse(vm.state.value.isConfirmedEmpty)
    }

    @Test
    fun preservesDistinctLiveStudioInstrumentalAndAcousticVersionsThroughRealTextNormalizer() = runTest(testDispatcher) {
        val songs = listOf(
            Song("s-studio-mp3", "晴天", "叶惠美", "a1", "周杰伦", "ar1", duration = 269, bitRate = 320, suffix = "mp3"),
            Song("s-studio-flac", "晴天", "叶惠美", "a1", "周杰伦", "ar1", duration = 269, bitDepth = 24, sampleRate = 96_000, suffix = "flac"),
            Song("s-live-flac", "晴天 (Live)", "无与伦比演唱会", "a2", "周杰伦", "ar1", duration = 301, bitDepth = 16, sampleRate = 44_100, suffix = "flac"),
            Song("s-inst-flac", "晴天 (伴奏)", "单曲", "a3", "周杰伦", "ar1", duration = 269, bitDepth = 16, sampleRate = 44_100, suffix = "flac"),
            Song("s-ac-flac", "晴天 (Acoustic)", "不插电", "a4", "周杰伦", "ar1", duration = 260, bitDepth = 16, sampleRate = 44_100, suffix = "flac"),
        )
        coEvery { repo.search("晴天") } returns Outcome.Success(SearchResult(emptyList(), emptyList(), songs))

        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()

        assertEquals(4, vm.state.value.rankedSongs.size)
        assertEquals(
            listOf("s-studio-flac", "s-live-flac", "s-inst-flac", "s-ac-flac"),
            vm.state.value.rankedSongs.map { it.best.id },
        )
        assertEquals(listOf("s-studio-mp3"), vm.state.value.rankedSongs[0].alternates.map { it.id })
    }

    @Test
    fun syntheticScale3600AlbumsPreservesCjkInfixCompletenessAndNonCjkFastPath() = runTest(testDispatcher) {
        // 3,600 cached albums mirrors ~36,296 tracks (~10 tracks/album).
        val allAlbums = (1..3_600).map { i ->
            val artist = if (i <= 20) "周杰伦" else if (i <= 40) "陈奕迅" else "artist$i"
            val name = when (i) {
                1 -> "青色"
                2 -> "青色测试专辑"
                3 -> "专辑青色测试"
                else -> "album $i"
            }
            cachedAlbum("a-$i", name, artist)
        }
        var ftsCalls = 0
        var likeCalls = 0
        coEvery { ftsDao.searchMatch(any(), any()) } answers {
            ftsCalls += 1
            val token = firstArg<String>().trimEnd('*')
            allAlbums.filter { alb ->
                alb.nameNormalized.split(' ').any { it.startsWith(token) } ||
                    alb.artistNormalized.split(' ').any { it.startsWith(token) }
            }.take(50)
        }
        coEvery { cachedAlbumDao.searchNormalized(any()) } answers {
            likeCalls += 1
            val q = firstArg<String>()
            allAlbums.filter { it.nameNormalized.contains(q) || it.artistNormalized.contains(q) }.take(50)
        }
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val vm = createVm()
        // CJK "青色" must return exact + prefix + distinct infix "专辑青色测试" (a-3).
        vm.runRecent("青色")
        advanceUntilIdle()
        assertEquals(listOf("a-1", "a-2", "a-3"), vm.state.value.result.albums.map { it.id })

        val nonCjkPrefixQueries = listOf(
            "artist100", "artist200", "artist300", "artist400", "artist500",
            "artist600", "artist700", "artist800", "artist900", "artist1000",
            "artist1100", "album",
        )
        for (q in nonCjkPrefixQueries) {
            vm.runRecent(q)
            advanceUntilIdle()
            assertTrue("Expected local hit for $q", vm.state.value.result.albums.isNotEmpty())
        }
        // Non-CJK infix misses FTS -> falls back to LIKE.
        for (q in listOf("st123", "t999")) {
            vm.runRecent(q)
            advanceUntilIdle()
            assertTrue("Expected local hit for $q", vm.state.value.result.albums.isNotEmpty())
        }

        // 1 CJK + 12 non-CJK prefix + 2 non-CJK infix = 15 FTS calls;
        // LIKE ran ONLY for 1 CJK + 2 non-CJK infix = 3 calls (0 LIKE calls on the 12 non-CJK prefix queries).
        assertEquals(15, ftsCalls)
        assertEquals(3, likeCalls)
    }

    @Test
    fun topTenPreservesServerRankWithZeroAutoSelectionAndNeverAutoSubmits() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.0", manualImport = true, selectedDownload = true),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        // Server order: [DSD64, 24bit FLAC, 16bit FLAC, 320 MP3] -> display preserves exact server order,
        // ALL shows up to 10 by default (so all 4 visible, 0 hidden), and ZERO auto-selection occurs!
        val results = listOf(
            PtTorrentCandidate("mteam", "M-Team", "t1", "Album DSD64", qualityBadge = "DSD64", qualityTier = "dsd", selectionId = "sel-1"),
            PtTorrentCandidate("mteam", "M-Team", "t2", "Album 24bit FLAC", qualityBadge = "24bit FLAC", qualityTier = "hi_res", sizeBytes = 800_000_000, selectionId = "sel-2"),
            PtTorrentCandidate("dic", "DIC Music", "t3", "Album 16bit FLAC", qualityBadge = "FLAC 16bit", qualityTier = "lossless", sizeBytes = 350_000_000, selectionId = "sel-3"),
            PtTorrentCandidate("mteam", "M-Team", "t4", "Album MP3 320", qualityBadge = "MP3 320", qualityTier = "high_lossy", selectionId = "sel-4"),
        )
        coEvery { bridgeClient.search("晴天") } returns Outcome.Success(PtSearchResponse(query = "晴天", results = results))

        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        assertEquals(listOf("t1", "t2", "t3", "t4"), vm.state.value.visiblePtResults.map { it.torrentId })
        assertEquals(0, vm.state.value.hiddenPtResultCount)
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        assertNull(vm.state.value.pendingSingleDownload)
        coVerify(exactly = 0) { bridgeClient.selectDownload(any()) }
    }

    @Test
    fun capabilityGatesBlockLegacyBridgeAndMissingSelectionId() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        // Old read-only catalog Bridge: both manual_import and selected_download false
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "catalog-only-1.0", manualImport = false, selectedDownload = false),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Failure(
            java.io.IOException("404"),
            "当前服务端版本暂不支持该接口 (HTTP 404)",
        )
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val candidateWithSel = PtTorrentCandidate("mteam", "M-Team", "t1", "Album", qualityBadge = "FLAC", selectionId = "sel-1")
        val candidateWithoutSel = PtTorrentCandidate("mteam", "M-Team", "t2", "Catalog Only", qualityBadge = "仅目录", selectionId = null)
        coEvery { bridgeClient.search("test") } returns Outcome.Success(
            PtSearchResponse(query = "test", results = listOf(candidateWithSel, candidateWithoutSel)),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()
        assertFalse(vm.state.value.bridgeSelectedDownload)
        assertFalse(vm.state.value.bridgeManualImport)
        // Legacy 404 on silent startup refresh does not break read-only experience
        assertNull(vm.state.value.colaJobsError)

        vm.updateQuery("test")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.togglePtSelection(candidateWithSel)
        vm.requestSingleSelectDownload(candidateWithSel)
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        assertFalse(vm.state.value.confirmingSelectedQueue)
        assertNull(vm.state.value.pendingSingleDownload)

        // Now upgrade Bridge to selected_download=true, still must reject item without selection_id
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.0", manualImport = false, selectedDownload = true),
        )
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()
        vm.togglePtSelection(candidateWithoutSel)
        vm.requestSingleSelectDownload(candidateWithoutSel)
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        assertNull(vm.state.value.pendingSingleDownload)
        coVerify(exactly = 0) { bridgeClient.selectDownload(any()) }
    }

    @Test
    fun multiSearchCollectionAndSequentialBulkSubmitSummarizesPartialFailureWithoutRepeatingCompleted() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.0", manualImport = false, selectedDownload = true),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val a1 = PtTorrentCandidate("mteam", "M-Team", "a1", "专辑A 24bit", qualityBadge = "24bit FLAC", selectionId = "sel-A1")
        val a2 = PtTorrentCandidate("mteam", "M-Team", "a2", "专辑A 16bit", qualityBadge = "FLAC", selectionId = "sel-A2")
        val b1 = PtTorrentCandidate("mteam", "M-Team", "b1", "专辑B FLAC", qualityBadge = "FLAC", selectionId = "sel-B1")
        coEvery { bridgeClient.search("A") } returns Outcome.Success(PtSearchResponse(query = "A", results = listOf(a1, a2)))
        coEvery { bridgeClient.search("B") } returns Outcome.Success(PtSearchResponse(query = "B", results = listOf(b1)))

        coEvery { bridgeClient.selectDownload("sel-A1") } returns Outcome.Success(
            ColaJob(id = "job-A1", state = "queued", name = "专辑A 24bit", progress = 0f),
        )
        coEvery { bridgeClient.selectDownload("sel-B1") } returns Outcome.Failure(
            RuntimeException("503"),
            "远端站点限流",
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        // Search A -> nothing auto-selected; user manually checks sel-A1 & sel-A2, then removes sel-A2
        vm.updateQuery("A")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.togglePtSelection(a1)
        vm.togglePtSelection(a2)
        assertEquals(listOf("sel-A1", "sel-A2"), vm.state.value.selectedQueue.map { it.selectionId })
        vm.removeSelectedItem("sel-A2")
        assertEquals(listOf("sel-A1"), vm.state.value.selectedQueue.map { it.selectionId })

        // Clear query and search B -> sel-A1 persists; sel-B1 is NOT auto-selected until user checks it
        vm.updateQuery("")
        runCurrent()
        assertEquals(listOf("sel-A1"), vm.state.value.selectedQueue.map { it.selectionId })
        vm.updateQuery("B")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertEquals(listOf("sel-A1"), vm.state.value.selectedQueue.map { it.selectionId })
        vm.togglePtSelection(b1)
        assertEquals(listOf("sel-A1", "sel-B1"), vm.state.value.selectedQueue.map { it.selectionId })

        // ONE confirmation submits sequentially; sel-A1 succeeds (removed immediately), sel-B1 fails (kept)
        vm.requestConfirmSelectedQueue()
        assertTrue(vm.state.value.confirmingSelectedQueue)
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()

        assertFalse(vm.state.value.confirmingSelectedQueue)
        assertEquals(listOf("sel-B1"), vm.state.value.selectedQueue.map { it.selectionId })
        assertEquals(listOf("job-A1"), vm.state.value.colaJobs.map { it.id })
        assertTrue(vm.state.value.colaTasksOpen)
        val summary = vm.state.value.lastBatchSummary!!
        assertEquals(listOf("专辑A 24bit"), summary.succeededNames)
        assertEquals(listOf("专辑B FLAC" to "远端站点限流"), summary.failures)

        // Retrying confirmation now ONLY submits sel-B1, NEVER repeats completed sel-A1
        coEvery { bridgeClient.selectDownload("sel-B1") } returns Outcome.Success(
            ColaJob(id = "job-B1", state = "queued", name = "专辑B FLAC", progress = 0f),
        )
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-A1") }
        coVerify(exactly = 2) { bridgeClient.selectDownload("sel-B1") }
    }

    @Test
    fun secondaryTorrentFallbackEnforces4MiBCapAndRequiresExplicitConfirm() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.0", manualImport = true, selectedDownload = false),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        val validBytes = "d4:infod4:name4:testee".toByteArray()
        val oversizedBytes = ByteArray(TorrentFileReader.MAX_TORRENT_BYTES + 1) { 'x'.code.toByte() }
        coEvery { bridgeClient.importTorrent(any()) } returns Outcome.Success(
            ColaJob(id = "imp-1", state = "queued", name = "ok.torrent", progress = 0f),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        vm.stageTorrentStreams(
            listOf(
                "ok.torrent" to ByteArrayInputStream(validBytes),
                "huge.torrent" to ByteArrayInputStream(oversizedBytes),
            ),
        )
        // Oversized rejected with message; valid file staged but NOT auto-sent
        assertEquals(1, vm.state.value.pendingTorrentImports.size)
        assertTrue((vm.state.value.fnosActionError ?: "").contains("4 MiB"))
        coVerify(exactly = 0) { bridgeClient.importTorrent(any()) }

        // Explicit confirm sends only the valid staged file
        vm.confirmTorrentImports()
        advanceUntilIdle()
        assertTrue(vm.state.value.pendingTorrentImports.isEmpty())
        assertEquals(listOf("imp-1"), vm.state.value.colaJobs.map { it.id })
        coVerify(exactly = 1) { bridgeClient.importTorrent(any()) }
    }

    @Test
    fun partialDicErrorExposesBrowserHintAndTasksPersistAcrossClearAndPlayByIdNeverAutoplays() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        val readyTrack = ColaTrackRef(id = "nd-song-55", title = "夜曲", artist = "周杰伦")
        val readyJob = ColaJob(id = "j-ready", state = "ready", name = "十一月的萧邦", progress = 1f, tracks = listOf(readyTrack))
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.0",
                manualImport = true,
                selectedDownload = true,
                sites = listOf(BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = false, message = "auth failed")),
            ),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(listOf(readyJob))
        val actualSong = Song(
            id = "nd-song-55",
            title = "夜曲",
            album = "十一月的萧邦",
            albumId = "alb-55",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 226,
            bitRate = 1050,
            sampleRate = 44_100,
            bitDepth = 16,
            suffix = "flac",
        )
        coEvery { repo.songById("nd-song-55") } returns Outcome.Success(actualSong)

        val vm = createVm()
        // Simulates relaunch / screen start loading existing ready job
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        assertTrue(vm.state.value.showDicBrowserHint)
        assertEquals(listOf("j-ready"), vm.state.value.colaJobs.map { it.id })
        // Ready job MUST NEVER autoplay!
        verify(exactly = 0) { controller.play(any()) }
        verify(exactly = 0) { controller.playQueue(any(), any()) }

        // Clearing query preserves tasks
        vm.updateQuery("")
        runCurrent()
        assertEquals(listOf("j-ready"), vm.state.value.colaJobs.map { it.id })

        // Explicit user tap loads actual Navidrome song by ID and plays
        var openedPlayer = false
        vm.playReadyTrack(readyTrack) { openedPlayer = true }
        advanceUntilIdle()
        assertTrue(openedPlayer)
        coVerify(exactly = 1) { repo.songById("nd-song-55") }
        verify(exactly = 1) { controller.play(actualSong) }
    }

    @Test
    fun dicBrowserUrlsEncodeQueryProperlyAndAllowOnlyOfficialLoginOrSearch() {
        assertEquals("https://dicmusic.com/login.php", DicBrowserUrls.LOGIN_URL)
        assertTrue(DicBrowserUrls.isAllowedUrl("https://dicmusic.com/login.php"))
        assertNull(DicBrowserUrls.searchUrl("   "))

        val encoded = DicBrowserUrls.searchUrl("周杰伦 晴天 & Live")!!
        assertTrue(encoded.startsWith("https://dicmusic.com/torrents.php?searchstr="))
        assertTrue(encoded.contains("%E5%91%A8%E6%9D%B0%E4%BC%A6"))
        assertTrue(encoded.contains("%26"))
        assertTrue(DicBrowserUrls.isAllowedUrl(encoded))

        assertFalse(DicBrowserUrls.isAllowedUrl("https://dicmusic.com/torrents.php?searchstr="))
        assertFalse(DicBrowserUrls.isAllowedUrl("https://evil.example/torrents.php?searchstr=a"))
        assertFalse(DicBrowserUrls.isAllowedUrl("https://user@dicmusic.com/login.php"))
    }

    @Test
    fun phoneOnlyDicInStatusIsFriendlyWithoutAuthFailureAndReSearchReplacesStaleSelectionToken() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.1",
                manualImport = true,
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("1ptba", "1PTBA", enabled = true, ok = true),
                    BridgeSiteStatus("52pt", "52PT", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = false, ok = false, message = ""),
                ),
            ),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val firstReleaseOldToken = PtTorrentCandidate("mteam", "M-Team", "t-100", "叶惠美 24bit", qualityBadge = "24bit FLAC", selectionId = "sel-old-1")
        val otherSiteRelease = PtTorrentCandidate("1ptba", "1PTBA", "t-200", "范特西 FLAC", qualityBadge = "FLAC", selectionId = "sel-1ptba-2")
        val firstReleaseNewToken = PtTorrentCandidate("mteam", "M-Team", "t-100", "叶惠美 24bit", qualityBadge = "24bit FLAC", selectionId = "sel-new-99")

        coEvery { bridgeClient.search("叶惠美") } returnsMany listOf(
            Outcome.Success(PtSearchResponse(query = "叶惠美", results = listOf(firstReleaseOldToken))),
            Outcome.Success(PtSearchResponse(query = "叶惠美", results = listOf(firstReleaseNewToken))),
        )
        coEvery { bridgeClient.search("范特西") } returns Outcome.Success(
            PtSearchResponse(query = "范特西", results = listOf(otherSiteRelease)),
        )
        coEvery { bridgeClient.selectDownload(any()) } returns Outcome.Success(
            ColaJob(id = "j-ok", state = "queued", name = "OK", progress = 0f),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()
        // DIC with enabled==false -> friendly phone-only backup (no red error)
        assertTrue(vm.state.value.bridgeDicPhoneOnly)
        assertFalse(vm.state.value.bridgeDicAuthFailed)

        // Search 1 + Search 2 -> nothing auto-selected; user explicitly checks both items
        vm.updateQuery("叶惠美")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.togglePtSelection(firstReleaseOldToken)
        vm.updateQuery("范特西")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertEquals(listOf("sel-old-1"), vm.state.value.selectedQueue.map { it.selectionId })
        vm.togglePtSelection(otherSiteRelease)
        assertEquals(listOf("sel-old-1", "sel-1ptba-2"), vm.state.value.selectedQueue.map { it.selectionId })

        // Service restarts -> user re-searches "叶惠美" -> stale token sel-old-1 MUST be replaced in-place by sel-new-99 without duplicate!
        vm.updateQuery("叶惠美")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertEquals(listOf("sel-new-99", "sel-1ptba-2"), vm.state.value.selectedQueue.map { it.selectionId })

        // Single confirmation submits refreshed token sel-new-99 (never stale sel-old-1) + preserved 1PTBA item
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()
        coVerify(exactly = 0) { bridgeClient.selectDownload("sel-old-1") }
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-new-99") }
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-1ptba-2") }
    }

    @Test
    fun incomingTorrentHandoffInboxStagesOnceForManualConfirmationAndDoesNotDuplicateOnVmRecreation() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.1", manualImport = true, selectedDownload = true),
        )
        coEvery { bridgeClient.importTorrent(any()) } returns Outcome.Success(
            ColaJob(id = "imp-handoff", state = "queued", name = "dic.torrent", progress = 0f),
        )

        val validBytes = "d4:infod4:name3:dicee".toByteArray()
        torrentHandoffInbox.publish(
            files = listOf(StagedTorrentFile("dic.torrent", validBytes.size.toLong(), validBytes)),
            errors = emptyList(),
        )

        // Cold-start VM consumes inbox and stages for explicit confirmation (NEVER auto-submits)
        val vm1 = createVm()
        advanceUntilIdle()
        assertTrue(vm1.state.value.ptPanelOpen)
        assertEquals(listOf("dic.torrent"), vm1.state.value.pendingTorrentImports.map { it.fileName })
        assertNull(torrentHandoffInbox.pending.value)
        coVerify(exactly = 0) { bridgeClient.importTorrent(any()) }

        // Recreated VM sees empty inbox -> zero duplicate staging!
        val vm2 = createVm()
        advanceUntilIdle()
        assertTrue(vm2.state.value.pendingTorrentImports.isEmpty())

        // Explicit confirm submits once
        vm1.confirmTorrentImports()
        advanceUntilIdle()
        coVerify(exactly = 1) { bridgeClient.importTorrent(any()) }
        assertEquals(listOf("imp-handoff"), vm1.state.value.colaJobs.map { it.id })
        assertNull(vm1.state.value.fnosActionError)
    }

    @Test
    fun fourSourceTabsFilterLocallyWithoutExtraNetworkCallsOrAutoQueueing() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.2",
                manualImport = true,
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true, flTokens = 12),
                    BridgeSiteStatus("1ptba", "1PTBA", enabled = true, ok = true),
                    BridgeSiteStatus("52pt", "52PT", enabled = true, ok = false, message = "离线"),
                ),
            ),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val mt1 = PtTorrentCandidate("mteam", "M-Team", "m1", "叶惠美 24bit", qualityBadge = "24bit FLAC", selectionId = "sel-m1")
        val dic1 = PtTorrentCandidate("dic", "DIC Music", "d1", "叶惠美 DIC FLAC", qualityBadge = "FLAC", selectionId = "sel-d1", willUseCoupon = true)
        val mt2 = PtTorrentCandidate("mteam", "M-Team", "m2", "叶惠美 CD", qualityBadge = "FLAC", selectionId = "sel-m2")
        val ptba1 = PtTorrentCandidate("1ptba", "1PTBA", "p1", "叶惠美 1PTBA 独有", qualityBadge = "FLAC", selectionId = "sel-p1")
        val dic2 = PtTorrentCandidate("dic", "DIC Music", "d2", "叶惠美 DIC 独有", qualityBadge = "FLAC", selectionId = "sel-d2")

        coEvery { bridgeClient.search("叶惠美") } returns Outcome.Success(
            PtSearchResponse(
                query = "叶惠美",
                results = listOf(mt1, dic1, mt2),
                siteResults = mapOf(
                    "mteam" to listOf(mt1, mt2),
                    "dic" to listOf(dic1, dic2),
                    "1ptba" to listOf(ptba1),
                    "52pt" to emptyList(),
                ),
                siteErrors = mapOf("52PT" to "请求超时"),
            ),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()
        assertEquals(12, vm.state.value.dicFlTokens)

        vm.updateQuery("叶惠美")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        // Default ALL tab shows results and NEVER auto-selects anything
        assertEquals(SourceFilter.ALL, vm.state.value.selectedSourceFilter)
        assertEquals(listOf("sel-m1", "sel-d1", "sel-m2"), vm.state.value.visiblePtResults.map { it.selectionId })
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        // DIC is enabled & ok on NAS -> phone manual links stay hidden!
        assertFalse(vm.state.value.isDicManualFallbackNeeded)

        // Switching to 1PTBA surfaces its own hit, makes ZERO extra network calls, and NEVER auto-queues anything.
        vm.selectSourceFilter(SourceFilter.ONE_PTBA)
        assertEquals(listOf("sel-p1"), vm.state.value.visiblePtResults.map { it.selectionId })
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // Switching to DIC shows DIC's own hits
        vm.selectSourceFilter(SourceFilter.DIC)
        assertEquals(listOf("sel-d1", "sel-d2"), vm.state.value.visiblePtResults.map { it.selectionId })
        assertFalse(vm.state.value.isDicManualFallbackNeeded)

        // Switching to 52PT shows empty results + matched site error
        vm.selectSourceFilter(SourceFilter.FIFTY_TWO_PT)
        assertTrue(vm.state.value.visiblePtResults.isEmpty())
        assertEquals("请求超时", vm.state.value.siteErrorFor(SourceFilter.FIFTY_TWO_PT))

        // Exactly ONE bridge search network call served all four tabs
        coVerify(exactly = 1) { bridgeClient.search("叶惠美") }
    }

    @Test
    fun dicFreeleechCouponOptInRoutesToDedicatedEndpointAndNeverSilentlyFallsBackOnError() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.2",
                manualImport = true,
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true, flTokens = 5),
                ),
            ),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val dicEligible = PtTorrentCandidate(
            siteId = "dic",
            siteName = "DIC Music",
            torrentId = "d-10",
            title = "晴天 DIC FLAC",
            qualityBadge = "FLAC",
            selectionId = "sel-dic-elig",
            isFreeleech = false,
            willUseCoupon = true,
            couponNote = "可用 1 张免费令牌",
        )
        val dicEligibleRefreshed = dicEligible.copy(selectionId = "sel-dic-elig-v2")
        val dicFree = PtTorrentCandidate(
            siteId = "dic",
            siteName = "DIC Music",
            torrentId = "d-11",
            title = "晴天 DIC Free",
            qualityBadge = "FLAC",
            selectionId = "sel-dic-free",
            isFreeleech = true,
            willUseCoupon = false,
        )
        val mteamItem = PtTorrentCandidate(
            siteId = "mteam",
            siteName = "M-Team",
            torrentId = "m-10",
            title = "晴天 M-Team FLAC",
            qualityBadge = "24bit FLAC",
            selectionId = "sel-mteam",
            willUseCoupon = true, // Even if set on non-DIC, must NEVER use coupon!
        )

        coEvery { bridgeClient.search("晴天") } returnsMany listOf(
            Outcome.Success(
                PtSearchResponse(
                    query = "晴天",
                    results = listOf(mteamItem, dicEligible, dicFree),
                    siteResults = mapOf("mteam" to listOf(mteamItem), "dic" to listOf(dicEligible, dicFree)),
                ),
            ),
            Outcome.Success(
                PtSearchResponse(
                    query = "晴天",
                    results = listOf(mteamItem, dicFree),
                    // Refreshed DIC candidate only in site_results (still reconciles stale selection_id!)
                    siteResults = mapOf("mteam" to listOf(mteamItem), "dic" to listOf(dicEligibleRefreshed, dicFree)),
                ),
            ),
        )
        coEvery { bridgeClient.selectDownload("sel-mteam") } returns Outcome.Success(
            ColaJob("j-m", "queued", "M-Team Job", 0f),
        )
        coEvery { bridgeClient.selectDownload("sel-dic-free") } returns Outcome.Success(
            ColaJob("j-df", "queued", "DIC Free Job", 0f),
        )
        coEvery { bridgeClient.selectDownloadWithCoupon("sel-dic-elig-v2") } returns Outcome.Failure(
            IllegalStateException("409"),
            "免费令牌已失效或不足",
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        vm.updateQuery("晴天")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        // Zero auto-selection; user explicitly checks mteamItem, dicEligible, and dicFree
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.togglePtSelection(mteamItem)
        vm.togglePtSelection(dicEligible)
        vm.togglePtSelection(dicFree)

        val queue = vm.state.value.selectedQueue
        val qMteam = queue.first { it.selectionId == "sel-mteam" }
        val qDicElig = queue.first { it.selectionId == "sel-dic-elig" }
        val qDicFree = queue.first { it.selectionId == "sel-dic-free" }

        assertFalse(qMteam.canToggleCoupon)
        assertFalse(qMteam.useCoupon)
        assertTrue(qDicElig.canToggleCoupon)
        assertTrue(qDicElig.useCoupon) // Eligible DIC defaults ON
        assertFalse(qDicFree.canToggleCoupon) // Already free -> no coupon needed
        assertFalse(qDicFree.useCoupon)

        // User turns coupon OFF, then re-searches -> stale token replaced in-place from site_results
        // AND user's explicit useCoupon=false choice is preserved!
        vm.toggleSelectedItemCoupon("sel-dic-elig")
        assertFalse(vm.state.value.selectedQueue.first { it.selectionId == "sel-dic-elig" }.useCoupon)
        vm.searchPt()
        advanceUntilIdle()
        val reconciled = vm.state.value.selectedQueue.first { it.selectionId == "sel-dic-elig-v2" }
        assertFalse(reconciled.useCoupon)
        assertEquals(3, vm.state.value.selectedQueue.size)

        // User turns coupon back ON inside confirmation
        vm.toggleSelectedItemCoupon("sel-dic-elig-v2")
        assertTrue(vm.state.value.selectedQueue.first { it.selectionId == "sel-dic-elig-v2" }.useCoupon)

        // Confirm batch: mteam + dicFree use selectDownload; dicElig uses selectDownloadWithCoupon.
        // When dicElig fails, ZERO retry and ZERO silent regular fallback to selectDownload!
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()

        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-mteam") }
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-dic-free") }
        coVerify(exactly = 1) { bridgeClient.selectDownloadWithCoupon("sel-dic-elig-v2") }
        coVerify(exactly = 0) { bridgeClient.selectDownload("sel-dic-elig-v2") }

        val summary = vm.state.value.lastBatchSummary!!
        assertEquals(2, summary.succeededNames.size)
        assertEquals(1, summary.failures.size)
        assertTrue(summary.failures.first().second.contains("免费令牌"))
        // Failed DIC item remains in queue so user can explicitly uncheck coupon and retry if desired
        assertEquals(listOf("sel-dic-elig-v2"), vm.state.value.selectedQueue.map { it.selectionId })

        // User explicitly unchecks coupon and resubmits -> now calls regular selectDownload once
        coEvery { bridgeClient.selectDownload("sel-dic-elig-v2") } returns Outcome.Success(
            ColaJob("j-d-reg", "queued", "DIC Regular", 0f),
        )
        vm.toggleSelectedItemCoupon("sel-dic-elig-v2")
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-dic-elig-v2") }
        assertTrue(vm.state.value.selectedQueue.isEmpty())
    }

    @Test
    fun typingAndRefreshNeverRecordHistoryAndDeleteDuringInFlightPtSearchBlocksLateReAdd() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(BridgeStatusResponse(ok = true, version = "2.2"))
        coEvery { repo.search("晴天") } returns Outcome.Success(
            SearchResult(
                emptyList(),
                emptyList(),
                listOf(Song(id = "s1", title = "晴天", album = "叶惠美", albumId = "a1", artist = "周杰伦", artistId = "ar1", duration = 269)),
            ),
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = false, count = 1, supported = true),
        )
        coEvery { bridgeClient.search("晴天") } coAnswers {
            delay(1_000L)
            Outcome.Success(
                PtSearchResponse(
                    query = "晴天",
                    results = listOf(PtTorrentCandidate("mteam", "M-Team", "m1", "晴天 FLAC", selectionId = "sel-1")),
                ),
            )
        }

        val vm = createVm()
        // History is collapsed by default
        assertFalse(vm.state.value.historyExpanded)

        // Typing & completing local/remote search MUST NOT record history
        vm.updateQuery("晴天")
        advanceUntilIdle()
        coVerify(exactly = 0) { history.record(any(), any()) }

        // Refreshing library MUST NOT record history
        vm.scanAndRefresh()
        advanceUntilIdle()
        coVerify(exactly = 0) { history.record(any(), any()) }

        // Deliberate submitQuery records once
        vm.submitQuery()
        advanceUntilIdle()
        coVerify(exactly = 1) { history.record("晴天", any()) }

        // Start slow PT search, then clear/delete history before response arrives -> late response must NOT re-add
        vm.searchPt()
        advanceTimeBy(200L)
        runCurrent()
        vm.removeRecent("晴天")
        advanceUntilIdle()

        // Still only the 1 earlier submitQuery call; late PT search skipped recording due to historyMutationGen guard
        coVerify(exactly = 1) { history.record("晴天", any()) }
    }

    @Test
    fun eachPtSiteShowsTopTenResultsWhileAllShowsTopThree() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.2", selectedDownload = true),
        )
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val mteamTwelve = (1..12).map { i ->
            PtTorrentCandidate(
                siteId = "mteam",
                siteName = "M-Team",
                torrentId = "m-$i",
                title = "M-Team Release #$i",
                qualityBadge = "FLAC",
                selectionId = "sel-m-$i",
            )
        }
        val dicTwelve = (1..12).map { i ->
            PtTorrentCandidate(
                siteId = "dic",
                siteName = "DIC Music",
                torrentId = "d-$i",
                title = "DIC Release #$i",
                qualityBadge = "FLAC",
                selectionId = "sel-d-$i",
            )
        }
        coEvery { bridgeClient.search("七里香") } returns Outcome.Success(
            PtSearchResponse(
                query = "七里香",
                results = mteamTwelve,
                siteResults = mapOf(
                    "mteam" to mteamTwelve,
                    "dic" to dicTwelve,
                    "1ptba" to emptyList(),
                    "52pt" to emptyList(),
                ),
            ),
        )

        val vm = createVm()
        vm.updateQuery("七里香")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        // Global ALL defaults to top 10 directly (with 2 hidden from 12) and ZERO auto-selection
        assertEquals(10, vm.state.value.visiblePtResults.size)
        assertEquals(2, vm.state.value.hiddenPtResultCount)
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // Switching to M-Team shows top 10 directly
        vm.selectSourceFilter(SourceFilter.MTEAM)
        assertEquals(10, vm.state.value.visiblePtResults.size)
        assertEquals(2, vm.state.value.hiddenPtResultCount)
        vm.toggleShowAllPtResults()
        assertEquals(12, vm.state.value.visiblePtResults.size)

        // Switching to DIC resets expansion and shows top 10 directly
        vm.selectSourceFilter(SourceFilter.DIC)
        assertEquals(10, vm.state.value.visiblePtResults.size)
        assertEquals(2, vm.state.value.hiddenPtResultCount)
    }

    @Test
    fun completedDownloadTasksDisappearFromActiveCountAndVisibleTaskList() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.2", selectedDownload = true),
        )

        val activeMteam = ColaJob(id = "j-mt", state = "downloading", name = "M-Team Album FLAC", progress = 0.65f)
        val finishedMteam = ColaJob(id = "j-mt", state = "ready", name = "M-Team Album FLAC", progress = 1.0f)
        val completedVariant = ColaJob(id = "j-done", state = "completed", name = "Done Album", progress = 1.0f)
        val failedJob = ColaJob(id = "j-err", state = "error", name = "Failed Job", progress = 0f, detail = "超时")

        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(activeMteam, completedVariant)),
            Outcome.Success(listOf(finishedMteam, completedVariant)),
            Outcome.Success(listOf(finishedMteam, failedJob)),
        )

        val vm = createVm()
        vm.toggleColaTasks(true)
        advanceUntilIdle()

        // Completed job is already hidden; only active M-Team download shows and counts as 1
        assertEquals(1, vm.state.value.activeColaJobCount)
        assertEquals(listOf("j-mt"), vm.state.value.visibleColaJobs.map { it.id })
        assertTrue(vm.state.value.colaTasksOpen)

        // Once M-Team finishes -> disappears completely, active count drops to 0, panel auto-closes
        vm.refreshColaJobs()
        advanceUntilIdle()
        assertEquals(0, vm.state.value.activeColaJobCount)
        assertTrue(vm.state.value.visibleColaJobs.isEmpty())
        assertFalse(vm.state.value.colaTasksOpen)
        assertTrue((vm.state.value.actionBanner ?: "").contains("M-Team Album FLAC"))

        // Error job can be dismissed manually
        vm.refreshColaJobs()
        advanceUntilIdle()
        assertEquals(listOf("j-err"), vm.state.value.visibleColaJobs.map { it.id })
        assertEquals(0, vm.state.value.activeColaJobCount)
        vm.dismissColaJob("j-err")
        assertTrue(vm.state.value.visibleColaJobs.isEmpty())
    }

    @Test
    fun failedSelectionsClassifyReasonSupportRefreshRecoveryOverBudgetCheckAndClearFailed() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.2",
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true, flTokens = 1),
                ),
            ),
        )
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val mteamExpired = PtTorrentCandidate("mteam", "M-Team", "m1", "旧选择专辑 FLAC", qualityBadge = "FLAC", selectionId = "sel-exp-1", sizeBytes = 300_000_000L)
        val mteamRefreshed = mteamExpired.copy(selectionId = "sel-exp-2")
        val dic1 = PtTorrentCandidate("dic", "DIC Music", "d1", "DIC 专辑1", qualityBadge = "FLAC", selectionId = "sel-d1", willUseCoupon = true, sizeBytes = 400_000_000L)
        val dic2 = PtTorrentCandidate("dic", "DIC Music", "d2", "DIC 专辑2 DSD", qualityBadge = "DSD64", qualityTier = "dsd", selectionId = "sel-d2", willUseCoupon = true, sizeBytes = 500_000_000L)

        coEvery { bridgeClient.search("旧选择") } returnsMany listOf(
            Outcome.Success(PtSearchResponse(query = "旧选择", results = listOf(mteamExpired, dic1, dic2))),
            Outcome.Success(PtSearchResponse(query = "旧选择", results = listOf(mteamRefreshed, dic1, dic2))),
        )
        coEvery { bridgeClient.selectDownload("sel-exp-1") } returns Outcome.Failure(
            java.io.IOException("410"),
            "选项已过期，请重新搜索 (HTTP 410)",
        )
        coEvery { bridgeClient.selectDownloadWithCoupon("sel-d1") } returns Outcome.Failure(
            java.io.IOException("409"),
            "免费令牌不足",
        )
        coEvery { bridgeClient.selectDownloadWithCoupon("sel-d2") } returns Outcome.Success(
            // Immediately ready on server -> should NOT open an empty active task panel!
            ColaJob(id = "j-imm", state = "ready", name = "DIC 专辑2 DSD", progress = 1f),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        vm.updateQuery("旧选择")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.togglePtSelection(mteamExpired)
        vm.togglePtSelection(dic1)
        vm.togglePtSelection(dic2)

        // Over-budget check: 2 DIC coupons planned vs 1 balance; DSD item flagged incompatible; total bytes summed
        assertEquals(2, vm.state.value.plannedDicCouponSpend)
        assertTrue(vm.state.value.isDicCouponOverBudget)
        assertEquals(1_200_000_000L, vm.state.value.selectedTotalBytes)
        assertTrue(vm.state.value.selectedQueue.first { it.selectionId == "sel-d2" }.formatIncompatible)

        // Submit batch: sel-d2 succeeds immediately as ready, sel-exp-1 fails as EXPIRED_SELECTION, sel-d1 fails as COUPON_UNAVAILABLE
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()

        assertFalse(vm.state.value.colaTasksOpen) // Immediate-ready job does not pop open an empty drawer
        assertEquals(2, vm.state.value.failedSelectionCount)
        val expItem = vm.state.value.selectedQueue.first { it.selectionId == "sel-exp-1" }
        val couponItem = vm.state.value.selectedQueue.first { it.selectionId == "sel-d1" }
        assertEquals(DownloadFailureKind.EXPIRED_SELECTION, expItem.failureKind)
        assertEquals(DownloadFailureKind.COUPON_UNAVAILABLE, couponItem.failureKind)

        // Toggling coupon off clears the coupon error on sel-d1
        vm.toggleSelectedItemCoupon("sel-d1")
        assertNull(vm.state.value.selectedQueue.first { it.selectionId == "sel-d1" }.lastError)

        // Refreshing expired selection re-runs search and replaces sel-exp-1 -> sel-exp-2 with cleared error
        vm.refreshExpiredSelection(expItem)
        advanceUntilIdle()
        val refreshed = vm.state.value.selectedQueue.first { it.selectionId == "sel-exp-2" }
        assertNull(refreshed.lastError)
    }

    @Test
    fun collapsedTaskDrawerStillPollsActiveJobsUntilCompletedAndClearsBadge() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(BridgeStatusResponse(ok = true, version = "2.2", selectedDownload = true))

        val activeJob = ColaJob(id = "j-bg", state = "downloading", name = "范特西 FLAC", progress = 0.8f)
        val readyJob = ColaJob(id = "j-bg", state = "ready", name = "范特西 FLAC", progress = 1.0f)
        val errJob = ColaJob(id = "j-bad", state = "error", name = "坏种任务", progress = 0f, detail = "下载超时")

        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(activeJob, errJob)),
            Outcome.Success(listOf(readyJob, errJob)),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        // Drawer is CLOSED, yet 1 active job + 1 failed job exist
        assertFalse(vm.state.value.colaTasksOpen)
        assertEquals(1, vm.state.value.activeColaJobCount)
        assertEquals(1, vm.state.value.failedColaJobCount)

        // Background poll runs while drawer is collapsed and clears the finished active job automatically!
        vm.pollColaJobsWhileActive()
        assertEquals(0, vm.state.value.activeColaJobCount)
        assertEquals(listOf("j-bad"), vm.state.value.visibleColaJobs.map { it.id })
        assertTrue((vm.state.value.actionBanner ?: "").contains("范特西 FLAC"))

        // Clear all failed jobs in one tap
        vm.clearFailedColaJobs()
        assertEquals(0, vm.state.value.failedColaJobCount)
        assertTrue(vm.state.value.visibleColaJobs.isEmpty())
    }

    @Test
    fun extraDynamicSourceLunaCdSupportsStatusDiscoveryTopTenSelectionRefreshAndNormalSubmission() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.3",
                manualImport = true,
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true, flTokens = 8),
                    BridgeSiteStatus("1ptba", "1PTBA", enabled = true, ok = true),
                    BridgeSiteStatus("52pt", "52PT", enabled = true, ok = true),
                    BridgeSiteStatus("  LunaCD ", "  ", enabled = true, ok = true), // normalized ID + fallback name "LunaCD"
                ),
            ),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(emptyList())
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val mteamTop = PtTorrentCandidate("mteam", "M-Team", "m-1", "夜曲 M-Team", qualityBadge = "24bit FLAC", selectionId = "sel-m1")
        val lunaTwelve = (1..12).map { idx ->
            PtTorrentCandidate(
                siteId = "lunacd",
                siteName = "LunaCD",
                torrentId = "lc-$idx",
                title = "夜曲 LunaCD #$idx",
                qualityBadge = "FLAC 16/44.1k",
                selectionId = "sel-luna-$idx",
                willUseCoupon = true, // Non-DIC MUST NEVER enable freeleech coupon!
            )
        }
        val lunaFirstRefreshed = lunaTwelve.first().copy(selectionId = "sel-luna-1-fresh")

        coEvery { bridgeClient.search("夜曲") } returnsMany listOf(
            // First search: lunacd has empty array -> filter MUST STILL be discoverable!
            Outcome.Success(
                PtSearchResponse(
                    query = "夜曲",
                    results = listOf(mteamTop),
                    siteResults = mapOf(
                        "mteam" to listOf(mteamTop),
                        "dic" to emptyList(),
                        "1ptba" to emptyList(),
                        "52pt" to emptyList(),
                        "lunacd" to emptyList(),
                    ),
                ),
            ),
            // Second search: lunacd returns 12 results
            Outcome.Success(
                PtSearchResponse(
                    query = "夜曲",
                    results = listOf(mteamTop),
                    siteResults = mapOf(
                        "mteam" to listOf(mteamTop),
                        "lunacd" to lunaTwelve,
                    ),
                ),
            ),
            // Third search: stale selection_id for lc-1 refreshed in-place
            Outcome.Success(
                PtSearchResponse(
                    query = "夜曲",
                    results = listOf(mteamTop),
                    siteResults = mapOf(
                        "mteam" to listOf(mteamTop),
                        "lunacd" to listOf(lunaFirstRefreshed) + lunaTwelve.drop(1),
                    ),
                ),
            ),
        )
        coEvery { bridgeClient.selectDownload(any()) } returns Outcome.Success(
            ColaJob(id = "j-luna", state = "queued", name = "夜曲 LunaCD #1", progress = 0f),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        // 全部 is always first, followed by all 5 configured sites including normalized LunaCD
        val filters = vm.state.value.availableSourceFilters
        assertEquals(listOf(null, "mteam", "dic", "1ptba", "52pt", "lunacd"), filters.map { it.siteId })
        val lunaFilter = filters.last()
        assertEquals("LunaCD", lunaFilter.label)
        assertFalse(vm.state.value.isSiteRecentOnly(lunaFilter))
        assertFalse(lunaFilter.isDic)
        assertTrue(vm.state.value.isSiteRecentOnly(filters.first { it.siteId == "1ptba" }))
        assertTrue(vm.state.value.isSiteRecentOnly(filters.first { it.siteId == "52pt" }))

        // Search 1: empty lunacd array still keeps LunaCD tab visible and empty; zero auto-selection
        vm.updateQuery("夜曲")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.selectSourceFilter(lunaFilter)
        assertTrue(vm.state.value.visiblePtResults.isEmpty())
        assertFalse(vm.state.value.isDicManualFallbackNeeded)
        coVerify(exactly = 1) { bridgeClient.search("夜曲") } // switching tab never triggers network

        // Search 2: LunaCD shows full top 10 (with 2 hidden) and STILL never auto-selects anything
        vm.searchPt()
        advanceUntilIdle()
        assertEquals(10, vm.state.value.visiblePtResults.size)
        assertEquals(2, vm.state.value.hiddenPtResultCount)
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // Manually select LunaCD #1 -> coupon MUST stay disabled even though willUseCoupon=true
        vm.togglePtSelection(lunaTwelve.first())
        val selectedLuna = vm.state.value.selectedQueue.first { it.selectionId == "sel-luna-1" }
        assertFalse(selectedLuna.canToggleCoupon)
        assertFalse(selectedLuna.useCoupon)

        // Search 3: stale selection_id refreshes ONLY user's checked sel-luna-1 -> sel-luna-1-fresh in place
        vm.searchPt()
        advanceUntilIdle()
        assertEquals(listOf("sel-luna-1-fresh"), vm.state.value.selectedQueue.map { it.selectionId })

        // Submit -> LunaCD uses normal selectDownload (NEVER selectDownloadWithCoupon)
        vm.requestConfirmSelectedQueue()
        vm.confirmSubmitSelectedQueue()
        advanceUntilIdle()
        coVerify(exactly = 1) { bridgeClient.selectDownload("sel-luna-1-fresh") }
        coVerify(exactly = 0) { bridgeClient.selectDownloadWithCoupon(any()) }
    }

    @Test
    fun dynamicFiltersHandleOfflineOlderBridgeMalformedSitesErrorsAndRemovedActiveSiteGracefully() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        // 1. Offline / older bridge: status fails, search has NO site_results (legacy results only) + site_errors by display name
        coEvery { bridgeClient.status() } returnsMany listOf(
            Outcome.Failure(java.io.IOException("offline"), "无法连接"),
            Outcome.Success(
                BridgeStatusResponse(
                    ok = true,
                    version = "2.3",
                    selectedDownload = true,
                    sites = listOf(
                        BridgeSiteStatus("   ", "Blank ID", enabled = true, ok = true),
                        BridgeSiteStatus("\n\t", "Control ID", enabled = true, ok = true),
                        BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                        BridgeSiteStatus("lunacd", "LunaCD", enabled = true, ok = false, message = "站点维护中"),
                        BridgeSiteStatus("LUNACD", "Duplicate LunaCD", enabled = true, ok = true),
                        BridgeSiteStatus("custom_hd", "Custom\tHD   Music", enabled = true, ok = true),
                    ),
                ),
            ),
            Outcome.Success(
                BridgeStatusResponse(
                    ok = true,
                    version = "2.3",
                    selectedDownload = true,
                    // Later refresh removes lunacd completely
                    sites = listOf(
                        BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    ),
                ),
            ),
        )
        val legacyLuna = PtTorrentCandidate("lunacd", "LunaCD", "l-9", "晴天 LunaCD", qualityBadge = "FLAC", selectionId = "sel-l9")
        coEvery { bridgeClient.search("晴天") } returns Outcome.Success(
            PtSearchResponse(
                query = "晴天",
                results = listOf(legacyLuna),
                siteResults = emptyMap(), // Older bridge omits site_results!
                siteErrors = mapOf("LunaCD" to "部分分页超时", " " to "ignored"),
            ),
        )

        val vm = createVm()
        vm.updateQuery("晴天")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        // Status failed -> baseline 4 filters preserved + lunacd discovered from legacy results fallback (no duplicate for "LunaCD" error!)
        val offlineFilters = vm.state.value.availableSourceFilters
        assertEquals(listOf(null, "mteam", "dic", "1ptba", "52pt", "lunacd"), offlineFilters.map { it.siteId })
        val lunaFromLegacy = offlineFilters.first { it.siteId == "lunacd" }
        assertEquals("LunaCD", lunaFromLegacy.label)
        assertEquals("部分分页超时", vm.state.value.siteErrorFor(lunaFromLegacy))
        vm.selectSourceFilter(lunaFromLegacy)
        assertEquals(listOf("sel-l9"), vm.state.value.visiblePtResults.map { it.selectionId })

        // 2. Status recovers with malformed + duplicate + custom 6th site
        vm.refreshBridgeCapabilitiesAndJobs(includeJobs = false)
        advanceUntilIdle()
        val recoveredFilters = vm.state.value.availableSourceFilters
        assertEquals(listOf(null, "mteam", "lunacd", "custom_hd"), recoveredFilters.map { it.siteId })
        assertEquals("Custom HD Music", recoveredFilters.first { it.siteId == "custom_hd" }.label)
        assertEquals("站点维护中", vm.state.value.siteStatusFor(lunaFromLegacy)?.message)
        assertEquals("lunacd", vm.state.value.selectedSourceFilter.siteId)

        // 3. Clearing search & refreshing status where lunacd is now absent -> active filter falls back to ALL cleanly
        vm.updateQuery("")
        advanceUntilIdle()
        vm.refreshBridgeCapabilitiesAndJobs(includeJobs = false)
        advanceUntilIdle()
        assertEquals(listOf(null, "mteam"), vm.state.value.availableSourceFilters.map { it.siteId })
        assertEquals(SourceFilter.ALL, vm.state.value.selectedSourceFilter)
    }

    @Test
    fun zeroAutoSelectionAcrossEmptySearchRetryTabSwitchesAndRefreshAfterManualDeselect() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.4",
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true),
                ),
            ),
        )
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val hit1 = PtTorrentCandidate("mteam", "M-Team", "m-1", "稻香 24bit FLAC", qualityBadge = "24bit FLAC", selectionId = "sel-1")
        val hit2 = PtTorrentCandidate("dic", "DIC Music", "d-1", "稻香 DIC FLAC", qualityBadge = "FLAC", selectionId = "sel-2")

        coEvery { bridgeClient.search("稻香") } returnsMany listOf(
            Outcome.Success(PtSearchResponse(query = "稻香", results = emptyList(), siteResults = mapOf("mteam" to emptyList(), "dic" to emptyList()))),
            Outcome.Success(PtSearchResponse(query = "稻香", results = listOf(hit1, hit2), siteResults = mapOf("mteam" to listOf(hit1), "dic" to listOf(hit2)))),
            Outcome.Success(PtSearchResponse(query = "稻香", results = listOf(hit1.copy(selectionId = "sel-1b"), hit2), siteResults = mapOf("mteam" to listOf(hit1.copy(selectionId = "sel-1b")), "dic" to listOf(hit2)))),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs(includeJobs = false)
        advanceUntilIdle()

        // 1. Empty initial search -> zero selections
        vm.updateQuery("稻香")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // 2. Retry returns hits -> STILL zero selections across tab switches
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        vm.selectSourceFilter(SourceFilter.MTEAM)
        vm.selectSourceFilter(SourceFilter.DIC)
        vm.selectSourceFilter(SourceFilter.ALL)
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // 3. User manually checks hit1, then deselects hit1, then refreshes -> hit1 MUST STAY deselected!
        vm.togglePtSelection(hit1)
        assertEquals(listOf("sel-1"), vm.state.value.selectedQueue.map { it.selectionId })
        vm.togglePtSelection(hit1)
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
    }

    @Test
    fun singleItemDirectDownloadIsIsolatedFromUnrelatedCheckedItemsAndRespectsConfirmation() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.4",
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("dic", "DIC Music", enabled = true, ok = true, flTokens = 3),
                ),
            ),
        )
        coEvery { repo.search(any()) } returns Outcome.Success(SearchResult.Empty)

        val queuedItem = PtTorrentCandidate("mteam", "M-Team", "m-9", "已勾选专辑 FLAC", qualityBadge = "FLAC", selectionId = "sel-queued-1")
        val directDicItem = PtTorrentCandidate(
            siteId = "dic",
            siteName = "DIC Music",
            torrentId = "d-9",
            title = "单点直下专辑 FLAC",
            qualityBadge = "FLAC",
            selectionId = "sel-direct-dic",
            willUseCoupon = true,
        )
        coEvery { bridgeClient.search("测试") } returns Outcome.Success(
            PtSearchResponse(query = "测试", results = listOf(queuedItem, directDicItem)),
        )
        coEvery { bridgeClient.selectDownloadWithCoupon("sel-direct-dic") } returns Outcome.Success(
            ColaJob("j-direct", "queued", "单点直下专辑 FLAC", 0f),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs(includeJobs = false)
        advanceUntilIdle()

        vm.updateQuery("测试")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()

        // User manually checks queuedItem in multi-select queue
        vm.togglePtSelection(queuedItem)
        assertEquals(listOf("sel-queued-1"), vm.state.value.selectedQueue.map { it.selectionId })

        // User taps per-row single download on directDicItem -> opens isolated single confirmation
        vm.requestSingleSelectDownload(directDicItem)
        assertEquals("sel-direct-dic", vm.state.value.pendingSingleDownload?.selectionId)
        assertFalse(vm.state.value.confirmingSelectedQueue)
        // Unrelated selectedQueue MUST NOT be polluted or merged!
        assertEquals(listOf("sel-queued-1"), vm.state.value.selectedQueue.map { it.selectionId })
        coVerify(exactly = 0) { bridgeClient.selectDownload(any()) }
        coVerify(exactly = 0) { bridgeClient.selectDownloadWithCoupon(any()) }

        // Confirming single download submits ONLY directDicItem; queuedItem is NOT submitted and stays checked!
        vm.confirmSingleDownload()
        advanceUntilIdle()
        assertNull(vm.state.value.pendingSingleDownload)
        coVerify(exactly = 1) { bridgeClient.selectDownloadWithCoupon("sel-direct-dic") }
        coVerify(exactly = 0) { bridgeClient.selectDownload("sel-queued-1") }
        assertEquals(listOf("sel-queued-1"), vm.state.value.selectedQueue.map { it.selectionId })
    }

    @Test
    fun ptHiveLunaCdAndServerRecentOnlyFlagMatchActiveTabCorrectly() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(
                ok = true,
                version = "2.4",
                selectedDownload = true,
                sites = listOf(
                    BridgeSiteStatus("mteam", "M-Team", enabled = true, ok = true),
                    BridgeSiteStatus("1ptba", "1PTBA", enabled = true, ok = true, recentOnly = null), // fallback true
                    BridgeSiteStatus("52pt", "52PT", enabled = true, ok = true, recentOnly = false), // server override false
                    BridgeSiteStatus("pthive", " ", enabled = true, ok = true, recentOnly = null), // fallback name PTHive & fallback true
                    BridgeSiteStatus("lunacd", "LunaCD", enabled = true, ok = true, recentOnly = null), // fallback false
                    BridgeSiteStatus("newfeed", "NewFeed", enabled = true, ok = true, recentOnly = true), // server recent_only=true
                ),
            ),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs(includeJobs = false)
        advanceUntilIdle()

        val filters = vm.state.value.availableSourceFilters
        assertEquals(listOf(null, "mteam", "1ptba", "52pt", "pthive", "lunacd", "newfeed"), filters.map { it.siteId })
        val pthive = filters.first { it.siteId == "pthive" }
        val lunacd = filters.first { it.siteId == "lunacd" }
        val newfeed = filters.first { it.siteId == "newfeed" }
        assertEquals("PTHive", pthive.label)
        assertEquals("LunaCD", lunacd.label)

        // Verify per-tab recent_only logic: ALL=false, mteam=false, 1ptba=true (fallback),
        // 52pt=false (server override), pthive=true (fallback), lunacd=false, newfeed=true (server flag)
        assertFalse(vm.state.value.isSiteRecentOnly(SourceFilter.ALL))
        assertFalse(vm.state.value.isSiteRecentOnly(SourceFilter.MTEAM))
        assertTrue(vm.state.value.isSiteRecentOnly(SourceFilter.ONE_PTBA))
        assertFalse(vm.state.value.isSiteRecentOnly(SourceFilter.FIFTY_TWO_PT))
        assertTrue(vm.state.value.isSiteRecentOnly(pthive))
        assertFalse(vm.state.value.isSiteRecentOnly(lunacd))
        assertTrue(vm.state.value.isSiteRecentOnly(newfeed))
    }

    @Test
    fun indexingJobsAutoTriggerCoalescedIncrementalScanOncePerPendingSetAndNeverDuplicateSameJob() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = true, count = 24860, supported = true),
        )

        val j1 = ColaJob(id = "j-idx-1", state = "indexing", name = "专辑一", progress = 1f)
        val j2 = ColaJob(id = "j-idx-2", state = "indexing", name = "专辑二", progress = 1f)
        val j3 = ColaJob(id = "j-idx-3", state = "indexing", name = "专辑三", progress = 1f)

        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(j1)),
            Outcome.Success(listOf(j1, j2)), // arrives within debounce window -> coalesced with j1
            Outcome.Success(listOf(j1, j2)), // repeat poll for same pending set -> no duplicate scan
            Outcome.Success(listOf(j1, j2, j3)), // new pending job arrives after batch 1 -> 1 more scan
        )

        val vm = createVm()
        // First job enters indexing
        vm.refreshColaJobs()
        advanceTimeBy(200L)
        runCurrent()
        // Second job enters indexing before debounce expires -> coalesced into single scan
        vm.refreshColaJobs()
        advanceTimeBy(SearchViewModel.AUTO_INDEX_SCAN_DEBOUNCE_MS + 100L)
        runCurrent()

        coVerify(exactly = 1) { repo.triggerScan() }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = false) }

        // Repeat poll with same [j1, j2] indexing must NOT trigger duplicate scan
        vm.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.triggerScan() }

        // A newly indexing job j3 triggers one additional coalesced incremental scan
        vm.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 2) { repo.triggerScan() }
        verify(exactly = 2) { syncTrigger.syncNow(replaceExisting = false) }
    }

    @Test
    fun alreadyIndexingOnOpenAutoScansPollsAtFastCadenceAndRefreshesLibraryOnReadyWithoutPtRequeryOrSelection() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.4", selectedDownload = true),
        )
        coEvery { bridgeClient.search("青色", any()) } returns Outcome.Success(
            PtSearchResponse(
                query = "青色",
                results = listOf(
                    PtTorrentCandidate(
                        siteId = "mteam",
                        siteName = "M-Team",
                        torrentId = "mt-1",
                        title = "青色 FLAC",
                        qualityBadge = "FLAC",
                        selectionId = "sel-mt-1",
                    ),
                ),
            ),
        )

        val newlyIndexedSong = Song(
            id = "s-new-1",
            title = "青色",
            album = "青色",
            albumId = "alb-new-1",
            artist = "测试歌手",
            artistId = "art-new-1",
            duration = 240,
            bitRate = 1020,
            suffix = "flac",
        )
        coEvery { repo.search("青色") } returnsMany listOf(
            Outcome.Success(SearchResult.Empty), // initial search before indexing finishes
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(newlyIndexedSong))), // refreshed automatically on ready
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = true, count = 24861, supported = true),
        )

        val indexingJob = ColaJob(id = "j-open", state = "indexing", name = "青色 FLAC", progress = 1f)
        val readyJob = ColaJob(
            id = "j-open",
            state = "ready",
            name = "青色 FLAC",
            progress = 1f,
            tracks = listOf(ColaTrackRef(id = "s-new-1", title = "青色", artist = "测试歌手")),
        )
        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(indexingJob)), // already indexing on open
            Outcome.Success(listOf(indexingJob)), // poll 1 (+2.5s): still indexing
            Outcome.Success(listOf(readyJob)),    // poll 2 (+2.5s): transitions to ready
        )

        val vm = createVm()
        vm.updateQuery("青色")
        advanceUntilIdle()
        vm.searchPt()
        advanceUntilIdle()
        assertTrue(vm.state.value.selectedQueue.isEmpty())
        coVerify(exactly = 1) { bridgeClient.search("青色", any()) }

        // Open screen with job already indexing
        vm.refreshBridgeCapabilitiesAndJobs()
        runCurrent()
        assertTrue(vm.state.value.hasIndexingColaJobs)
        assertTrue(vm.state.value.hasActiveColaJobs)

        // Start lifecycle-aware polling and verify ~2.5s indexing cadence + auto-scan + auto-refresh on ready
        val pollStart = currentTime
        vm.pollColaJobsWhileActive()
        val pollElapsed = currentTime - pollStart
        advanceUntilIdle()

        // 2 indexing poll intervals at JOB_POLL_INDEXING_MS (2.5s each = 5.0s), then loop stops cleanly
        assertEquals(SearchViewModel.JOB_POLL_INDEXING_MS * 2, pollElapsed)
        assertFalse(vm.state.value.hasActiveColaJobs)
        assertFalse(vm.state.value.hasIndexingColaJobs)
        coVerify(exactly = 3) { bridgeClient.listColaJobs() }

        // Incremental scan triggered ONCE (not duplicated across indexing polls)
        coVerify(exactly = 1) { repo.triggerScan() }
        // Sync called on indexing scan (replaceExisting=false) and on ready transition (replaceExisting=true)
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = false) }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = true) }

        // Local + remote library search refreshed automatically and found the newly indexed song
        coVerify(exactly = 2) { repo.search("青色") }
        assertEquals(listOf("s-new-1"), vm.state.value.rankedSongs.map { it.best.id })
        // NO extended PT requery and NO auto-selection
        coVerify(exactly = 1) { bridgeClient.search("青色", any()) }
        assertTrue(vm.state.value.selectedQueue.isEmpty())
    }

    @Test
    fun historicalReadyOnlyJobsNeverAutoScanOrSyncOrPoll() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.4", selectedDownload = true),
        )
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(
            listOf(
                ColaJob(id = "old-1", state = "ready", name = "历史任务 1", progress = 1f),
                ColaJob(id = "old-2", state = "completed", name = "历史任务 2", progress = 1f),
            ),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        advanceUntilIdle()

        assertFalse(vm.state.value.hasActiveColaJobs)
        assertFalse(vm.state.value.hasIndexingColaJobs)
        assertTrue(vm.state.value.visibleColaJobs.isEmpty())

        // Polling must exit immediately with zero extra network calls
        vm.pollColaJobsWhileActive()
        advanceUntilIdle()

        coVerify(exactly = 1) { bridgeClient.listColaJobs() }
        coVerify(exactly = 0) { repo.triggerScan() }
        verify(exactly = 0) { syncTrigger.syncNow(any()) }
        coVerify(exactly = 0) { repo.search(any()) }
        coVerify(exactly = 0) { bridgeClient.search(any(), any()) }
    }

    @Test
    fun autoIndexScanRespectsManualRefreshAndStopsCleanlyWhenScanDeniedPreservingManualFallback() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg

        val j1 = ColaJob(id = "j-man-1", state = "indexing", name = "手动测试专辑", progress = 1f)
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(listOf(j1))
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = false, count = 24860, supported = true),
        )

        val vm = createVm()
        vm.refreshColaJobs()
        advanceTimeBy(150L)
        runCurrent()

        // User taps manual 刷新曲库 while auto-scan debounce is pending -> cancels auto-scan, no duplicate/loop
        vm.scanAndRefresh()
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.triggerScan() }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = true) }

        // Separate VM where server denies startScan (e.g. non-admin Subsonic error 50 -> supported=false)
        clearMocks(repo, syncTrigger, bridgeClient, answers = false)
        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(ColaJob(id = "j-deny-1", state = "indexing", name = "权限测试 1"))),
            Outcome.Success(listOf(ColaJob(id = "j-deny-1", state = "indexing", name = "权限测试 1"), ColaJob(id = "j-deny-2", state = "indexing", name = "权限测试 2"))),
            Outcome.Success(listOf(ColaJob(id = "j-deny-1", state = "indexing", name = "权限测试 1"), ColaJob(id = "j-deny-2", state = "indexing", name = "权限测试 2"))),
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = false, supported = false),
        )

        val vmDenied = createVm()
        vmDenied.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.triggerScan() }
        assertNull(vmDenied.state.value.colaJobsError)

        // Even with another indexing job, auto-scan stays disabled (no retry loop)
        vmDenied.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 1) { repo.triggerScan() }

        // Manual fallback still works explicitly when user taps 刷新曲库
        vmDenied.scanAndRefresh()
        advanceUntilIdle()
        coVerify(exactly = 2) { repo.triggerScan() }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = true) }
    }

    @Test
    fun autoIndexScanUsesBoundedBackoffOnTransientFailureAndStopsAtCap() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg

        val jFail = ColaJob(id = "j-backoff", state = "indexing", name = "临时超时专辑", progress = 1f)
        coEvery { bridgeClient.listColaJobs() } returns Outcome.Success(listOf(jFail))
        coEvery { repo.triggerScan() } returns Outcome.Failure(java.io.IOException("timeout"), "网络超时")

        val vm = createVm()
        // Attempt 1 fails -> enters 3s backoff
        vm.refreshColaJobs()
        advanceTimeBy(SearchViewModel.AUTO_INDEX_SCAN_DEBOUNCE_MS + 100L)
        runCurrent()
        coVerify(exactly = 1) { repo.triggerScan() }

        // Poll during backoff window must NOT fire a duplicate scan
        vm.refreshColaJobs()
        advanceTimeBy(1_000L)
        runCurrent()
        coVerify(exactly = 1) { repo.triggerScan() }

        // Finish attempt 1 backoff, then trigger attempt 2
        advanceUntilIdle()
        vm.refreshColaJobs()
        advanceTimeBy(SearchViewModel.AUTO_INDEX_SCAN_DEBOUNCE_MS + 100L)
        runCurrent()
        coVerify(exactly = 2) { repo.triggerScan() }

        // Finish attempt 2 backoff, then trigger attempt 3 (reaches MAX_AUTO_INDEX_SCAN_FAILURES = 3)
        advanceUntilIdle()
        vm.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 3) { repo.triggerScan() }

        // Further polls for the same pending set must NOT retry past cap
        vm.refreshColaJobs()
        advanceUntilIdle()
        coVerify(exactly = 3) { repo.triggerScan() }
    }

    @Test
    fun inFlightPtSearchRetainsResultsAndClearsBusyWhenActiveJobBecomesReadyMidSearch() = runTest(testDispatcher) {
        val enabledCfg = BridgeConfig("https://bridge.example.local:8765", "key", enabled = true)
        every { bridgeConfigStore.config } returns MutableStateFlow(enabledCfg)
        every { bridgeConfigStore.current() } returns enabledCfg
        coEvery { bridgeClient.status() } returns Outcome.Success(
            BridgeStatusResponse(ok = true, version = "2.4", selectedDownload = true),
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = true, count = 24861, supported = true),
        )

        val newlyIndexedSong = Song(
            id = "s-ready-1",
            title = "晴天",
            album = "叶惠美",
            albumId = "alb-ready-1",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 269,
            bitRate = 1050,
            suffix = "flac",
        )
        val newQuerySong = Song(
            id = "s-next-1",
            title = "夜曲",
            album = "十一月的萧邦",
            albumId = "alb-next-1",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 226,
            bitRate = 980,
            suffix = "flac",
        )
        val ptDeferred = CompletableDeferred<Outcome<PtSearchResponse>>()
        coEvery { bridgeClient.search("晴天", any()) } coAnswers { ptDeferred.await() }
        coEvery { repo.search("晴天") } returnsMany listOf(
            Outcome.Success(SearchResult.Empty), // initial search
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(newlyIndexedSong))), // refreshed on ready
        )
        coEvery { repo.search("夜曲") } returns Outcome.Success(
            SearchResult(emptyList(), emptyList(), listOf(newQuerySong)),
        )

        val indexingJob = ColaJob(id = "j-mid", state = "indexing", name = "叶惠美 FLAC", progress = 1f)
        val readyJob = ColaJob(
            id = "j-mid",
            state = "ready",
            name = "叶惠美 FLAC",
            progress = 1f,
            tracks = listOf(ColaTrackRef(id = "s-ready-1", title = "晴天", artist = "周杰伦")),
        )
        coEvery { bridgeClient.listColaJobs() } returnsMany listOf(
            Outcome.Success(listOf(indexingJob)),
            Outcome.Success(listOf(readyJob)),
        )

        val vm = createVm()
        vm.refreshBridgeCapabilitiesAndJobs()
        vm.updateQuery("晴天")
        advanceUntilIdle()
        assertTrue(vm.state.value.hasIndexingColaJobs)

        // Start extended PT search while job is indexing (remains in-flight via ptDeferred)
        vm.searchPt()
        runCurrent()
        assertTrue(vm.state.value.ptBusy)
        assertTrue(vm.state.value.ptPanelOpen)

        // Active job transitions to ready mid-search -> triggers library-only refresh for same query
        vm.refreshColaJobs()
        advanceUntilIdle()
        assertFalse(vm.state.value.hasActiveColaJobs)
        assertEquals(listOf("s-ready-1"), vm.state.value.rankedSongs.map { it.best.id })
        // PT search is still in-flight (not cancelled or reset)
        assertTrue(vm.state.value.ptBusy)

        // Now the deferred PT search resolves!
        val mtCandidate = PtTorrentCandidate(
            siteId = "mteam",
            siteName = "M-Team",
            torrentId = "mt-sunny",
            title = "叶惠美 24bit FLAC",
            qualityBadge = "24bit FLAC",
            selectionId = "sel-mt-sunny",
        )
        ptDeferred.complete(
            Outcome.Success(
                PtSearchResponse(
                    query = "晴天",
                    results = listOf(mtCandidate),
                    siteResults = mapOf("mteam" to listOf(mtCandidate)),
                ),
            ),
        )
        advanceUntilIdle()

        // No duplicate server requests; PT search delivered its results and cleared ptBusy; zero auto-selection
        coVerify(exactly = 1) { bridgeClient.search("晴天", any()) }
        assertFalse(vm.state.value.ptBusy)
        assertTrue(vm.state.value.ptSearched)
        assertEquals(listOf("mt-sunny"), vm.state.value.ptResults.map { it.torrentId })
        assertEquals(listOf("mt-sunny"), vm.state.value.ptSiteResults["mteam"]?.map { it.torrentId })
        assertTrue(vm.state.value.selectedQueue.isEmpty())

        // Subsequent query change still bumps searchTokenGen and cleanly replaces results
        vm.updateQuery("夜曲")
        advanceUntilIdle()
        assertEquals(listOf("s-next-1"), vm.state.value.rankedSongs.map { it.best.id })
        assertTrue(vm.state.value.ptResults.isEmpty())
        assertFalse(vm.state.value.ptBusy)
    }
}
