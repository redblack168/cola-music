package com.colamusic.feature.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.LibrarySyncTrigger
import com.colamusic.core.common.Outcome
import com.colamusic.core.database.dao.AlbumSearchDao
import com.colamusic.core.database.dao.CachedAlbumDao
import com.colamusic.core.database.entity.CachedAlbumEntity
import com.colamusic.core.database.search.FtsQuery
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.model.Album
import com.colamusic.core.model.RankedSongGroup
import com.colamusic.core.model.SearchResult
import com.colamusic.core.model.Song
import com.colamusic.core.model.SongQualityRanker
import com.colamusic.core.network.MusicServerRepository
import com.colamusic.core.network.bridge.BridgeClient
import com.colamusic.core.network.bridge.BridgeConfigStore
import com.colamusic.core.network.bridge.PtDownloadJob
import com.colamusic.core.network.bridge.PtDownloadRequest
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.network.scanAndWait
import com.colamusic.core.player.PlayerController
import com.colamusic.core.player.StreamPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repo: MusicServerRepository,
    private val normalizer: TextNormalizer,
    private val ftsDao: AlbumSearchDao,
    private val cachedAlbumDao: CachedAlbumDao,
    private val syncTrigger: LibrarySyncTrigger,
    private val history: SearchHistoryStore,
    private val controller: PlayerController,
    private val streamPolicy: StreamPolicy,
    private val bridgeClient: BridgeClient,
    private val bridgeConfigStore: BridgeConfigStore,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    val recentQueries: StateFlow<List<String>> = history.recent
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val currentSong: StateFlow<Song?> = controller.currentSong

    private var searchJob: Job? = null
    private var ptSearchJob: Job? = null
    private var jobsPollJob: Job? = null
    private var scanJob: Job? = null

    init {
        bridgeConfigStore.config.onEach { cfg ->
            _state.update {
                it.copy(
                    bridgeConfigured = cfg.isConfigured,
                    useDicCoupon = cfg.useDicCoupon,
                )
            }
            if (cfg.isConfigured) {
                refreshBridgeJobs()
            } else {
                jobsPollJob?.cancel()
                _state.update { it.copy(jobs = emptyList()) }
            }
        }.launchIn(viewModelScope)

        repo.selectedMusicFolderId
            .drop(1)
            .onEach {
                val q = _state.value.query
                if (q.isNotBlank()) runSearch(q, immediate = true)
            }
            .launchIn(viewModelScope)
    }

    fun coverUrl(coverArt: String?): String? = streamPolicy.coverArtUrl(coverArt, 160)

    fun playGroup(groupIndex: Int) {
        val groups = _state.value.rankedSongs
        if (groups.isEmpty()) return
        val bestQueue = groups.map { it.best }
        controller.playQueue(bestQueue, groupIndex.coerceIn(0, bestQueue.lastIndex))
    }

    fun playSpecificSong(song: Song) {
        val bestQueue = _state.value.rankedSongs.map { it.best }
        val existingIdx = bestQueue.indexOfFirst { it.id == song.id }
        if (existingIdx >= 0) {
            controller.playQueue(bestQueue, existingIdx)
        } else {
            controller.playQueue(listOf(song), 0)
        }
    }

    fun updateQuery(raw: String) {
        _state.update {
            it.copy(
                query = raw,
                searchError = null,
                ptBusy = false,
                ptSearched = false,
                ptResults = emptyList(),
                ptRecommended = null,
                ptResolvedAlbums = emptyList(),
                ptSiteErrors = emptyMap(),
                ptError = null,
                actionBanner = null,
            )
        }
        ptSearchJob?.cancel()
        if (raw.isBlank()) {
            _state.update {
                it.copy(
                    result = SearchResult.Empty,
                    rankedSongs = emptyList(),
                    busy = false,
                    searched = false,
                    searchError = null,
                )
            }
            searchJob?.cancel()
            return
        }
        runSearch(raw, immediate = false)
    }

    /**
     * Triggers a Navidrome server scan (`startScan.view`), waits briefly for it to settle,
     * refreshes the local Room/FTS Chinese search index, and re-runs the current query.
     * Works 100% locally against Navidrome with zero bridge or external services.
     */
    fun scanAndRefresh() {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    scanning = true,
                    scanStatusText = "正在扫描曲库…",
                    actionBanner = null,
                )
            }
            val finalStatus = repo.scanAndWait(maxWaitMs = 12_000L, pollIntervalMs = 1_000L) { st ->
                val count = st.count
                val msg = if (count != null && count > 0) {
                    "正在扫描曲库（已索引 $count 首）…"
                } else {
                    "正在扫描曲库…"
                }
                _state.update { it.copy(scanStatusText = msg) }
            }
            syncTrigger.syncNow(replaceExisting = true)
            val summary = when {
                !finalStatus.supported -> "已刷新曲库索引"
                finalStatus.scanning -> "后台仍在扫库，已刷新当前结果"
                finalStatus.count != null -> "扫库完成（共 ${finalStatus.count} 首）"
                else -> "曲库扫描并刷新完成"
            }
            _state.update {
                it.copy(
                    scanning = false,
                    scanStatusText = null,
                    actionBanner = summary,
                )
            }
            val currentQuery = _state.value.query
            if (currentQuery.isNotBlank()) {
                runSearch(currentQuery, immediate = true)
            }
        }
    }

    private fun runSearch(raw: String, immediate: Boolean) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (!immediate) delay(250)
            _state.update { it.copy(busy = true, searchError = null) }
            val trimmed = raw.trim()
            // Pass appContext so full OpenCC Traditional -> Simplified dictionary loads on first search.
            val normalized = normalizer.normalize(trimmed, appContext)
            val searchable = normalizer.searchableTitle(trimmed)
            val match = FtsQuery.build(normalized)

            val (merged, serverError) = coroutineScope {
                val serverRawD = async { repo.search(trimmed) }
                val serverNormD = async {
                    if (normalized.isNotBlank() && normalized != trimmed.lowercase()) {
                        repo.search(normalized)
                    } else null
                }
                val serverSearchableD = async {
                    if (searchable.isNotBlank() &&
                        !searchable.equals(trimmed, ignoreCase = true) &&
                        !searchable.equals(normalized, ignoreCase = true)
                    ) {
                        repo.search(searchable)
                    } else null
                }
                val localFtsD = async {
                    if (match.isBlank()) emptyList()
                    else runCatching { ftsDao.searchMatch(match) }.getOrDefault(emptyList())
                }
                val localSubstrD = async {
                    searchLocalAlbumsSubstring(normalized)
                }

                val rawOutcome = serverRawD.await()
                val normOutcome = serverNormD.await()
                val searchableOutcome = serverSearchableD.await()

                val results = listOfNotNull(
                    (rawOutcome as? Outcome.Success)?.value,
                    (normOutcome as? Outcome.Success)?.value,
                    (searchableOutcome as? Outcome.Success)?.value,
                )
                val localAlbums = (localFtsD.await() + localSubstrD.await())
                    .distinctBy { it.id }
                    .map { it.toDomain() }

                val err = if (results.isEmpty()) {
                    (rawOutcome as? Outcome.Failure)?.let { it.message ?: it.error.message }
                } else null

                mergeResults(results, localAlbums) to err
            }

            // Collapse duplicate tracks across multiple Navidrome folders using full Chinese normalization.
            val ranked = SongQualityRanker.groupAndRank(merged.songs) { part ->
                normalizer.normalize(part, appContext)
            }
            _state.update {
                it.copy(
                    busy = false,
                    searched = true,
                    result = merged,
                    rankedSongs = ranked,
                    searchError = serverError,
                )
            }

            val hasResults = merged.artists.isNotEmpty() ||
                merged.albums.isNotEmpty() ||
                ranked.isNotEmpty()
            if (hasResults) history.record(trimmed)

            // Only query optional fnOS Bridge if the user explicitly configured & enabled it.
            val bridgeCfg = bridgeConfigStore.current()
            if (ranked.isEmpty() && serverError == null && bridgeCfg.isConfigured && bridgeCfg.autoSearchPtWhenMissing) {
                searchPt(trimmed)
            }
        }
    }

    /**
     * SQLite FTS4 default tokenizer splits only on whitespace/punctuation, so searching a CJK
     * substring like "杰伦" fails to match "周杰伦" in FTS4. This LIKE query covers both single
     * CJK substrings and multi-token queries ("杰伦 惠美") against the local normalized album cache.
     */
    private suspend fun searchLocalAlbumsSubstring(normalized: String): List<CachedAlbumEntity> {
        if (normalized.isBlank()) return emptyList()
        val tokens = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val seedToken = tokens.maxByOrNull { it.length } ?: return emptyList()
        val candidates = runCatching { cachedAlbumDao.searchNormalized(seedToken) }
            .getOrDefault(emptyList())
        if (tokens.size == 1) return candidates
        return candidates.filter { album ->
            val haystack = "${album.nameNormalized} ${album.artistNormalized}"
            tokens.all { tok -> haystack.contains(tok) }
        }
    }

    fun searchPt(queryOverride: String? = null) {
        val q = (queryOverride ?: _state.value.query).trim()
        if (q.isBlank()) return
        if (!bridgeConfigStore.current().isConfigured) {
            _state.update { it.copy(ptError = "尚未配置 fnOS Bridge，请先在设置中连接。") }
            return
        }
        ptSearchJob?.cancel()
        ptSearchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    ptBusy = true,
                    ptError = null,
                    ptSiteErrors = emptyMap(),
                )
            }
            when (val res = bridgeClient.search(q)) {
                is Outcome.Success -> {
                    val data = res.value
                    _state.update {
                        it.copy(
                            ptBusy = false,
                            ptSearched = true,
                            ptResults = data.results,
                            ptRecommended = data.recommended,
                            ptResolvedAlbums = data.resolvedAlbums,
                            ptSiteErrors = data.siteErrors,
                            ptError = null,
                        )
                    }
                    if (data.results.isNotEmpty()) history.record(q)
                }
                is Outcome.Failure -> {
                    _state.update {
                        it.copy(
                            ptBusy = false,
                            ptSearched = true,
                            ptError = res.message ?: res.error.message ?: "PT 搜索失败",
                        )
                    }
                }
            }
        }
    }

    fun downloadFromPt(candidate: PtTorrentCandidate) {
        val key = candidate.uniqueKey
        if (_state.value.submittingTorrentKey == key) return
        val cfg = bridgeConfigStore.current()

        viewModelScope.launch {
            _state.update { it.copy(submittingTorrentKey = key, actionBanner = null) }
            val req = PtDownloadRequest(
                siteId = candidate.siteId,
                torrentId = candidate.torrentId,
                title = candidate.title,
                query = _state.value.query.trim().ifBlank { candidate.album ?: candidate.title },
                artist = candidate.artist,
                album = candidate.album,
                useCoupon = cfg.useDicCoupon,
                downloadHint = candidate.downloadHint,
            )
            when (val res = bridgeClient.startDownload(req)) {
                is Outcome.Success -> {
                    val job = res.value
                    _state.update { st ->
                        val updatedJobs = listOf(job) + st.jobs.filterNot { it.jobId == job.jobId }
                        val note = job.couponNote?.let { " · $it" }.orEmpty()
                        st.copy(
                            submittingTorrentKey = null,
                            jobs = updatedJobs,
                            actionBanner = "已推送至 fnOS qBittorrent (${job.siteName}$note)",
                        )
                    }
                    ensurePollingJobs()
                }
                is Outcome.Failure -> {
                    _state.update {
                        it.copy(
                            submittingTorrentKey = null,
                            actionBanner = "推送下载失败：${res.message ?: res.error.message ?: "未知错误"}",
                        )
                    }
                }
            }
        }
    }

    fun playCompletedJob(job: PtDownloadJob, onPlaying: () -> Unit) {
        if (_state.value.playingJobId == job.jobId) return
        viewModelScope.launch {
            _state.update { it.copy(playingJobId = job.jobId, actionBanner = null) }
            val resolved = resolveJobPlayQueue(job)
            if (resolved != null) {
                val (songs, startIndex) = resolved
                controller.playQueue(songs, startIndex)
                _state.update { it.copy(playingJobId = null) }
                onPlaying()
            } else {
                _state.update {
                    it.copy(
                        playingJobId = null,
                        actionBanner = "曲库尚未索引到「${job.query.ifBlank { job.title }}」，请稍候几秒再试。",
                    )
                }
            }
        }
    }

    fun dismissJob(jobId: String) {
        _state.update { st -> st.copy(jobs = st.jobs.filterNot { it.jobId == jobId }) }
        viewModelScope.launch { bridgeClient.deleteJob(jobId) }
    }

    fun clearBanner() = _state.update { it.copy(actionBanner = null) }

    fun runRecent(query: String) = updateQuery(query)
    fun clearRecent() = viewModelScope.launch { history.clear() }
    fun removeRecent(query: String) = viewModelScope.launch { history.remove(query) }

    private fun refreshBridgeJobs() {
        viewModelScope.launch {
            when (val res = bridgeClient.listJobs()) {
                is Outcome.Success -> {
                    _state.update { it.copy(jobs = res.value) }
                    if (res.value.any { it.isActive }) {
                        ensurePollingJobs()
                    }
                }
                is Outcome.Failure -> Unit
            }
        }
    }

    private fun ensurePollingJobs() {
        if (jobsPollJob?.isActive == true) return
        jobsPollJob = viewModelScope.launch {
            while (isActive) {
                delay(2_500L)
                if (!bridgeConfigStore.current().isConfigured) break
                val res = bridgeClient.listJobs()
                if (res is Outcome.Success) {
                    _state.update { it.copy(jobs = res.value) }
                    if (res.value.none { it.isActive }) break
                }
            }
        }
    }

    private suspend fun resolveJobPlayQueue(job: PtDownloadJob): Pair<List<Song>, Int>? {
        job.navidromeAlbumId?.takeIf { it.isNotBlank() }?.let { albumId ->
            val albumOutcome = repo.albumSongs(albumId)
            if (albumOutcome is Outcome.Success && albumOutcome.value.songs.isNotEmpty()) {
                val tracks = albumOutcome.value.songs
                val idx = job.navidromeSongId
                    ?.let { sid -> tracks.indexOfFirst { it.id == sid } }
                    ?.takeIf { it >= 0 }
                    ?: 0
                return tracks to idx
            }
        }

        val terms = listOfNotNull(
            job.navidromeMatchTitle?.takeIf { it.isNotBlank() },
            job.query.takeIf { it.isNotBlank() },
            job.album?.takeIf { it.isNotBlank() },
            job.title.takeIf { it.isNotBlank() },
        ).distinct()

        for (term in terms) {
            val sr = (repo.search(term) as? Outcome.Success)?.value ?: continue
            if (sr.songs.isNotEmpty()) {
                val ranked = SongQualityRanker.groupAndRank(sr.songs) { part ->
                    normalizer.normalize(part, appContext)
                }.map { it.best }
                if (ranked.isNotEmpty()) return ranked to 0
            }
            val firstAlbum = sr.albums.firstOrNull()
            if (firstAlbum != null) {
                val albumOutcome = repo.albumSongs(firstAlbum.id)
                if (albumOutcome is Outcome.Success && albumOutcome.value.songs.isNotEmpty()) {
                    return albumOutcome.value.songs to 0
                }
            }
        }
        return null
    }

    private fun mergeResults(
        serverResults: List<SearchResult>,
        localAlbums: List<Album>,
    ): SearchResult {
        val artists = serverResults.flatMap { it.artists }.distinctBy { it.id }
        val albums = (serverResults.flatMap { it.albums } + localAlbums).distinctBy { it.id }
        val songs = serverResults.flatMap { it.songs }.distinctBy { it.id }
        return SearchResult(artists = artists, albums = albums, songs = songs)
    }
}

