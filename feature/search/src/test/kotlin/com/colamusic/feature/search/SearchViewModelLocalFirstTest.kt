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
import com.colamusic.core.network.bridge.PtSearchResponse
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.player.PlayerController
import com.colamusic.core.player.StreamPolicy
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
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

        every { repo.selectedMusicFolderId } returns MutableStateFlow(null)
        every { history.recent } returns MutableStateFlow(emptyList())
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
        val enabledCfg = BridgeConfig(baseUrl = "http://nas.local:8765", apiKey = "test-key", enabled = true)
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
}
