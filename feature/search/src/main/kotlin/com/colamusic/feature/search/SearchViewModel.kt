package com.colamusic.feature.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.DefaultDispatcher
import com.colamusic.core.common.IoDispatcher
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
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.network.scanAndWait
import com.colamusic.core.player.PlayerController
import com.colamusic.core.player.StreamPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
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
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    val recentQueries: StateFlow<List<String>> = history.recent
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val currentSong: StateFlow<Song?> = controller.currentSong

    private val searchTokenGen = AtomicLong(0L)
    private var localSearchJob: Job? = null
    private var remoteSearchJob: Job? = null
    private var ptSearchJob: Job? = null
    private var scanJob: Job? = null

    init {
        bridgeConfigStore.config.onEach { cfg ->
            _state.update { it.copy(bridgeConfigured = cfg.isConfigured) }
        }.launchIn(viewModelScope)

        repo.selectedMusicFolderId
            .drop(1)
            .onEach {
                val q = _state.value.query
                if (q.isNotBlank()) runSearch(q, immediateRemote = true)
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
        val token = searchTokenGen.incrementAndGet()
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        ptSearchJob?.cancel()

        if (raw.isBlank()) {
            _state.update {
                it.copy(
                    query = raw,
                    localBusy = false,
                    remoteBusy = false,
                    searched = false,
                    searchError = null,
                    suggestedAlternateQuery = null,
                    localAlbums = emptyList(),
                    remoteResult = SearchResult.Empty,
                    result = SearchResult.Empty,
                    rankedSongs = emptyList(),
                    ptPanelOpen = false,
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
            return
        }

        _state.update {
            it.copy(
                query = raw,
                localBusy = true,
                remoteBusy = true,
                searched = false,
                searchError = null,
                suggestedAlternateQuery = null,
                localAlbums = emptyList(),
                remoteResult = SearchResult.Empty,
                result = SearchResult.Empty,
                rankedSongs = emptyList(),
                ptPanelOpen = false,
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
        launchProgressiveSearch(raw, token, immediateRemote = false)
    }

    /**
     * Explicit user-initiated search for a suggested normalized/simplified query (e.g.
     * Traditional → Simplified Chinese). Never auto-fired.
     */
    fun applySuggestedQuery(suggested: String) {
        if (suggested.isBlank()) return
        val token = searchTokenGen.incrementAndGet()
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        ptSearchJob?.cancel()
        _state.update {
            it.copy(
                query = suggested,
                localBusy = true,
                remoteBusy = true,
                searched = false,
                searchError = null,
                suggestedAlternateQuery = null,
                localAlbums = emptyList(),
                remoteResult = SearchResult.Empty,
                result = SearchResult.Empty,
                rankedSongs = emptyList(),
                ptPanelOpen = false,
                ptBusy = false,
                ptSearched = false,
                ptResults = emptyList(),
                ptRecommended = null,
                ptResolvedAlbums = emptyList(),
                ptSiteErrors = emptyMap(),
                ptError = null,
            )
        }
        launchProgressiveSearch(suggested, token, immediateRemote = true)
    }

    /**
     * Refreshes already-owned files newly added to the Navidrome server:
     * triggers `startScan.view`, waits briefly for scan completion, re-syncs
     * the local Room/FTS cache, and re-runs the current query if non-blank.
     */
    fun scanAndRefresh() {
        if (scanJob?.isActive == true) return
        scanJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    scanning = true,
                    scanStatusText = "正在扫描服务器新导入曲库…",
                    actionBanner = null,
                )
            }
            val finalStatus = withContext(ioDispatcher) {
                repo.scanAndWait(maxWaitMs = 12_000L, pollIntervalMs = 1_000L) { st ->
                    val count = st.count
                    val msg = if (count != null && count > 0) {
                        "正在扫描曲库（已索引 $count 首）…"
                    } else {
                        "正在扫描曲库…"
                    }
                    _state.update { it.copy(scanStatusText = msg) }
                }
            }
            syncTrigger.syncNow(replaceExisting = true)
            val summary = when {
                !finalStatus.supported -> "已刷新曲库索引"
                finalStatus.scanning -> "服务器仍在后台扫库，已刷新当前结果"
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
                runSearch(currentQuery, immediateRemote = true)
            }
        }
    }

    /**
     * Explicit user-triggered PT metadata search (metadata only — never auto-runs and
     * never initiates downloads/acquisition). If the optional fnOS Bridge service is not
     * configured or unreachable, surfaces clear status and Settings navigation.
     */
    fun searchPt() {
        val q = _state.value.query.trim()
        val token = searchTokenGen.get()
        ptSearchJob?.cancel()

        if (q.isBlank()) {
            _state.update {
                it.copy(
                    ptPanelOpen = true,
                    ptBusy = false,
                    ptSearched = false,
                    ptError = "请先输入歌曲、歌手或专辑关键词，再点击「PT 搜索」。",
                )
            }
            return
        }

        if (!bridgeConfigStore.current().isConfigured) {
            _state.update {
                it.copy(
                    ptPanelOpen = true,
                    ptBusy = false,
                    ptSearched = false,
                    ptResults = emptyList(),
                    ptRecommended = null,
                    ptResolvedAlbums = emptyList(),
                    ptSiteErrors = emptyMap(),
                    ptError = null,
                )
            }
            return
        }

        ptSearchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    ptPanelOpen = true,
                    ptBusy = true,
                    ptError = null,
                    ptSiteErrors = emptyMap(),
                )
            }
            val outcome = withContext(ioDispatcher) { bridgeClient.search(q) }
            if (token != searchTokenGen.get()) return@launch

            when (outcome) {
                is Outcome.Success -> {
                    val data = outcome.value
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
                            ptError = outcome.message ?: outcome.error.message ?: "PT 元数据服务暂时不可用",
                        )
                    }
                }
            }
        }
    }

    fun dismissPtPanel() {
        ptSearchJob?.cancel()
        _state.update { it.copy(ptPanelOpen = false, ptBusy = false) }
    }

    fun clearBanner() = _state.update { it.copy(actionBanner = null) }

    fun runRecent(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val token = searchTokenGen.incrementAndGet()
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        ptSearchJob?.cancel()
        _state.update {
            it.copy(
                query = trimmed,
                localBusy = true,
                remoteBusy = true,
                searched = false,
                searchError = null,
                suggestedAlternateQuery = null,
                localAlbums = emptyList(),
                remoteResult = SearchResult.Empty,
                result = SearchResult.Empty,
                rankedSongs = emptyList(),
                ptPanelOpen = false,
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
        launchProgressiveSearch(trimmed, token, immediateRemote = true)
    }

    fun clearRecent() = viewModelScope.launch { history.clear() }
    fun removeRecent(query: String) = viewModelScope.launch { history.remove(query) }

    private fun runSearch(raw: String, immediateRemote: Boolean) {
        val token = searchTokenGen.incrementAndGet()
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        ptSearchJob?.cancel()
        _state.update {
            it.copy(
                localBusy = true,
                remoteBusy = true,
                searched = false,
                searchError = null,
            )
        }
        launchProgressiveSearch(raw, token, immediateRemote = immediateRemote)
    }

    /**
     * Runs local Room cache and primary Navidrome `search3` as independent, non-blocking tracks:
     *   1. Local cache runs immediately (no remote debounce) on IO/Default and displays cached
     *      albums right away.
     *   2. Primary Navidrome search is debounced (remote only) and fires a SINGLE `repo.search`
     *      call; song quality ranking & deduplication run off-main on [defaultDispatcher].
     *   3. Secondary lookups (variant queries, PT metadata) NEVER block and NEVER auto-run.
     */
    private fun launchProgressiveSearch(raw: String, token: Long, immediateRemote: Boolean) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return

        // Track 1: Prompt local Room cache (NO debounce, off-main normalization + IO query)
        localSearchJob = viewModelScope.launch {
            try {
                val (normalized, match, altSuggestion) = withContext(defaultDispatcher) {
                    val norm = normalizer.normalize(trimmed, appContext)
                    val fts = FtsQuery.build(norm)
                    val searchable = normalizer.searchableTitle(trimmed)
                    val alt = when {
                        norm.isNotBlank() && !norm.equals(trimmed, ignoreCase = true) -> norm
                        searchable.isNotBlank() && !searchable.equals(trimmed, ignoreCase = true) -> searchable
                        else -> null
                    }
                    Triple(norm, fts, alt)
                }
                if (token != searchTokenGen.get()) return@launch

                val localEntities = withContext(ioDispatcher) {
                    val ftsRows = if (match.isBlank()) emptyList()
                    else runCatching { ftsDao.searchMatch(match) }.getOrDefault(emptyList())
                    val substrRows = searchLocalAlbumsSubstring(normalized)
                    if (substrRows.isEmpty()) ftsRows else (ftsRows + substrRows)
                }
                if (token != searchTokenGen.get()) return@launch

                val localAlbums = withContext(defaultDispatcher) {
                    localEntities.distinctBy { it.id }.map { it.toDomain() }
                }
                if (token != searchTokenGen.get()) return@launch

                _state.update { cur ->
                    val mergedAlbums = mergeAlbums(cur.remoteResult.albums, localAlbums)
                    cur.copy(
                        localBusy = false,
                        localAlbums = localAlbums,
                        suggestedAlternateQuery = altSuggestion,
                        result = cur.remoteResult.copy(albums = mergedAlbums),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (token == searchTokenGen.get()) {
                    _state.update { it.copy(localBusy = false) }
                }
            }
        }

        // Track 2: Debounced primary Navidrome search (single remote query, off-main ranking)
        remoteSearchJob = viewModelScope.launch {
            try {
                if (!immediateRemote) delay(REMOTE_DEBOUNCE_MS)
                if (token != searchTokenGen.get()) return@launch

                val outcome = withContext(ioDispatcher) { repo.search(trimmed) }
                if (token != searchTokenGen.get()) return@launch

                when (outcome) {
                    is Outcome.Success -> {
                        val remote = outcome.value
                        val ranked = withContext(defaultDispatcher) {
                            rankSongsOffMain(remote.songs)
                        }
                        if (token != searchTokenGen.get()) return@launch

                        var hasAnyHits = false
                        _state.update { cur ->
                            val mergedAlbums = mergeAlbums(remote.albums, cur.localAlbums)
                            val merged = remote.copy(albums = mergedAlbums)
                            hasAnyHits = merged.artists.isNotEmpty() ||
                                merged.albums.isNotEmpty() ||
                                ranked.isNotEmpty()
                            cur.copy(
                                remoteBusy = false,
                                searched = true,
                                searchError = null,
                                remoteResult = remote,
                                result = merged,
                                rankedSongs = ranked,
                            )
                        }
                        if (hasAnyHits) history.record(trimmed)
                    }
                    is Outcome.Failure -> {
                        val errMsg = outcome.message ?: outcome.error.message ?: "搜索失败"
                        _state.update { cur ->
                            cur.copy(
                                remoteBusy = false,
                                searched = true,
                                searchError = errMsg,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token == searchTokenGen.get()) {
                    _state.update { cur ->
                        cur.copy(
                            remoteBusy = false,
                            searched = true,
                            searchError = e.message ?: "搜索失败",
                        )
                    }
                }
            }
        }
    }

    private fun rankSongsOffMain(songs: List<Song>): List<RankedSongGroup> {
        if (songs.isEmpty()) return emptyList()
        // Memoize normalization per search batch to avoid repeated regex/OpenCC work on large libraries.
        val normCache = HashMap<String, String>(songs.size * 2)
        return SongQualityRanker.groupAndRank(songs) { part ->
            if (part.isEmpty()) "" else normCache.getOrPut(part) { normalizer.normalize(part, appContext) }
        }
    }

    private fun mergeAlbums(remoteAlbums: List<Album>, localAlbums: List<Album>): List<Album> {
        if (localAlbums.isEmpty()) return remoteAlbums
        if (remoteAlbums.isEmpty()) return localAlbums
        val seen = HashSet<String>(remoteAlbums.size + localAlbums.size)
        val out = ArrayList<Album>(remoteAlbums.size + localAlbums.size)
        for (a in remoteAlbums) if (seen.add(a.id)) out.add(a)
        for (a in localAlbums) if (seen.add(a.id)) out.add(a)
        return out
    }

    /**
     * SQLite FTS4 default tokenizer splits only on whitespace/punctuation, so CJK substrings
     * like "杰伦" miss "周杰伦" in FTS4. This LIKE query covers single and multi-token CJK substrings.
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

    companion object {
        internal const val REMOTE_DEBOUNCE_MS = 250L
    }
}

data class SearchState(
    val query: String = "",
    val localBusy: Boolean = false,
    val remoteBusy: Boolean = false,
    val searched: Boolean = false,
    val searchError: String? = null,
    val suggestedAlternateQuery: String? = null,
    val scanning: Boolean = false,
    val scanStatusText: String? = null,
    val localAlbums: List<Album> = emptyList(),
    val remoteResult: SearchResult = SearchResult.Empty,
    val result: SearchResult = SearchResult.Empty,
    val rankedSongs: List<RankedSongGroup> = emptyList(),
    // Explicit manual PT metadata search only (never auto-runs, metadata only)
    val bridgeConfigured: Boolean = false,
    val ptPanelOpen: Boolean = false,
    val ptBusy: Boolean = false,
    val ptSearched: Boolean = false,
    val ptResolvedAlbums: List<String> = emptyList(),
    val ptRecommended: PtTorrentCandidate? = null,
    val ptResults: List<PtTorrentCandidate> = emptyList(),
    val ptSiteErrors: Map<String, String> = emptyMap(),
    val ptError: String? = null,
    val actionBanner: String? = null,
) {
    val busy: Boolean get() = localBusy || remoteBusy
}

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