data class SearchState(
    val query: String = "",
    val busy: Boolean = false,
    val searched: Boolean = false,
    val searchError: String? = null,
    val scanning: Boolean = false,
    val scanStatusText: String? = null,
    val result: SearchResult = SearchResult.Empty,
    val rankedSongs: List<RankedSongGroup> = emptyList(),
    // Optional fnOS Bridge (inactive unless explicitly enabled by user)
    val bridgeConfigured: Boolean = false,
    val useDicCoupon: Boolean = true,
    val ptBusy: Boolean = false,
    val ptSearched: Boolean = false,
    val ptResolvedAlbums: List<String> = emptyList(),
    val ptRecommended: PtTorrentCandidate? = null,
    val ptResults: List<PtTorrentCandidate> = emptyList(),
    val ptSiteErrors: Map<String, String> = emptyMap(),
    val ptError: String? = null,
    val submittingTorrentKey: String? = null,
    val jobs: List<PtDownloadJob> = emptyList(),
    val playingJobId: String? = null,
    val actionBanner: String? = null,
)

private fun CachedAlbumEntity.toDomain(): Album = Album(
    id = id,
    name = name,
    artist = artist,
    artistId = artistId,
    year = year,
    coverArt = coverArt,
    songCount = songCount,
    duration = duration,
    starred = starred,
)
