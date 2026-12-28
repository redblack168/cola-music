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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    )

    @Test
    fun localSearchHandlesChineseTraditionalSimplifiedSubstringAndPlaysBestQualityWithZeroBridgeCalls() = runTest(testDispatcher) {
        val folder1Mp3 = Song(
            id = "f1-mp3",
            title = "晴天",
            album = "叶惠美",
            albumId = "alb-1",
            artist = "周杰伦",
            artistId = "art-1",
            duration = 269,
            bitRate = 320,
            suffix = "mp3",
        )
        val folder2Flac = Song(
            id = "f2-flac",
            title = "晴天",
            album = "葉惠美",
            albumId = "alb-2",
            artist = "周杰倫",
            artistId = "art-1",
            duration = 269,
            bitRate = 2800,
            sampleRate = 96_000,
            bitDepth = 24,
            suffix = "flac",
        )
        val cachedChineseAlbum = CachedAlbumEntity(
            id = "alb-cached",
            name = "叶惠美",
            nameNormalized = "叶惠美",
            artist = "周杰伦",
            artistId = "art-1",
            artistNormalized = "周杰伦",
            year = 2003,
            coverArt = null,
            songCount = 11,
            duration = 2600,
            starred = false,
            updatedAtMs = 1L,
        )

        coEvery { repo.search("葉惠美") } returns Outcome.Success(SearchResult.Empty)
        coEvery { repo.search("叶惠美") } returns Outcome.Success(
            SearchResult(artists = emptyList(), albums = emptyList(), songs = listOf(folder1Mp3, folder2Flac))
        )
        coEvery { cachedAlbumDao.searchNormalized("叶惠美") } returns listOf(cachedChineseAlbum)

        val vm = createVm()
        vm.updateQuery("葉惠美")
        advanceTimeBy(300)
        advanceUntilIdle()

        val st = vm.state.value
        assertFalse(st.bridgeConfigured)
        assertTrue(st.searched)
        // Duplicate track across Folder 1 and Folder 2 collapsed; 24-bit FLAC chosen as best
        assertEquals(1, st.rankedSongs.size)
        assertEquals("f2-flac", st.rankedSongs[0].best.id)
        assertEquals("Hi-Res 24/96k", st.rankedSongs[0].badge)
        // Local Chinese album substring match merged cleanly
        assertEquals(listOf("alb-cached"), st.result.albums.map { it.id })

        // Playing group 0 sends the highest-quality track straight to PlayerController
        vm.playGroup(0)
        verify { controller.playQueue(listOf(folder2Flac), 0) }

        // Zero bridge calls when bridge is not configured
        verify { bridgeClient wasNot Called }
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

        // First search before user imports -> empty; second search after import + scan -> found!
        coEvery { repo.search("青花瓷") } returnsMany listOf(
            Outcome.Success(SearchResult.Empty),
            Outcome.Success(SearchResult(emptyList(), emptyList(), listOf(importedSong))),
        )
        coEvery { repo.triggerScan() } returns Outcome.Success(
            LibraryScanStatus(scanning = false, count = 512, supported = true)
        )

        val vm = createVm()
        vm.updateQuery("青花瓷")
        advanceTimeBy(300)
        advanceUntilIdle()
        assertTrue(vm.state.value.rankedSongs.isEmpty())

        // User imports track on NAS and taps Scan & Refresh in Cola Music
        vm.scanAndRefresh()
        advanceUntilIdle()

        coVerify(exactly = 1) { repo.triggerScan() }
        verify(exactly = 1) { syncTrigger.syncNow(replaceExisting = true) }
        assertEquals(listOf("new-import-1"), vm.state.value.rankedSongs.map { it.best.id })
        assertFalse(vm.state.value.scanning)
        verify { bridgeClient wasNot Called }
    }
}
