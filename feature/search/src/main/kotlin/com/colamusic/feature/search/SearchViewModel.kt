package com.colamusic.feature.search

import android.content.Context
import android.net.Uri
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
import com.colamusic.core.network.bridge.BridgeSiteStatus
import com.colamusic.core.network.bridge.ColaJob
import com.colamusic.core.network.bridge.ColaTrackRef
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.network.bridge.StagedTorrentFile
import com.colamusic.core.network.bridge.TorrentFileReader
import com.colamusic.core.network.bridge.TorrentHandoffBatch
import com.colamusic.core.network.bridge.TorrentHandoffInbox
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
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
    private val torrentHandoffInbox: TorrentHandoffInbox,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    val recentQueries: StateFlow<List<String>> = history.recent
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val rememberHistory: StateFlow<Boolean> = history.rememberHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val currentSong: StateFlow<Song?> = controller.currentSong

    private val searchTokenGen = AtomicLong(0L)
    private val historyMutationGen = AtomicLong(0L)
    private var localSearchJob: Job? = null
    private var remoteSearchJob: Job? = null
    private var ptSearchJob: Job? = null
    private var scanJob: Job? = null
    private var autoIndexScanJob: Job? = null
    private val autoScannedIndexingJobIds = HashSet<String>()
    private var autoIndexScanDisabled = false
    private var autoIndexScanFailures = 0
    private var bridgeRefreshJob: Job? = null
    private var submitJob: Job? = null
    private var capabilitiesLoaded = false

    init {
        bridgeConfigStore.config.onEach { cfg ->
            _state.update { cur ->
                if (cfg.isConfigured) {
                    cur.copy(bridgeConfigured = true)
                } else {
                    capabilitiesLoaded = false
                    autoIndexScanJob?.cancel()
                    autoIndexScanJob = null
                    autoScannedIndexingJobIds.clear()
                    autoIndexScanDisabled = false
                    autoIndexScanFailures = 0
                    cur.copy(
                        bridgeConfigured = false,
                        bridgeManualImport = false,
                        bridgeSelectedDownload = false,
                        bridgeMusicDestination = null,
                        bridgeSites = emptyMap(),
                        dicFlTokens = null,
                        bridgeDicPhoneOnly = false,
                        bridgeDicAuthFailed = false,
                        bridgeMteamAuthFailed = false,
                        selectedQueue = emptyList(),
                        confirmingSelectedQueue = false,
                        pendingSingleDownload = null,
                        pendingTorrentImports = emptyList(),
                        colaJobs = emptyList(),
                        colaJobsError = null,
                        lastBatchSummary = null,
                    )
                }
            }
        }.launchIn(viewModelScope)

        torrentHandoffInbox.pending
            .filterNotNull()
            .onEach { batch -> handleIncomingTorrentHandoff(batch) }
            .launchIn(viewModelScope)

        repo.selectedMusicFolderId
            .drop(1)
            .onEach {
                val q = _state.value.query
                if (q.isNotBlank()) runSearch(q, immediateRemote = true)
            }
            .launchIn(viewModelScope)
    }

    private fun handleIncomingTorrentHandoff(batch: TorrentHandoffBatch) {
        torrentHandoffInbox.consume(batch.id)
        viewModelScope.launch {
            if (!bridgeConfigStore.current().isConfigured) {
                _state.update {
                    it.copy(
                        ptPanelOpen = true,
                        pendingTorrentImports = emptyList(),
                        fnosActionError = "请先在设置中连接服务端，再导入已选种子文件",
                    )
                }
                return@launch
            }
            if (!capabilitiesLoaded) {
                fetchCapabilitiesInternal()
            }
            if (!_state.value.bridgeManualImport) {
                _state.update {
                    it.copy(
                        ptPanelOpen = true,
                        pendingTorrentImports = emptyList(),
                        fnosActionError = "当前服务端暂未启用文件导入",
                    )
                }
                return@launch
            }
            _state.update { cur ->
                cur.copy(
                    ptPanelOpen = true,
                    pendingTorrentImports = batch.files,
                    fnosActionError = batch.errors.takeIf { it.isNotEmpty() }?.joinToString("；"),
                )
            }
        }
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
        cancelActiveSearches()

        if (raw.isBlank()) {
            _state.update { resetState(it, query = raw, localBusy = false, remoteBusy = false) }
            return
        }

        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update { resetState(it, query = raw, localBusy = !scopedFolder, remoteBusy = true) }
        launchProgressiveSearch(raw, token, immediateLocal = false, immediateRemote = false, scopedFolder = scopedFolder)
    }

    /**
     * Explicit user-initiated search for a suggested normalized/simplified query (e.g.
     * Traditional → Simplified Chinese). Never auto-fired.
     */
    fun applySuggestedQuery(suggested: String) {
        if (suggested.isBlank()) return
        val token = searchTokenGen.incrementAndGet()
        cancelActiveSearches()
        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update {
            resetState(it, query = suggested, localBusy = !scopedFolder, remoteBusy = true)
                .copy(historyExpanded = false)
        }
        launchProgressiveSearch(suggested, token, immediateLocal = true, immediateRemote = true, scopedFolder = scopedFolder)
    }

    /**
     * Refreshes already-owned files newly added to the Navidrome server:
     * triggers `startScan.view`, waits briefly for scan completion, re-syncs
     * the local Room/FTS cache, and re-runs the current query if non-blank.
     */
    fun scanAndRefresh() {
        if (scanJob?.isActive == true) return
        autoIndexScanJob?.cancel()
        autoIndexScanJob = null
        autoIndexScanDisabled = false
        autoIndexScanFailures = 0
        autoScannedIndexingJobIds.addAll(currentVisibleIndexingJobIds())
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
            if (bridgeConfigStore.current().isConfigured && _state.value.colaJobs.isNotEmpty()) {
                refreshColaJobs(silentNotSupported = true)
            }
        }
    }

    /**
     * Refreshes Bridge capability flags (`manual_import`, `selected_download`) and current fnOS
     * task list (`GET /api/v1/cola/jobs`). Never transmits any search query or typed words.
     */
    fun refreshBridgeCapabilitiesAndJobs(includeJobs: Boolean = true) {
        if (!bridgeConfigStore.current().isConfigured) return
        bridgeRefreshJob?.cancel()
        bridgeRefreshJob = viewModelScope.launch {
            fetchCapabilitiesInternal()
            if (includeJobs) {
                refreshColaJobsInternal(silentNotSupported = true)
            }
        }
    }

    private suspend fun fetchCapabilitiesInternal() {
        when (val statusOut = withContext(ioDispatcher) { bridgeClient.status() }) {
            is Outcome.Success -> {
                capabilitiesLoaded = true
                val st = statusOut.value
                val siteMap = LinkedHashMap<String, BridgeSiteStatus>(st.sites.size)
                for (site in st.sites) {
                    val normId = SourceFilter.normalizeSiteId(site.id) ?: continue
                    val existing = siteMap[normId]
                    val cleanName = SourceFilter.resolveDisplayName(normId, site.name)
                    if (existing == null) {
                        siteMap[normId] = site.copy(id = normId, name = cleanName)
                    } else if (existing.name == normId && cleanName != normId) {
                        siteMap[normId] = existing.copy(name = cleanName)
                    }
                }
                val dicSite = siteMap[SourceFilter.DIC_ID]
                val dicPhoneOnly = dicSite?.isPhoneOnly == true
                val dicFailed = dicSite != null && !dicSite.ok && !dicPhoneOnly
                val mteamFailed = siteMap[SourceFilter.MTEAM_ID]?.let { !it.ok && !it.isPhoneOnly } ?: false
                _state.update { cur ->
                    val updated = cur.copy(
                        bridgeManualImport = st.manualImport,
                        bridgeSelectedDownload = st.selectedDownload,
                        bridgeMusicDestination = st.resolvedMusicDestination,
                        bridgeSites = siteMap,
                        dicFlTokens = dicSite?.flTokens,
                        bridgeDicPhoneOnly = dicPhoneOnly,
                        bridgeDicAuthFailed = dicFailed,
                        bridgeMteamAuthFailed = mteamFailed,
                    )
                    updated.copy(
                        selectedSourceFilter = reconcileSelectedFilter(
                            current = updated.selectedSourceFilter,
                            available = updated.availableSourceFilters,
                        ),
                    )
                }
            }
            is Outcome.Failure -> {
                // Keep existing capabilities on transient failure; explicit actions show status.
            }
        }
    }

    /**
     * Explicit user-triggered extended search (one network call serves all configured providers).
     * Preserves server rank, reconciles stale `selection_id` tokens for existing manually selected
     * items across global and per-site results without duplicating, and never auto-selects any
     * release. Records history deliberately only if no history delete/clear occurred while in flight.
     */
    fun searchPt() {
        val q = _state.value.query.trim()
        val token = searchTokenGen.get()
        val histGen = historyMutationGen.get()
        val histEpoch = history.currentEpoch()
        ptSearchJob?.cancel()

        if (q.isBlank()) {
            _state.update {
                it.copy(
                    ptPanelOpen = true,
                    ptBusy = false,
                    ptSearched = false,
                    ptError = "请先输入歌曲、歌手或专辑关键词，再搜索更多音源。",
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
                    ptSiteResults = emptyMap(),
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
                    ptShowAllResults = false,
                    historyExpanded = false,
                    ptError = null,
                    ptSiteErrors = emptyMap(),
                )
            }
            if (!capabilitiesLoaded) {
                fetchCapabilitiesInternal()
                if (token != searchTokenGen.get()) return@launch
            }
            val outcome = withContext(ioDispatcher) { bridgeClient.search(q) }
            if (token != searchTokenGen.get()) return@launch

            when (outcome) {
                is Outcome.Success -> {
                    val data = outcome.value
                    val resolvedPerSite = data.resolvedSiteResults()
                    val canSelect = _state.value.bridgeSelectedDownload
                    _state.update { cur ->
                        val nextQueue = if (canSelect) {
                            reconcileSelectionQueue(
                                existing = cur.selectedQueue,
                                freshResults = data.results,
                                freshSiteResults = resolvedPerSite,
                                query = q,
                            )
                        } else {
                            cur.selectedQueue
                        }
                        val nextPendingSingle = if (canSelect && cur.pendingSingleDownload != null) {
                            reconcileSelectionQueue(
                                existing = listOf(cur.pendingSingleDownload),
                                freshResults = data.results,
                                freshSiteResults = resolvedPerSite,
                                query = q,
                            ).firstOrNull()
                        } else {
                            cur.pendingSingleDownload
                        }
                        val updated = cur.copy(
                            ptBusy = false,
                            ptSearched = true,
                            ptResults = data.results, // Preserve server rank strictly
                            ptSiteResults = resolvedPerSite,
                            ptRecommended = data.recommended,
                            ptResolvedAlbums = data.resolvedAlbums,
                            ptSiteErrors = data.siteErrors,
                            ptError = null,
                            selectedQueue = nextQueue,
                            pendingSingleDownload = nextPendingSingle,
                        )
                        updated.copy(
                            selectedSourceFilter = reconcileSelectedFilter(
                                current = updated.selectedSourceFilter,
                                available = updated.availableSourceFilters,
                            ),
                        )
                    }
                    val hasAnyProviderHit = data.results.isNotEmpty() || resolvedPerSite.values.any { it.isNotEmpty() }
                    if (hasAnyProviderHit && histGen == historyMutationGen.get()) {
                        history.record(q, expectedEpoch = histEpoch)
                    }
                }
                is Outcome.Failure -> {
                    _state.update {
                        it.copy(
                            ptBusy = false,
                            ptSearched = true,
                            ptError = outcome.message ?: outcome.error.message ?: "扩展音源服务暂时不可用",
                        )
                    }
                }
            }
        }
    }

    /** Switches provider tab locally with ZERO network calls and NEVER auto-queues another release. */
    fun selectSourceFilter(filter: SourceFilter) {
        _state.update { cur ->
            val resolved = reconcileSelectedFilter(filter, cur.availableSourceFilters)
            cur.copy(selectedSourceFilter = resolved, ptShowAllResults = false)
        }
    }

    fun dismissPtPanel() {
        ptSearchJob?.cancel()
        _state.update { it.copy(ptPanelOpen = false, ptBusy = false) }
    }

    fun toggleShowAllPtResults() {
        _state.update { it.copy(ptShowAllResults = !it.ptShowAllResults) }
    }

    /**
     * Toggles a PT candidate in the cross-search selection list.
     * Strictly requires `bridgeSelectedDownload == true` AND a non-blank opaque `selection_id`.
     * Matches by stable release identity as well as `selection_id` so re-searching after a
     * backend restart never creates duplicates.
     */
    fun togglePtSelection(candidate: PtTorrentCandidate) {
        val cur = _state.value
        val sid = candidate.selectionId?.trim()
        if (!cur.bridgeSelectedDownload || sid.isNullOrBlank()) return
        val rKey = candidate.stableReleaseKey
        _state.update { state ->
            val exists = state.selectedQueue.any { it.selectionId == sid || it.releaseKey == rKey }
            val next = if (exists) {
                state.selectedQueue.filterNot { it.selectionId == sid || it.releaseKey == rKey }
            } else {
                state.selectedQueue + candidate.toSelectedItem(state.query.trim())
            }
            state.copy(selectedQueue = next, fnosActionError = null)
        }
    }

    /** Toggles DIC freeleech token opt-in for an eligible DIC item inside single or batch confirmation. */
    fun toggleSelectedItemCoupon(selectionId: String) {
        _state.update { cur ->
            val nextQueue = cur.selectedQueue.map { item ->
                if (item.selectionId == selectionId && item.canToggleCoupon) {
                    item.copy(useCoupon = !item.useCoupon, lastError = null, failureKind = null)
                } else {
                    item
                }
            }
            val nextSingle = cur.pendingSingleDownload?.let { single ->
                if (single.selectionId == selectionId && single.canToggleCoupon) {
                    single.copy(useCoupon = !single.useCoupon, lastError = null, failureKind = null)
                } else {
                    single
                }
            }
            cur.copy(selectedQueue = nextQueue, pendingSingleDownload = nextSingle)
        }
    }

    fun removeSelectedItem(selectionId: String) {
        _state.update { cur ->
            val next = cur.selectedQueue.filterNot { it.selectionId == selectionId }
            cur.copy(
                selectedQueue = next,
                confirmingSelectedQueue = if (next.isEmpty()) false else cur.confirmingSelectedQueue,
            )
        }
    }

    fun clearFailedSelections() {
        _state.update { cur ->
            val next = cur.selectedQueue.filter { it.lastError == null }
            cur.copy(
                selectedQueue = next,
                confirmingSelectedQueue = if (next.isEmpty()) false else cur.confirmingSelectedQueue,
                lastBatchSummary = null,
            )
        }
    }

    fun clearSelectedQueue() {
        _state.update {
            it.copy(
                selectedQueue = emptyList(),
                confirmingSelectedQueue = false,
                lastBatchSummary = null,
            )
        }
    }

    /** Re-runs extended search for an expired selection so its `selection_id` refreshes in place. */
    fun refreshExpiredSelection(item: SelectedPtItem) {
        val targetQuery = item.searchQuery.trim().ifEmpty { item.title.trim() }
        if (targetQuery.isEmpty()) return
        _state.update {
            it.copy(
                confirmingSelectedQueue = false,
                pendingSingleDownload = null,
                query = targetQuery,
            )
        }
        searchPt()
    }

    /** Opens the single explicit Chinese confirmation dialog for the manually collected selection(s). */
    fun requestConfirmSelectedQueue() {
        val cur = _state.value
        if (!cur.bridgeSelectedDownload || cur.selectedQueue.isEmpty() || cur.selectedSubmitBusy) return
        _state.update {
            it.copy(
                pendingSingleDownload = null,
                confirmingSelectedQueue = true,
                fnosActionError = null,
            )
        }
    }

    /**
     * Explicit single-item download action gated by its own confirmation dialog.
     * NEVER mutates or silently submits previously selected unrelated items in [SearchState.selectedQueue].
     */
    fun requestSingleSelectDownload(candidate: PtTorrentCandidate) {
        val cur = _state.value
        val sid = candidate.selectionId?.trim()
        if (!cur.bridgeSelectedDownload || sid.isNullOrBlank() || cur.selectedSubmitBusy) return
        val rKey = candidate.stableReleaseKey
        _state.update { state ->
            val freshItem = candidate.toSelectedItem(state.query.trim())
            val existing = state.selectedQueue.firstOrNull { it.selectionId == sid || it.releaseKey == rKey }
            val prepared = if (existing != null && freshItem.canToggleCoupon) {
                freshItem.copy(useCoupon = existing.useCoupon)
            } else {
                freshItem
            }
            state.copy(
                pendingSingleDownload = prepared,
                confirmingSelectedQueue = false,
                fnosActionError = null,
            )
        }
    }

    fun dismissConfirmSingleDownload() {
        _state.update { it.copy(pendingSingleDownload = null) }
    }

    /**
     * Submits ONLY the single item in [SearchState.pendingSingleDownload] after explicit user
     * confirmation. Never submits unrelated checked items in [SearchState.selectedQueue].
     * No retries and no silent regular fallback on coupon failure.
     */
    fun confirmSingleDownload() {
        val cur = _state.value
        val item = cur.pendingSingleDownload
        if (!cur.bridgeSelectedDownload || item == null || submitJob?.isActive == true) {
            _state.update { it.copy(pendingSingleDownload = null) }
            return
        }
        submitJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    pendingSingleDownload = null,
                    selectedSubmitBusy = true,
                    submitProgress = BatchSubmitProgress(1, 1, item.title),
                    fnosActionError = null,
                    lastBatchSummary = null,
                )
            }
            val usedCoupon = item.canToggleCoupon && item.useCoupon
            val outcome = withContext(ioDispatcher) {
                if (usedCoupon) {
                    bridgeClient.selectDownloadWithCoupon(item.selectionId)
                } else {
                    bridgeClient.selectDownload(item.selectionId)
                }
            }
            when (outcome) {
                is Outcome.Success -> {
                    val job = outcome.value
                    val banner = if (job.isReady) {
                        "已就绪（共 1 项），可直接搜索播放"
                    } else {
                        buildBatchBanner(succeeded = 1, failed = 0, actionVerb = "提交")
                    }
                    _state.update { state ->
                        val nextQueue = state.selectedQueue.filterNot {
                            it.selectionId == item.selectionId || it.releaseKey == item.releaseKey
                        }
                        state.copy(
                            selectedSubmitBusy = false,
                            submitProgress = null,
                            selectedQueue = nextQueue,
                            colaJobs = upsertColaJob(state.colaJobs, job),
                            dismissedColaJobIds = state.dismissedColaJobIds - job.id,
                            lastBatchSummary = BatchSubmitSummary(succeededNames = listOf(item.title), failures = emptyList()),
                            colaTasksOpen = if (!job.isReady) true else state.colaTasksOpen,
                            actionBanner = banner,
                            fnosActionError = null,
                        )
                    }
                }
                is Outcome.Failure -> {
                    val reason = outcome.message ?: outcome.error.message ?: "提交失败"
                    val kind = classifyDownloadFailure(reason, usedCoupon = usedCoupon)
                    val failedItem = item.copy(lastError = reason, failureKind = kind)
                    _state.update { state ->
                        state.copy(
                            selectedSubmitBusy = false,
                            submitProgress = null,
                            pendingSingleDownload = failedItem,
                            lastBatchSummary = BatchSubmitSummary(
                                succeededNames = emptyList(),
                                failures = listOf(item.title to reason),
                            ),
                            fnosActionError = null,
                        )
                    }
                }
            }
        }
    }

    fun dismissConfirmSelectedQueue() {
        _state.update { it.copy(confirmingSelectedQueue = false) }
    }

    /**
     * Sequentially submits each selected `selection_id` via `POST /api/v1/cola/select`
     * after ONE explicit user confirmation.
     * - Confirmed eligible DIC items with `useCoupon == true` call [BridgeClient.selectDownloadWithCoupon]
     *   (`{"selection_id":"...","use_coupon":true}`).
     * - All other items call [BridgeClient.selectDownload] (`{"selection_id":"..."}`).
     * - No retries and no silent regular fallback if a coupon/token fails.
     * - Immediately removes each succeeded item so completed items are never repeated, and
     *   attaches structured per-item failure reasons/recovery hints onto any failed item.
     */
    fun confirmSubmitSelectedQueue() {
        val cur = _state.value
        if (!cur.bridgeSelectedDownload || cur.selectedQueue.isEmpty() || submitJob?.isActive == true) {
            _state.update { it.copy(confirmingSelectedQueue = false) }
            return
        }
        val toSubmit = cur.selectedQueue.toList()
        submitJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    confirmingSelectedQueue = false,
                    selectedSubmitBusy = true,
                    submitProgress = BatchSubmitProgress(1, toSubmit.size, toSubmit.first().title),
                    fnosActionError = null,
                    lastBatchSummary = null,
                )
            }
            val succeeded = mutableListOf<String>()
            val failures = mutableListOf<Pair<String, String>>()
            var anyActiveOrErrorSubmitted = false
            var anyImmediateReady = false

            toSubmit.forEachIndexed { idx, item ->
                _state.update { state ->
                    state.copy(submitProgress = BatchSubmitProgress(idx + 1, toSubmit.size, item.title))
                }
                val usedCoupon = item.canToggleCoupon && item.useCoupon
                val outcome = withContext(ioDispatcher) {
                    if (usedCoupon) {
                        bridgeClient.selectDownloadWithCoupon(item.selectionId)
                    } else {
                        bridgeClient.selectDownload(item.selectionId)
                    }
                }
                when (outcome) {
                    is Outcome.Success -> {
                        val job = outcome.value
                        succeeded.add(item.title)
                        if (job.isReady) {
                            anyImmediateReady = true
                        } else {
                            anyActiveOrErrorSubmitted = true
                        }
                        _state.update { state ->
                            state.copy(
                                selectedQueue = state.selectedQueue.filterNot { it.selectionId == item.selectionId },
                                colaJobs = upsertColaJob(state.colaJobs, job),
                                dismissedColaJobIds = state.dismissedColaJobIds - job.id,
                            )
                        }
                    }
                    is Outcome.Failure -> {
                        val reason = outcome.message ?: outcome.error.message ?: "提交失败"
                        val kind = classifyDownloadFailure(reason, usedCoupon = usedCoupon)
                        failures.add(item.title to reason)
                        _state.update { state ->
                            state.copy(
                                selectedQueue = state.selectedQueue.map { existing ->
                                    if (existing.selectionId == item.selectionId) {
                                        existing.copy(lastError = reason, failureKind = kind)
                                    } else {
                                        existing
                                    }
                                },
                            )
                        }
                    }
                }
            }

            val summary = BatchSubmitSummary(succeededNames = succeeded, failures = failures)
            val banner = when {
                succeeded.isNotEmpty() && !anyActiveOrErrorSubmitted && anyImmediateReady && failures.isEmpty() ->
                    "已就绪（共 ${succeeded.size} 项），可直接搜索播放"
                succeeded.isNotEmpty() ->
                    buildBatchBanner(succeeded.size, failures.size, actionVerb = "提交")
                else -> null
            }
            _state.update { state ->
                state.copy(
                    selectedSubmitBusy = false,
                    submitProgress = null,
                    lastBatchSummary = summary,
                    colaTasksOpen = if (anyActiveOrErrorSubmitted) true else state.colaTasksOpen,
                    actionBanner = banner,
                    fnosActionError = null,
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Manual .torrent file import (4 MiB per file cap, multi-pick or handoff)
    // ------------------------------------------------------------------

    fun inspectTorrentUris(items: List<Pair<Uri, String>>) {
        if (items.isEmpty()) return
        if (!_state.value.bridgeManualImport) {
            _state.update { it.copy(fnosActionError = "当前服务端暂未启用文件导入") }
            return
        }
        viewModelScope.launch {
            val capped = items.take(MAX_TORRENT_BATCH)
            val truncated = items.size > MAX_TORRENT_BATCH
            val staged = mutableListOf<PendingTorrentFile>()
            val errors = mutableListOf<String>()

            withContext(ioDispatcher) {
                for ((uri, name) in capped) {
                    val stream = runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()
                    if (stream == null) {
                        errors.add("$name：无法读取文件")
                        continue
                    }
                    val readResult = stream.use { TorrentFileReader.readBounded(it) }
                    when (readResult) {
                        is Outcome.Success -> {
                            staged.add(
                                PendingTorrentFile(
                                    fileName = name,
                                    sizeBytes = readResult.value.size.toLong(),
                                    bytes = readResult.value,
                                ),
                            )
                        }
                        is Outcome.Failure -> {
                            errors.add("$name：${readResult.message ?: "文件无效"}")
                        }
                    }
                }
            }

            if (truncated) {
                errors.add("单次最多选择 $MAX_TORRENT_BATCH 个文件，已截断多余文件")
            }
            _state.update { cur ->
                cur.copy(
                    pendingTorrentImports = staged,
                    fnosActionError = errors.takeIf { it.isNotEmpty() }?.joinToString("；"),
                )
            }
        }
    }

    /** JVM-testable helper for bounded multi-file `.torrent` staging without Android ContentResolver. */
    internal suspend fun stageTorrentStreams(items: List<Pair<String, InputStream>>) {
        if (!_state.value.bridgeManualImport) {
            _state.update { it.copy(fnosActionError = "当前服务端暂未启用文件导入") }
            return
        }
        val capped = items.take(MAX_TORRENT_BATCH)
        val staged = mutableListOf<PendingTorrentFile>()
        val errors = mutableListOf<String>()
        withContext(ioDispatcher) {
            for ((name, stream) in capped) {
                when (val readResult = stream.use { TorrentFileReader.readBounded(it) }) {
                    is Outcome.Success -> staged.add(
                        PendingTorrentFile(
                            fileName = name,
                            sizeBytes = readResult.value.size.toLong(),
                            bytes = readResult.value,
                        ),
                    )
                    is Outcome.Failure -> errors.add("$name：${readResult.message ?: "文件无效"}")
                }
            }
        }
        _state.update { cur ->
            cur.copy(
                pendingTorrentImports = staged,
                fnosActionError = errors.takeIf { it.isNotEmpty() }?.joinToString("；"),
            )
        }
    }

    fun removePendingTorrent(index: Int) {
        _state.update { cur ->
            if (index !in cur.pendingTorrentImports.indices) cur
            else cur.copy(pendingTorrentImports = cur.pendingTorrentImports.filterIndexed { i, _ -> i != index })
        }
    }

    fun dismissPendingTorrentImports() {
        _state.update { it.copy(pendingTorrentImports = emptyList()) }
    }

    fun confirmTorrentImports() {
        val cur = _state.value
        if (!cur.bridgeManualImport || cur.pendingTorrentImports.isEmpty() || submitJob?.isActive == true) {
            _state.update { it.copy(pendingTorrentImports = emptyList()) }
            return
        }
        val toImport = cur.pendingTorrentImports.toList()
        submitJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    torrentImportBusy = true,
                    submitProgress = BatchSubmitProgress(1, toImport.size, toImport.first().fileName),
                    fnosActionError = null,
                    lastBatchSummary = null,
                )
            }
            val succeeded = mutableListOf<String>()
            val failures = mutableListOf<Pair<String, String>>()
            val remaining = toImport.toMutableList()
            var anyActiveOrErrorSubmitted = false
            var anyImmediateReady = false

            toImport.forEachIndexed { idx, file ->
                _state.update { state ->
                    state.copy(submitProgress = BatchSubmitProgress(idx + 1, toImport.size, file.fileName))
                }
                when (val outcome = withContext(ioDispatcher) { bridgeClient.importTorrent(file.bytes) }) {
                    is Outcome.Success -> {
                        val job = outcome.value
                        succeeded.add(file.fileName)
                        remaining.remove(file)
                        if (job.isReady) {
                            anyImmediateReady = true
                        } else {
                            anyActiveOrErrorSubmitted = true
                        }
                        _state.update { state ->
                            state.copy(
                                pendingTorrentImports = remaining.toList(),
                                colaJobs = upsertColaJob(state.colaJobs, job),
                                dismissedColaJobIds = state.dismissedColaJobIds - job.id,
                            )
                        }
                    }
                    is Outcome.Failure -> {
                        val reason = outcome.message ?: outcome.error.message ?: "导入失败"
                        failures.add(file.fileName to reason)
                    }
                }
            }

            val summary = BatchSubmitSummary(succeededNames = succeeded, failures = failures)
            val banner = when {
                succeeded.isNotEmpty() && !anyActiveOrErrorSubmitted && anyImmediateReady && failures.isEmpty() ->
                    "已就绪（共 ${succeeded.size} 项），可直接搜索播放"
                succeeded.isNotEmpty() ->
                    buildBatchBanner(succeeded.size, failures.size, actionVerb = "加入下载")
                else -> null
            }
            _state.update { state ->
                state.copy(
                    torrentImportBusy = false,
                    submitProgress = null,
                    pendingTorrentImports = emptyList(),
                    lastBatchSummary = summary,
                    colaTasksOpen = if (anyActiveOrErrorSubmitted) true else state.colaTasksOpen,
                    actionBanner = banner,
                    fnosActionError = null,
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Download Tasks (GET /api/v1/cola/jobs) & Play-by-ID (getSong.view)
    // ------------------------------------------------------------------

    fun toggleColaTasks(open: Boolean? = null) {
        val next = open ?: !_state.value.colaTasksOpen
        _state.update { it.copy(colaTasksOpen = next) }
        if (next && bridgeConfigStore.current().isConfigured) {
            refreshColaJobs()
        }
    }

    fun dismissColaJob(jobId: String) {
        if (jobId.isBlank()) return
        _state.update { cur ->
            val nextDismissed = cur.dismissedColaJobIds + jobId
            val remainingVisible = cur.colaJobs.filterNot { it.isReady || it.id in nextDismissed }
            cur.copy(
                dismissedColaJobIds = nextDismissed,
                colaTasksOpen = if (remainingVisible.isEmpty()) false else cur.colaTasksOpen,
            )
        }
    }

    /** Clears all failed download jobs from the task drawer in one tap. */
    fun clearFailedColaJobs() {
        _state.update { cur ->
            val failedIds = cur.visibleColaJobs.filter { it.isError }.mapTo(HashSet()) { it.id }
            if (failedIds.isEmpty()) return@update cur
            val nextDismissed = cur.dismissedColaJobIds + failedIds
            val remainingVisible = cur.colaJobs.filterNot { it.isReady || it.id in nextDismissed }
            cur.copy(
                dismissedColaJobIds = nextDismissed,
                colaTasksOpen = if (remainingVisible.isEmpty()) false else cur.colaTasksOpen,
            )
        }
    }

    /** Re-searches extended sources using a failed job's title so the user can pick another release. */
    fun retryFailedJobSearch(job: ColaJob) {
        val target = job.name.trim()
        if (target.isEmpty()) return
        dismissColaJob(job.id)
        _state.update { it.copy(query = target) }
        searchPt()
    }

    fun refreshColaJobs(silentNotSupported: Boolean = false) {
        if (!bridgeConfigStore.current().isConfigured) return
        viewModelScope.launch {
            refreshColaJobsInternal(silentNotSupported = silentNotSupported)
        }
    }

    private suspend fun refreshColaJobsInternal(silentNotSupported: Boolean) {
        _state.update { it.copy(colaJobsLoading = true, colaJobsError = null) }
        when (val outcome = withContext(ioDispatcher) { bridgeClient.listColaJobs() }) {
            is Outcome.Success -> {
                val fresh = outcome.value
                val freshIds = fresh.mapTo(HashSet()) { it.id }
                var newlyCompleted = false
                var visibleIndexingIds: Set<String> = emptySet()
                _state.update { cur ->
                    val prevActiveIds = cur.visibleColaJobs.filter { it.isActive }.mapTo(HashSet()) { it.id }
                    val newlyCompletedJobs = fresh.filter { it.id in prevActiveIds && it.isReady }
                    newlyCompleted = newlyCompletedJobs.isNotEmpty()
                    val keptDismissed = cur.dismissedColaJobIds.filterTo(HashSet()) { it in freshIds }
                    val nextVisible = fresh.filterNot { it.isReady || it.id in keptDismissed }
                    visibleIndexingIds = nextVisible.filter { it.isIndexing }.mapTo(LinkedHashSet()) { it.id }
                    val shouldAutoClose = newlyCompleted && nextVisible.isEmpty()
                    val completionBanner = when {
                        !newlyCompleted -> cur.actionBanner
                        newlyCompletedJobs.size == 1 && newlyCompletedJobs.first().name.isNotBlank() ->
                            "「${newlyCompletedJobs.first().name}」已完成下载并加入曲库"
                        else -> "已完成 ${newlyCompletedJobs.size} 项下载并加入曲库"
                    }
                    cur.copy(
                        colaJobsLoading = false,
                        colaJobs = fresh,
                        dismissedColaJobIds = keptDismissed,
                        colaJobsError = null,
                        colaTasksOpen = if (shouldAutoClose) false else cur.colaTasksOpen,
                        actionBanner = if (cur.actionBanner == null) completionBanner else cur.actionBanner,
                    )
                }

                // Coalesce automatic incremental Navidrome scan ONLY for active `indexing` jobs
                // (never for historical ready-only jobs, never full rescan, never sending credentials to NAS).
                autoScannedIndexingJobIds.retainAll(visibleIndexingIds)
                if (visibleIndexingIds.isEmpty()) {
                    autoIndexScanJob?.cancel()
                    autoIndexScanJob = null
                    autoIndexScanFailures = 0
                } else {
                    scheduleAutoIndexScanIfNeeded(visibleIndexingIds)
                }

                // Auto-sync local cache and refresh active local/remote library search when jobs transition
                // from active -> ready (never re-runs extended PT search and never selects any release).
                if (newlyCompleted) {
                    syncTrigger.syncNow(replaceExisting = true)
                    val currentQuery = _state.value.query
                    if (currentQuery.isNotBlank()) {
                        refreshLibrarySearchOnly(currentQuery)
                    }
                }
            }
            is Outcome.Failure -> {
                val msg = outcome.message ?: outcome.error.message ?: "获取下载任务失败"
                val hideOnLegacy = silentNotSupported &&
                    !_state.value.bridgeManualImport &&
                    !_state.value.bridgeSelectedDownload &&
                    msg.contains("暂不支持")
                _state.update { cur ->
                    cur.copy(
                        colaJobsLoading = false,
                        colaJobsError = if (hideOnLegacy) null else msg,
                    )
                }
            }
        }
    }

    private fun currentVisibleIndexingJobIds(): Set<String> =
        _state.value.visibleColaJobs.filter { it.isIndexing }.mapTo(LinkedHashSet()) { it.id }

    private fun scheduleAutoIndexScanIfNeeded(indexingIds: Set<String>) {
        if (autoIndexScanDisabled) return
        if (scanJob?.isActive == true) return
        val unscanned = indexingIds - autoScannedIndexingJobIds
        if (unscanned.isEmpty()) return
        if (autoIndexScanJob?.isActive == true) return

        autoIndexScanJob = viewModelScope.launch {
            try {
                // Debounce briefly to coalesce multiple jobs entering `indexing` in the same batch.
                delay(AUTO_INDEX_SCAN_DEBOUNCE_MS)
                if (autoIndexScanDisabled || scanJob?.isActive == true) return@launch
                val batchIds = currentVisibleIndexingJobIds() - autoScannedIndexingJobIds
                if (batchIds.isEmpty()) return@launch

                when (val scanOutcome = withContext(ioDispatcher) { repo.triggerScan() }) {
                    is Outcome.Success -> {
                        autoScannedIndexingJobIds.addAll(batchIds)
                        autoIndexScanFailures = 0
                        if (scanOutcome.value.supported) {
                            syncTrigger.syncNow(replaceExisting = false)
                        } else {
                            // Server or non-admin account denied scan; keep manual fallback without retrying.
                            autoIndexScanDisabled = true
                        }
                    }
                    is Outcome.Failure -> {
                        autoIndexScanFailures++
                        if (autoIndexScanFailures >= MAX_AUTO_INDEX_SCAN_FAILURES) {
                            autoScannedIndexingJobIds.addAll(batchIds)
                        } else {
                            val backoffMs = (AUTO_INDEX_SCAN_BACKOFF_MS * (1L shl (autoIndexScanFailures - 1)))
                                .coerceAtMost(MAX_AUTO_INDEX_SCAN_BACKOFF_MS)
                            delay(backoffMs)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                autoIndexScanJob = null
            }
        }
    }

    /**
     * Refreshes ONLY local Room/FTS and Navidrome remote library search for [raw] after a job
     * transitions to `ready`. Preserves `searchTokenGen` (unchanged query) so any in-flight
     * extended `searchPt()` for the same query still delivers its results and clears `ptBusy`,
     * while cancelling previous local/remote jobs and keeping subsequent query changes guarded.
     * Preserves any open extended panel / banner / selection state, NEVER re-queries extended PT
     * sources, NEVER selects a release, and NEVER records history.
     */
    private fun refreshLibrarySearchOnly(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val token = searchTokenGen.get()
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update { cur ->
            cur.copy(
                localBusy = !scopedFolder,
                remoteBusy = true,
                searchError = null,
            )
        }
        launchProgressiveSearch(
            raw = trimmed,
            token = token,
            immediateLocal = true,
            immediateRemote = true,
            scopedFolder = scopedFolder,
        )
    }

    /**
     * Bounded lifecycle-aware polling loop invoked while SearchScreen is STARTED and active jobs
     * (`queued`, `downloading`, `indexing`) exist. Uses a ~2.5s cadence while any job is `indexing`
     * so `ready` transitions are picked up promptly, and stops immediately once no active jobs remain.
     * Never autoplays.
     */
    suspend fun pollColaJobsWhileActive() {
        var cycles = 0
        while (cycles < MAX_JOB_POLL_CYCLES) {
            val cur = _state.value
            if (!cur.bridgeConfigured || !cur.hasActiveColaJobs) break
            val interval = when {
                cur.hasIndexingColaJobs -> JOB_POLL_INDEXING_MS
                cur.colaTasksOpen -> JOB_POLL_INTERVAL_MS
                else -> JOB_POLL_BACKGROUND_MS
            }
            delay(interval)
            val afterDelay = _state.value
            if (!afterDelay.bridgeConfigured || !afterDelay.hasActiveColaJobs) break
            refreshColaJobsInternal(silentNotSupported = true)
            cycles++
        }
    }

    /**
     * Explicit user tap to play a `ready` track from fnOS tasks: loads the actual Navidrome song
     * by ID (`rest/getSong.view`) using the active server account, then routes to PlayerController.
     * Never autoplays.
     */
    fun playReadyTrack(track: ColaTrackRef, onStarted: () -> Unit) {
        val songId = track.id.trim()
        if (songId.isEmpty() || _state.value.playingTrackId != null) return
        viewModelScope.launch {
            _state.update { it.copy(playingTrackId = songId, fnosActionError = null) }
            when (val outcome = withContext(ioDispatcher) { repo.songById(songId) }) {
                is Outcome.Success -> {
                    _state.update { it.copy(playingTrackId = null) }
                    controller.play(outcome.value)
                    onStarted()
                }
                is Outcome.Failure -> {
                    val label = track.title.ifBlank { songId }
                    val detail = outcome.message ?: outcome.error.message ?: "曲库中暂未找到该歌曲，请先刷新曲库"
                    _state.update {
                        it.copy(
                            playingTrackId = null,
                            fnosActionError = "无法播放「$label」：$detail",
                        )
                    }
                }
            }
        }
    }

    fun clearBanner() = _state.update { it.copy(actionBanner = null) }
    fun clearFnosError() = _state.update { it.copy(fnosActionError = null) }
    fun clearBatchSummary() = _state.update { it.copy(lastBatchSummary = null) }

    fun toggleHistoryExpanded(open: Boolean? = null) {
        _state.update { cur -> cur.copy(historyExpanded = open ?: !cur.historyExpanded) }
    }

    /**
     * Explicit user submission (keyboard Search IME action). Records history deliberately
     * (never while typing or on refresh) and runs immediate search.
     */
    fun submitQuery() {
        val trimmed = _state.value.query.trim()
        if (trimmed.isEmpty()) return
        val histGen = historyMutationGen.get()
        val histEpoch = history.currentEpoch()
        viewModelScope.launch {
            if (histGen == historyMutationGen.get()) {
                history.record(trimmed, expectedEpoch = histEpoch)
            }
        }
        val token = searchTokenGen.incrementAndGet()
        cancelActiveSearches()
        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update {
            resetState(it, query = trimmed, localBusy = !scopedFolder, remoteBusy = true)
                .copy(historyExpanded = false)
        }
        launchProgressiveSearch(trimmed, token, immediateLocal = true, immediateRemote = true, scopedFolder = scopedFolder)
    }

    fun runRecent(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val histGen = historyMutationGen.get()
        val histEpoch = history.currentEpoch()
        viewModelScope.launch {
            if (histGen == historyMutationGen.get()) {
                history.record(trimmed, expectedEpoch = histEpoch)
            }
        }
        val token = searchTokenGen.incrementAndGet()
        cancelActiveSearches()
        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update {
            resetState(it, query = trimmed, localBusy = !scopedFolder, remoteBusy = true)
                .copy(historyExpanded = false)
        }
        launchProgressiveSearch(trimmed, token, immediateLocal = true, immediateRemote = true, scopedFolder = scopedFolder)
    }

    fun clearRecent() {
        historyMutationGen.incrementAndGet()
        viewModelScope.launch { history.clear() }
    }

    fun removeRecent(query: String) {
        historyMutationGen.incrementAndGet()
        viewModelScope.launch { history.remove(query) }
    }

    fun setRememberHistory(enabled: Boolean) {
        historyMutationGen.incrementAndGet()
        if (!enabled) {
            _state.update { it.copy(historyExpanded = false) }
        }
        viewModelScope.launch { history.setRememberHistory(enabled) }
    }

    private fun cancelActiveSearches() {
        localSearchJob?.cancel()
        remoteSearchJob?.cancel()
        ptSearchJob?.cancel()
    }

    private fun resetState(
        cur: SearchState,
        query: String,
        localBusy: Boolean,
        remoteBusy: Boolean,
        preserveBanner: Boolean = false,
    ): SearchState = cur.copy(
        query = query,
        localBusy = localBusy,
        remoteBusy = remoteBusy,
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
        ptShowAllResults = false,
        selectedSourceFilter = SourceFilter.ALL,
        ptResults = emptyList(),
        ptSiteResults = emptyMap(),
        ptRecommended = null,
        ptResolvedAlbums = emptyList(),
        ptSiteErrors = emptyMap(),
        ptError = null,
        actionBanner = if (preserveBanner) cur.actionBanner else null,
    )

    private fun runSearch(raw: String, immediateRemote: Boolean) {
        val token = searchTokenGen.incrementAndGet()
        cancelActiveSearches()
        val scopedFolder = repo.selectedMusicFolderId.value != null
        _state.update {
            resetState(it, query = raw, localBusy = !scopedFolder, remoteBusy = true, preserveBanner = true)
        }
        launchProgressiveSearch(
            raw = raw,
            token = token,
            immediateLocal = true,
            immediateRemote = immediateRemote,
            scopedFolder = scopedFolder,
        )
    }

    /**
     * Runs local Room cache and primary Navidrome `search3` as independent, non-blocking tracks:
     *   1. Local cache runs after a brief independent debounce (60ms on typing) using indexed
     *      FTS4 first, falling back to escaped LIKE only when FTS lacks sufficient results.
     *      Skipped completely when a specific music folder filter is active so global cached
     *      albums never leak into scoped folder queries.
     *   2. Primary Navidrome search is debounced (250ms remote only) and fires a SINGLE
     *      `repo.search` call; song quality ranking & deduplication run off-main on [defaultDispatcher].
     *   3. Secondary lookups (variant queries, extended search) NEVER block and NEVER auto-run.
     *   4. Never records search history from typing, refresh, or late async responses.
     */
    private fun launchProgressiveSearch(
        raw: String,
        token: Long,
        immediateLocal: Boolean,
        immediateRemote: Boolean,
        scopedFolder: Boolean,
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return

        // Track 1: Indexed FTS4 local cache with brief independent debounce (skipped in scoped folders)
        if (!scopedFolder) {
            localSearchJob = viewModelScope.launch {
                try {
                    if (!immediateLocal) delay(LOCAL_DEBOUNCE_MS)
                    if (token != searchTokenGen.get()) return@launch

                    val (normalized, match, altSuggestion) = withContext(defaultDispatcher) {
                        val norm = normalizer.normalize(trimmed, appContext)
                        val fts = FtsQuery.build(norm)
                        val alt = norm.takeIf { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
                            ?: normalizer.searchableTitle(trimmed)
                                .takeIf { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
                        Triple(norm, fts, alt)
                    }
                    if (token != searchTokenGen.get()) return@launch

                    val localEntities = withContext(ioDispatcher) {
                        val ftsRows = if (match.isBlank()) {
                            emptyList()
                        } else {
                            try {
                                ftsDao.searchMatch(match)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        if (token != searchTokenGen.get()) return@withContext emptyList()
                        if (!needsSubstringFallback(normalized, ftsRows)) {
                            ftsRows
                        } else {
                            val substrRows = searchLocalAlbumsSubstring(normalized)
                            if (substrRows.isEmpty()) ftsRows else (ftsRows + substrRows)
                        }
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

                        _state.update { cur ->
                            val mergedAlbums = if (scopedFolder) {
                                remote.albums
                            } else {
                                mergeAlbums(remote.albums, cur.localAlbums)
                            }
                            val merged = remote.copy(albums = mergedAlbums)
                            cur.copy(
                                remoteBusy = false,
                                searched = true,
                                searchError = null,
                                remoteResult = remote,
                                result = merged,
                                rankedSongs = ranked,
                            )
                        }
                    }
                    is Outcome.Failure -> {
                        val errMsg = outcome.message ?: outcome.error.message ?: "搜索失败"
                        _state.update { cur ->
                            cur.copy(
                                remoteBusy = false,
                                searched = false,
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
                            searched = false,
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
     * like "青色" in "专辑青色测试" miss FTS4 even when prefix matches exist. Runs a single
     * escaped LIKE query after the local debounce and rethrows CancellationException cleanly.
     */
    private suspend fun searchLocalAlbumsSubstring(normalized: String): List<CachedAlbumEntity> {
        if (normalized.isBlank()) return emptyList()
        val tokens = normalized.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val seedToken = tokens.maxByOrNull { it.length } ?: return emptyList()
        val escapedSeed = FtsQuery.escapeLike(seedToken)
        val candidates = try {
            cachedAlbumDao.searchNormalized(escapedSeed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (tokens.size == 1) return candidates
        return candidates.filter { album ->
            val haystack = "${album.nameNormalized} ${album.artistNormalized}"
            tokens.all { tok -> haystack.contains(tok) }
        }
    }

    companion object {
        internal const val LOCAL_DEBOUNCE_MS = 60L
        internal const val REMOTE_DEBOUNCE_MS = 250L
        internal const val TOP_PT_RESULTS_LIMIT = 10
        internal const val SITE_PT_RESULTS_LIMIT = 10
        internal const val MAX_TORRENT_BATCH = 10
        internal const val JOB_POLL_INDEXING_MS = 2_500L
        internal const val JOB_POLL_INTERVAL_MS = 4_000L
        internal const val JOB_POLL_BACKGROUND_MS = 10_000L
        internal const val JOB_POLL_RESUME_PAUSE_MS = 15_000L
        internal const val MAX_JOB_POLL_CYCLES = 60
        internal const val AUTO_INDEX_SCAN_DEBOUNCE_MS = 600L
        internal const val AUTO_INDEX_SCAN_BACKOFF_MS = 3_000L
        internal const val MAX_AUTO_INDEX_SCAN_BACKOFF_MS = 12_000L
        internal const val MAX_AUTO_INDEX_SCAN_FAILURES = 3
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val INCOMPATIBLE_FORMAT_REGEX = Regex("\\b(dsd|dsf|dff|sacd|iso|ape|tak|dts)\\b", RegexOption.IGNORE_CASE)

        internal fun isFormatIncompatible(c: PtTorrentCandidate): Boolean {
            val text = "${c.qualityBadge} ${c.format} ${c.encoding} ${c.title} ${c.qualityTier}"
            return INCOMPATIBLE_FORMAT_REGEX.containsMatchIn(text) ||
                c.qualityTier.equals("dsd", ignoreCase = true)
        }

        internal fun classifyDownloadFailure(reason: String, usedCoupon: Boolean): DownloadFailureKind {
            val lower = reason.lowercase()
            return when {
                usedCoupon && (
                    lower.contains("令牌") ||
                        lower.contains("优惠券") ||
                        lower.contains("coupon") ||
                        lower.contains("token") ||
                        lower.contains("freeleech")
                    ) -> DownloadFailureKind.COUPON_UNAVAILABLE
                lower.contains("过期") ||
                    lower.contains("expired") ||
                    lower.contains("410") ||
                    lower.contains("not found") ||
                    lower.contains("无效选择") ||
                    lower.contains("invalid selection") -> DownloadFailureKind.EXPIRED_SELECTION
                lower.contains("认证") ||
                    lower.contains("401") ||
                    lower.contains("403") ||
                    lower.contains("unauthorized") ||
                    lower.contains("api key") -> DownloadFailureKind.AUTH_OR_CONFIG
                lower.contains("已存在") ||
                    lower.contains("重复") ||
                    lower.contains("already") ||
                    lower.contains("duplicate") -> DownloadFailureKind.DUPLICATE_OR_CONFLICT
                lower.contains("超时") ||
                    lower.contains("503") ||
                    lower.contains("502") ||
                    lower.contains("504") ||
                    lower.contains("无法连接") ||
                    lower.contains("暂不可用") ||
                    lower.contains("timeout") -> DownloadFailureKind.SERVICE_UNAVAILABLE
                else -> DownloadFailureKind.GENERIC
            }
        }

        /**
         * Refreshes ONLY existing user-selected items whose `stableReleaseKey` matches a fresh
         * candidate (replacing stale `selection_id` tokens in-place while preserving explicit DIC
         * coupon toggles). NEVER auto-selects or appends any unselected candidate.
         */
        internal fun reconcileSelectionQueue(
            existing: List<SelectedPtItem>,
            freshResults: List<PtTorrentCandidate>,
            freshSiteResults: Map<String, List<PtTorrentCandidate>> = emptyMap(),
            query: String,
        ): List<SelectedPtItem> {
            if (existing.isEmpty()) return emptyList()
            val freshByRelease = LinkedHashMap<String, PtTorrentCandidate>(freshResults.size + 12)
            for (c in freshResults) {
                if (!c.selectionId.isNullOrBlank()) {
                    freshByRelease.putIfAbsent(c.stableReleaseKey, c)
                }
            }
            for (siteList in freshSiteResults.values) {
                for (c in siteList) {
                    if (!c.selectionId.isNullOrBlank()) {
                        freshByRelease.putIfAbsent(c.stableReleaseKey, c)
                    }
                }
            }
            val seenReleaseKeys = HashSet<String>(existing.size)
            val reconciled = ArrayList<SelectedPtItem>(existing.size)
            for (item in existing) {
                val refreshed = freshByRelease[item.releaseKey]
                val nextItem = if (refreshed != null) {
                    val rebuilt = refreshed.toSelectedItem(query.ifBlank { item.searchQuery })
                    // Preserve user's explicit DIC coupon choice if the refreshed release is still eligible;
                    // clear any previous expired-token error because selection_id is now fresh.
                    if (rebuilt.canToggleCoupon) rebuilt.copy(useCoupon = item.useCoupon) else rebuilt
                } else {
                    item
                }
                if (seenReleaseKeys.add(nextItem.releaseKey)) {
                    reconciled.add(nextItem)
                }
            }
            return reconciled
        }

        internal fun upsertColaJob(existing: List<ColaJob>, incoming: ColaJob): List<ColaJob> {
            val filtered = existing.filterNot { it.id == incoming.id }
            return listOf(incoming) + filtered
        }

        private fun buildBatchBanner(succeeded: Int, failed: Int, actionVerb: String): String = when {
            succeeded > 0 && failed == 0 -> "已${actionVerb} $succeeded 项，正在下载队列中"
            succeeded > 0 && failed > 0 -> "已${actionVerb} $succeeded 项，另有 $failed 项失败（已完成项不会重复提交）"
            failed > 0 -> "${actionVerb}失败（共 $failed 项）"
            else -> ""
        }

        /**
         * For CJK queries, always run a single escaped substring lookup after the local debounce
         * because FTS4 whitespace tokenization misses infix CJK albums (e.g. "专辑青色测试") even
         * when exact or many prefix FTS hits exist. Non-CJK queries keep the FTS-only fast path
         * whenever indexed FTS returns hits.
         */
        internal fun needsSubstringFallback(normalized: String, ftsRows: List<CachedAlbumEntity>): Boolean {
            if (normalized.isBlank()) return false
            if (containsCjk(normalized)) return true
            return ftsRows.isEmpty()
        }

        internal fun containsCjk(text: String): Boolean = text.any { ch ->
            val cp = ch.code
            cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF
        }

        internal fun reconcileSelectedFilter(
            current: SourceFilter,
            available: List<SourceFilter>,
        ): SourceFilter {
            val targetId = current.siteId ?: return SourceFilter.ALL
            return available.firstOrNull { it.siteId == targetId } ?: SourceFilter.ALL
        }
    }
}

/**
 * Dynamic source filter pill (`全部` plus per-provider tabs discovered from `status.sites`,
 * `site_results`, `results`, and `site_errors`).
 *
 * Provider-specific rules remain strictly scoped by normalized `siteId`:
 * - Recent-50 listing note: `1ptba` and `52pt` only.
 * - Freeleech token opt-in & manual phone fallback: `dic` only.
 */
data class SourceFilter(
    val siteId: String?,
    val label: String,
) {
    val isAll: Boolean get() = siteId == null
    val isDic: Boolean get() = siteId == DIC_ID
    val isMteam: Boolean get() = siteId == MTEAM_ID
    val isRecentListingOnly: Boolean
        get() = siteId == ONE_PTBA_ID || siteId == FIFTY_TWO_PT_ID || siteId == PTHIVE_ID

    companion object {
        const val MTEAM_ID = "mteam"
        const val DIC_ID = "dic"
        const val ONE_PTBA_ID = "1ptba"
        const val FIFTY_TWO_PT_ID = "52pt"
        const val LUNACD_ID = "lunacd"
        const val PTHIVE_ID = "pthive"

        val ALL = SourceFilter(null, "全部")
        val MTEAM = SourceFilter(MTEAM_ID, "M-Team")
        val DIC = SourceFilter(DIC_ID, "DIC Music")
        val ONE_PTBA = SourceFilter(ONE_PTBA_ID, "1PTBA")
        val FIFTY_TWO_PT = SourceFilter(FIFTY_TWO_PT_ID, "52PT")
        val LUNACD = SourceFilter(LUNACD_ID, "LunaCD")
        val PTHIVE = SourceFilter(PTHIVE_ID, "PTHive")

        internal val DEFAULT_SITE_FILTERS = listOf(MTEAM, DIC, ONE_PTBA, FIFTY_TWO_PT)

        private val KNOWN_DISPLAY_NAMES = mapOf(
            MTEAM_ID to "M-Team",
            DIC_ID to "DIC Music",
            ONE_PTBA_ID to "1PTBA",
            FIFTY_TWO_PT_ID to "52PT",
            LUNACD_ID to "LunaCD",
            PTHIVE_ID to "PTHive",
        )

        private val WHITESPACE = Regex("\\s+")
        private const val MAX_ID_LENGTH = 48
        private const val MAX_LABEL_LENGTH = 24

        /** Normalizes a raw site identifier safely; returns null for blank or malformed IDs. */
        fun normalizeSiteId(raw: String?): String? {
            if (raw == null) return null
            val cleaned = raw.trim().lowercase().filter { !it.isISOControl() }
            if (cleaned.isEmpty() || cleaned.length > MAX_ID_LENGTH) return null
            return cleaned
        }

        /** Sanitizes a display label safely (maps control chars to spaces, collapses whitespace, caps length). */
        fun sanitizeLabel(raw: String?): String? {
            if (raw == null) return null
            val cleaned = raw
                .map { if (it.isISOControl()) ' ' else it }
                .joinToString("")
                .trim()
                .replace(WHITESPACE, " ")
            if (cleaned.isEmpty()) return null
            return if (cleaned.length > MAX_LABEL_LENGTH) cleaned.take(MAX_LABEL_LENGTH - 1) + "…" else cleaned
        }

        fun resolveDisplayName(siteId: String, candidateName: String? = null): String =
            sanitizeLabel(candidateName)
                ?: KNOWN_DISPLAY_NAMES[siteId]
                ?: siteId

        fun forSite(rawSiteId: String, rawLabel: String? = null): SourceFilter? {
            val normalized = normalizeSiteId(rawSiteId) ?: return null
            return SourceFilter(normalized, resolveDisplayName(normalized, rawLabel))
        }
    }
}

enum class DownloadFailureKind {
    EXPIRED_SELECTION,
    COUPON_UNAVAILABLE,
    AUTH_OR_CONFIG,
    DUPLICATE_OR_CONFLICT,
    SERVICE_UNAVAILABLE,
    GENERIC,
}

data class BatchSubmitProgress(
    val currentIndex: Int,
    val totalCount: Int,
    val currentTitle: String,
)

data class SelectedPtItem(
    val selectionId: String,
    val releaseKey: String,
    val siteId: String,
    val title: String,
    val siteName: String,
    val qualityBadge: String,
    val sizeBytes: Long,
    val searchQuery: String,
    val isFreeleech: Boolean = false,
    val couponEligible: Boolean = false,
    val useCoupon: Boolean = false,
    val couponNote: String? = null,
    val formatIncompatible: Boolean = false,
    val lastError: String? = null,
    val failureKind: DownloadFailureKind? = null,
) {
    val isDic: Boolean get() = siteId.equals(SourceFilter.DIC_ID, ignoreCase = true)
    val canToggleCoupon: Boolean get() = isDic && couponEligible && !isFreeleech
    val hasFailed: Boolean get() = !lastError.isNullOrBlank()
}

typealias PendingTorrentFile = StagedTorrentFile

data class BatchSubmitSummary(
    val succeededNames: List<String>,
    val failures: List<Pair<String, String>>,
)

data class SearchState(
    val query: String = "",
    val localBusy: Boolean = false,
    val remoteBusy: Boolean = false,
    val searched: Boolean = false,
    val searchError: String? = null,
    val suggestedAlternateQuery: String? = null,
    val historyExpanded: Boolean = false,
    val scanning: Boolean = false,
    val scanStatusText: String? = null,
    val localAlbums: List<Album> = emptyList(),
    val remoteResult: SearchResult = SearchResult.Empty,
    val result: SearchResult = SearchResult.Empty,
    val rankedSongs: List<RankedSongGroup> = emptyList(),
    // Explicit manual extended search & user-confirmed workflow (never auto-runs / auto-submits)
    val bridgeConfigured: Boolean = false,
    val bridgeManualImport: Boolean = false,
    val bridgeSelectedDownload: Boolean = false,
    val bridgeMusicDestination: String? = null,
    val bridgeSites: Map<String, BridgeSiteStatus> = emptyMap(),
    val dicFlTokens: Int? = null,
    val bridgeDicPhoneOnly: Boolean = false,
    val bridgeDicAuthFailed: Boolean = false,
    val bridgeMteamAuthFailed: Boolean = false,
    val ptPanelOpen: Boolean = false,
    val ptBusy: Boolean = false,
    val ptSearched: Boolean = false,
    val ptShowAllResults: Boolean = false,
    val selectedSourceFilter: SourceFilter = SourceFilter.ALL,
    val ptResolvedAlbums: List<String> = emptyList(),
    val ptRecommended: PtTorrentCandidate? = null,
    val ptResults: List<PtTorrentCandidate> = emptyList(),
    val ptSiteResults: Map<String, List<PtTorrentCandidate>> = emptyMap(),
    val ptSiteErrors: Map<String, String> = emptyMap(),
    val ptError: String? = null,
    // Manual multi-search selection queue (never auto-selected) & isolated single-item confirmation
    val selectedQueue: List<SelectedPtItem> = emptyList(),
    val confirmingSelectedQueue: Boolean = false,
    val pendingSingleDownload: SelectedPtItem? = null,
    val selectedSubmitBusy: Boolean = false,
    val submitProgress: BatchSubmitProgress? = null,
    val lastBatchSummary: BatchSubmitSummary? = null,
    // Staged local .torrent file(s) from picker or Open/Share handoff awaiting explicit confirmation
    val pendingTorrentImports: List<PendingTorrentFile> = emptyList(),
    val torrentImportBusy: Boolean = false,
    val fnosActionError: String? = null,
    // Accessible collapsible download tasks (GET /api/v1/cola/jobs)
    val colaTasksOpen: Boolean = false,
    val colaJobs: List<ColaJob> = emptyList(),
    val dismissedColaJobIds: Set<String> = emptySet(),
    val colaJobsLoading: Boolean = false,
    val colaJobsError: String? = null,
    val playingTrackId: String? = null,
    val actionBanner: String? = null,
) {
    val busy: Boolean get() = localBusy || remoteBusy

    /** Completed/ready tasks disappear automatically from the active task panel. */
    val visibleColaJobs: List<ColaJob>
        get() = colaJobs.filterNot { it.isReady || it.id in dismissedColaJobIds }

    val hasActiveColaJobs: Boolean get() = visibleColaJobs.any { it.isActive }
    val hasIndexingColaJobs: Boolean get() = visibleColaJobs.any { it.isIndexing }
    val activeColaJobCount: Int get() = visibleColaJobs.count { it.isActive }
    val failedColaJobCount: Int get() = visibleColaJobs.count { it.isError }
    val readyColaJobCount: Int get() = colaJobs.count { it.isReady }

    val failedSelectionCount: Int get() = selectedQueue.count { it.hasFailed }
    val selectedTotalBytes: Long get() = selectedQueue.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    val plannedDicCouponSpend: Int get() = selectedQueue.count { it.canToggleCoupon && it.useCoupon }
    val isDicCouponOverBudget: Boolean
        get() = dicFlTokens != null && plannedDicCouponSpend > dicFlTokens

    fun isCandidateActiveInTasks(candidate: PtTorrentCandidate): Boolean {
        val normTitle = candidate.title.trim()
        if (normTitle.isEmpty()) return false
        return visibleColaJobs.any { job ->
            job.isActive && job.name.trim().equals(normTitle, ignoreCase = true)
        }
    }

    fun isCandidateFormatIncompatible(candidate: PtTorrentCandidate): Boolean =
        SearchViewModel.isFormatIncompatible(candidate)

    /**
     * Dynamically discovered source filters: `全部` is always first, followed by per-site filters
     * discovered from `status.sites`, `site_results` (including empty arrays), global `results`,
     * and `site_errors`, with safe fallback to the 4 baseline sites on older/offline bridges.
     */
    val availableSourceFilters: List<SourceFilter>
        get() {
            val ordered = LinkedHashMap<String, SourceFilter>()
            fun register(rawId: String?, rawName: String? = null) {
                val id = SourceFilter.normalizeSiteId(rawId) ?: return
                val existing = ordered[id]
                val resolved = SourceFilter.resolveDisplayName(id, rawName)
                if (existing == null) {
                    ordered[id] = SourceFilter(id, resolved)
                } else if (existing.label == id && resolved != id) {
                    ordered[id] = SourceFilter(id, resolved)
                }
            }

            if (bridgeSites.isNotEmpty()) {
                for ((id, site) in bridgeSites) {
                    register(id, site.name)
                }
            } else {
                for (base in SourceFilter.DEFAULT_SITE_FILTERS) {
                    register(base.siteId, base.label)
                }
            }

            for ((rawKey, list) in ptSiteResults) {
                val candidateName = list.firstOrNull { !it.siteName.isNullOrBlank() }?.siteName
                register(rawKey, candidateName)
            }

            for (c in ptResults) {
                register(c.siteId, c.siteName)
            }

            for ((rawErrKey, rawErrVal) in ptSiteErrors) {
                if (rawErrVal.isBlank()) continue
                val cleanErrKey = SourceFilter.normalizeSiteId(rawErrKey) ?: continue
                val alreadyMatched = ordered.values.any { f ->
                    f.siteId.equals(cleanErrKey, ignoreCase = true) ||
                        f.label.equals(rawErrKey.trim(), ignoreCase = true)
                }
                if (!alreadyMatched) {
                    register(cleanErrKey, rawErrKey)
                }
            }

            return buildList(ordered.size + 1) {
                add(SourceFilter.ALL)
                addAll(ordered.values)
            }
        }

    /** Candidates for the currently selected filter tab (global `results` or per-provider `site_results`). */
    val currentSourceCandidates: List<PtTorrentCandidate>
        get() = when (val sid = selectedSourceFilter.siteId) {
            null -> ptResults
            else -> ptSiteResults[sid].orEmpty()
        }

    /** Both global `全部` and each individual site tab show top 10 by default. */
    val activeSourceResultLimit: Int
        get() = if (selectedSourceFilter.isAll) {
            SearchViewModel.TOP_PT_RESULTS_LIMIT
        } else {
            SearchViewModel.SITE_PT_RESULTS_LIMIT
        }

    val visiblePtResults: List<PtTorrentCandidate>
        get() = if (ptShowAllResults) currentSourceCandidates
        else currentSourceCandidates.take(activeSourceResultLimit)

    val hiddenPtResultCount: Int
        get() = (currentSourceCandidates.size - activeSourceResultLimit).coerceAtLeast(0)

    fun resultCountFor(filter: SourceFilter): Int = when (val sid = filter.siteId) {
        null -> ptResults.size
        else -> ptSiteResults[sid]?.size ?: 0
    }

    fun siteStatusFor(filter: SourceFilter): BridgeSiteStatus? =
        filter.siteId?.let { bridgeSites[it] }

    /**
     * Honors optional server-provided `status.sites[].recent_only` when present;
     * falls back to known recent-feed sites (`1ptba`, `52pt`, `pthive`) when missing.
     * Never applies to `全部`.
     */
    fun isSiteRecentOnly(filter: SourceFilter): Boolean {
        val sid = filter.siteId ?: return false
        val explicit = bridgeSites[sid]?.recentOnly
        if (explicit != null) return explicit
        return filter.isRecentListingOnly
    }

    fun siteErrorFor(filter: SourceFilter): String? {
        val sid = filter.siteId ?: return null
        val normLabel = filter.label.trim()
        for ((rawKey, rawVal) in ptSiteErrors) {
            val k = rawKey.trim()
            val v = rawVal.trim()
            if (k.isEmpty() || v.isEmpty()) continue
            if (k.equals(sid, ignoreCase = true) || k.equals(normLabel, ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    /** True only when DIC is actually unavailable/needs manual fallback on the DIC tab. */
    val isDicManualFallbackNeeded: Boolean
        get() {
            if (!selectedSourceFilter.isDic) return false
            if (!bridgeConfigured) return true
            if (siteErrorFor(SourceFilter.DIC) != null) return true
            val dicStatus = bridgeSites[SourceFilter.DIC_ID]
            return dicStatus == null || !dicStatus.enabled || !dicStatus.ok || dicStatus.isPhoneOnly
        }

    val selectedSelectionIds: Set<String>
        get() = selectedQueue.mapTo(HashSet()) { it.selectionId }

    val selectedReleaseKeys: Set<String>
        get() = selectedQueue.mapTo(HashSet()) { it.releaseKey }

    val showDicBrowserHint: Boolean
        get() = ptSiteErrors.keys.any {
            val k = it.trim()
            k.equals(SourceFilter.DIC_ID, ignoreCase = true) || k.equals(SourceFilter.DIC.label, ignoreCase = true)
        } || bridgeDicAuthFailed

    val showMteamBrowserHint: Boolean
        get() = ptPanelOpen && (
            !bridgeSelectedDownload ||
                bridgeMteamAuthFailed ||
                siteErrorFor(SourceFilter.MTEAM) != null ||
                (ptSearched && ptResults.any { it.siteId.equals(SourceFilter.MTEAM_ID, ignoreCase = true) && it.selectionId.isNullOrBlank() })
            )

    /** True ONLY after a non-blank query completes cleanly with zero library matches and no error. */
    val isConfirmedEmpty: Boolean
        get() = query.isNotBlank() &&
            searched &&
            !localBusy &&
            !remoteBusy &&
            searchError == null &&
            result.artists.isEmpty() &&
            result.albums.isEmpty() &&
            rankedSongs.isEmpty()

    /** True when manual PT search returned results from some providers while others errored. */
    val hasPartialPtFailure: Boolean
        get() = ptSearched && !ptBusy && ptError == null &&
            ptResults.isNotEmpty() && ptSiteErrors.isNotEmpty()

    /** True when manual PT search returned zero results AND one or more providers errored (not confirmed empty). */
    val isPtAllProvidersFailed: Boolean
        get() = ptSearched && !ptBusy && ptError == null &&
            ptResults.isEmpty() && ptSiteErrors.isNotEmpty()

    /** True ONLY when manual PT search completed cleanly with zero results and zero provider errors. */
    val isPtConfirmedEmpty: Boolean
        get() = ptSearched && !ptBusy && ptError == null &&
            ptResults.isEmpty() && ptSiteErrors.isEmpty()
}

private fun PtTorrentCandidate.toSelectedItem(query: String): SelectedPtItem {
    val isDic = siteId.equals("dic", ignoreCase = true)
    val eligible = isDic && willUseCoupon && !isFreeleech
    return SelectedPtItem(
        selectionId = selectionId!!.trim(),
        releaseKey = stableReleaseKey,
        siteId = siteId.trim().lowercase(),
        title = title,
        siteName = siteName,
        qualityBadge = qualityBadge,
        sizeBytes = sizeBytes,
        searchQuery = query,
        isFreeleech = isFreeleech,
        couponEligible = eligible,
        useCoupon = eligible,
        couponNote = couponNote?.takeIf { it.isNotBlank() },
        formatIncompatible = SearchViewModel.isFormatIncompatible(this),
    )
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
