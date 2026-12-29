package com.colamusic.feature.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.AudioQualityTier
import com.colamusic.core.model.RankedSongGroup
import com.colamusic.core.model.Song
import com.colamusic.core.model.SongQualityRanker
import com.colamusic.core.network.bridge.ColaJob
import com.colamusic.core.network.bridge.ColaTrackRef
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.SectionHeader
import com.colamusic.core.ui.SongRowSkeleton
import kotlinx.coroutines.delay
import java.util.Locale

private const val OFFICIAL_MTEAM_URL = "https://kp.m-team.cc/"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onOpenNowPlaying: () -> Unit,
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onOpenBridgeSettings: () -> Unit = {},
    vm: SearchViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by vm.recentQueries.collectAsStateWithLifecycle()
    val rememberHistory by vm.rememberHistory.collectAsStateWithLifecycle()
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyboard = LocalSoftwareKeyboardController.current

    val torrentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            val resolved = uris.mapIndexed { idx, uri ->
                uri to resolveDisplayName(context, uri, fallback = "selection-${idx + 1}.torrent")
            }
            vm.inspectTorrentUris(resolved)
        }
    }

    LaunchedEffect(lifecycleOwner, state.bridgeConfigured) {
        if (!state.bridgeConfigured) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.refreshBridgeCapabilitiesAndJobs()
        }
    }

    LaunchedEffect(lifecycleOwner, state.bridgeConfigured, state.hasActiveColaJobs) {
        if (!state.bridgeConfigured || !state.hasActiveColaJobs) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.pollColaJobsWhileActive()
                val cur = vm.state.value
                if (!cur.bridgeConfigured || !cur.hasActiveColaJobs) break
                delay(SearchViewModel.JOB_POLL_RESUME_PAUSE_MS)
                val afterPause = vm.state.value
                if (!afterPause.bridgeConfigured || !afterPause.hasActiveColaJobs) break
            }
        }
    }

    // Isolated single-item direct download confirmation (never submits unrelated checked items)
    val singleDownload = state.pendingSingleDownload
    if (singleDownload != null) {
        val singleCouponSpend = if (singleDownload.canToggleCoupon && singleDownload.useCoupon) 1 else 0
        val dicTokens = state.dicFlTokens
        val singleOverBudget = dicTokens != null && singleCouponSpend > dicTokens
        SelectedDownloadConfirmDialog(
            items = listOf(singleDownload),
            totalBytes = singleDownload.sizeBytes.coerceAtLeast(0L),
            dicFlTokens = state.dicFlTokens,
            plannedCouponSpend = singleCouponSpend,
            isCouponOverBudget = singleOverBudget,
            onToggleCoupon = vm::toggleSelectedItemCoupon,
            onRemoveItem = { vm.dismissConfirmSingleDownload() },
            onRefreshExpired = vm::refreshExpiredSelection,
            onClearFailed = vm::dismissConfirmSingleDownload,
            onClearAll = vm::dismissConfirmSingleDownload,
            onOpenBridgeSettings = {
                vm.dismissConfirmSingleDownload()
                onOpenBridgeSettings()
            },
            onConfirm = vm::confirmSingleDownload,
            onDismiss = vm::dismissConfirmSingleDownload,
        )
    } else if (state.confirmingSelectedQueue && state.selectedQueue.isNotEmpty()) {
        // Final explicit confirmation dialog for manually checked multi-select queue
        SelectedDownloadConfirmDialog(
            items = state.selectedQueue,
            totalBytes = state.selectedTotalBytes,
            dicFlTokens = state.dicFlTokens,
            plannedCouponSpend = state.plannedDicCouponSpend,
            isCouponOverBudget = state.isDicCouponOverBudget,
            onToggleCoupon = vm::toggleSelectedItemCoupon,
            onRemoveItem = vm::removeSelectedItem,
            onRefreshExpired = vm::refreshExpiredSelection,
            onClearFailed = vm::clearFailedSelections,
            onClearAll = vm::clearSelectedQueue,
            onOpenBridgeSettings = {
                vm.dismissConfirmSelectedQueue()
                onOpenBridgeSettings()
            },
            onConfirm = vm::confirmSubmitSelectedQueue,
            onDismiss = vm::dismissConfirmSelectedQueue,
        )
    }

    // Explicit confirmation dialog for local .torrent file import (picker or Open/Share handoff)
    if (state.pendingTorrentImports.isNotEmpty()) {
        TorrentImportConfirmDialog(
            files = state.pendingTorrentImports,
            onConfirm = vm::confirmTorrentImports,
            onDismiss = vm::dismissPendingTorrentImports,
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // 1. Clean compact header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "搜索",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            // Collapsible history toggle (hidden by default)
            IconButton(
                onClick = { vm.toggleHistoryExpanded() },
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    Icons.Default.History,
                    contentDescription = "搜索历史",
                    tint = if (state.historyExpanded) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            // Collapsible download tasks toggle (hidden by default)
            if (state.bridgeConfigured) {
                val badgeCount = state.activeColaJobCount
                Surface(
                    onClick = { vm.toggleColaTasks() },
                    shape = RoundedCornerShape(18.dp),
                    color = if (state.colaTasksOpen) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "下载任务",
                            tint = if (state.colaTasksOpen) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            if (badgeCount > 0) "任务 $badgeCount" else "任务",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (state.colaTasksOpen) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
            }
            IconButton(
                onClick = vm::scanAndRefresh,
                enabled = !state.scanning,
                modifier = Modifier.size(38.dp),
            ) {
                if (state.scanning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(17.dp))
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "刷新曲库",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // 2. Crisp rounded search field with IME Search submit
        OutlinedTextField(
            value = state.query,
            onValueChange = vm::updateQuery,
            placeholder = { Text("歌曲、专辑、艺术家", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = {
                Icon(
                    Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { vm.updateQuery("") }) {
                        Icon(Icons.Default.Close, contentDescription = "清空", modifier = Modifier.size(18.dp))
                    }
                }
            } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    keyboard?.hide()
                    vm.submitQuery()
                },
            ),
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        // 3. Single compact action strip (no walls of help text)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalButton(
                onClick = {
                    keyboard?.hide()
                    vm.searchPt()
                },
                enabled = !state.ptBusy,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                if (state.ptBusy) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                } else {
                    Icon(Icons.Default.CloudQueue, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text("搜索更多音源", style = MaterialTheme.typography.labelLarge)
            }

            if (state.bridgeSelectedDownload && state.selectedQueue.isNotEmpty()) {
                Button(
                    onClick = vm::requestConfirmSelectedQueue,
                    enabled = !state.selectedSubmitBusy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    if (state.selectedSubmitBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp),
                        )
                    } else {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text("已选 ${state.selectedQueue.size} 项 · 下载", style = MaterialTheme.typography.labelLarge)
                }
            }

            if (state.bridgeConfigured && state.bridgeManualImport) {
                OutlinedButton(
                    onClick = {
                        torrentPicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                    },
                    enabled = !state.torrentImportBusy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入文件", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (state.busy || state.ptBusy || state.scanning || state.selectedSubmitBusy || state.torrentImportBusy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.dp),
            )
        }

        state.scanStatusText?.let { scanMsg ->
            Text(
                scanMsg,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 3.dp),
            )
        }

        state.actionBanner?.takeIf { it.isNotBlank() }?.let { msg ->
            CompactBanner(text = msg, isError = false, onDismiss = vm::clearBanner)
        }

        state.fnosActionError?.takeIf { it.isNotBlank() }?.let { err ->
            CompactBanner(text = err, isError = true, onDismiss = vm::clearFnosError)
        }

        val hasAnyLibraryResult = state.result.artists.isNotEmpty() ||
            state.result.albums.isNotEmpty() ||
            state.rankedSongs.isNotEmpty()

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            // Collapsible Search History Drawer (hidden by default)
            if (state.historyExpanded) {
                item(key = "collapsible-history") {
                    CollapsibleHistoryCard(
                        recent = recent,
                        rememberHistory = rememberHistory,
                        onSelectQuery = {
                            keyboard?.hide()
                            vm.runRecent(it)
                        },
                        onRemoveQuery = vm::removeRecent,
                        onClearAll = vm::clearRecent,
                        onToggleRemember = vm::setRememberHistory,
                        onClose = { vm.toggleHistoryExpanded(false) },
                    )
                }
            }

            // Per-item batch summary only when failures occurred
            state.lastBatchSummary?.takeIf { it.failures.isNotEmpty() }?.let { summary ->
                item(key = "batch-summary-card") {
                    BatchSummaryCard(
                        summary = summary,
                        hasRemainingQueue = state.selectedQueue.isNotEmpty() && !state.selectedSubmitBusy,
                        onReviewRemaining = vm::requestConfirmSelectedQueue,
                        onDismiss = vm::clearBatchSummary,
                    )
                }
            }

            // Collapsible Download Tasks section (user-opened only, zero clutter on default search)
            if (state.bridgeConfigured && state.colaTasksOpen) {
                item(key = "download-tasks-panel") {
                    DownloadTasksSectionCard(
                        jobs = state.visibleColaJobs,
                        activeCount = state.activeColaJobCount,
                        failedCount = state.failedColaJobCount,
                        loading = state.colaJobsLoading,
                        error = state.colaJobsError,
                        scanning = state.scanning,
                        playingTrackId = state.playingTrackId,
                        onRefreshJobs = { vm.refreshColaJobs() },
                        onScanLibrary = vm::scanAndRefresh,
                        onPlayTrack = { track -> vm.playReadyTrack(track, onOpenNowPlaying) },
                        onRetryJobSearch = vm::retryFailedJobSearch,
                        onClearFailed = vm::clearFailedColaJobs,
                        onDismissJob = vm::dismissColaJob,
                        onDismiss = { vm.toggleColaTasks(false) },
                    )
                }
            }

            // Distinct Scope 1: Extended Sources (shown ONLY when user opens 搜索更多音源)
            if (state.ptPanelOpen) {
                item(key = "extended-sources-panel") {
                    ExtendedSourcesPanel(
                        state = state,
                        onSelectFilter = vm::selectSourceFilter,
                        onRetry = vm::searchPt,
                        onDismiss = vm::dismissPtPanel,
                        onOpenBridgeSettings = onOpenBridgeSettings,
                        onToggleSelect = vm::togglePtSelection,
                        onDirectDownload = vm::requestSingleSelectDownload,
                        onToggleShowAll = vm::toggleShowAllPtResults,
                        onPickFiles = {
                            torrentPicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                        },
                        onOpenOfficialSite = { url -> openSafeBrowserUrl(context, url) },
                    )
                }
            }

            // Optional one-tap normalized query chip (manual only)
            val suggested = state.suggestedAlternateQuery
            if (state.query.isNotBlank() && state.searched && !suggested.isNullOrBlank()) {
                item(key = "suggested-norm") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AssistChip(
                            onClick = { vm.applySuggestedQuery(suggested) },
                            label = { Text("改搜「$suggested」") },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                        )
                    }
                }
            }

            // Distinct Scope 2: Local Library
            if (state.query.isBlank()) {
                if (!state.ptPanelOpen && !state.colaTasksOpen && !state.historyExpanded) {
                    item(key = "initial-empty") {
                        EmptyStateView(
                            icon = Icons.Default.Search,
                            title = "搜索曲库",
                            subtitle = "输入歌曲、歌手或专辑名；未入库时点「搜索更多音源」。",
                        )
                    }
                }
            } else if (state.busy && !hasAnyLibraryResult) {
                items(4, key = { "skel-$it" }) { SongRowSkeleton() }
            }

            state.searchError?.let { err ->
                item(key = "search-error") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "曲库搜索失败：$err",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.submitQuery() }) { Text("重试") }
                        }
                    }
                }
            }

            if (hasAnyLibraryResult) {
                item(key = "local-scope-divider") {
                    ScopeHeaderRow(
                        title = "我的曲库",
                        trailing = if (state.remoteBusy) "查询中…" else null,
                    )
                }
            }

            if (state.rankedSongs.isNotEmpty()) {
                val topGroup = state.rankedSongs.first()
                item(key = "best-match-hero") {
                    BestLibraryMatchCard(
                        group = topGroup,
                        coverUrl = remember(topGroup.best.coverArt) { vm.coverUrl(topGroup.best.coverArt) },
                        onPlayBest = {
                            vm.playGroup(0)
                            onOpenNowPlaying()
                        },
                    )
                }
                item(key = "sec-songs") {
                    SectionHeader("歌曲（${state.rankedSongs.size}）")
                }
                itemsIndexed(state.rankedSongs, key = { _, g -> "sg-${g.best.id}" }) { idx, group ->
                    val s = group.best
                    val cover = remember(s.coverArt) { vm.coverUrl(s.coverArt) }
                    val isPlaying = currentSong?.id == s.id
                    val expanded = expandedGroups[s.id] == true

                    Column {
                        RankedSongRow(
                            song = s,
                            coverUrl = cover,
                            badge = group.badge,
                            tier = group.tier,
                            alternateCount = group.alternates.size,
                            expanded = expanded,
                            isPlaying = isPlaying,
                            onClick = {
                                vm.playGroup(idx)
                                onOpenNowPlaying()
                            },
                            onToggleAlternates = { expandedGroups[s.id] = !expanded },
                        )
                        if (expanded && group.alternates.isNotEmpty()) {
                            group.alternates.forEach { alt ->
                                AlternateSongRow(
                                    song = alt,
                                    isPlaying = currentSong?.id == alt.id,
                                    onClick = {
                                        vm.playSpecificSong(alt)
                                        onOpenNowPlaying()
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (state.result.albums.isNotEmpty()) {
                item(key = "sec-albums") {
                    SectionHeader("专辑（${state.result.albums.size}）")
                }
                items(state.result.albums, key = { "al-${it.id}" }) { al ->
                    val cover = remember(al.coverArt) { vm.coverUrl(al.coverArt) }
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(al.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                ColaFormatters.joinMeta(al.artist, al.year?.takeIf { it > 0 }?.toString()),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = {
                            CoverArt(
                                url = cover,
                                contentDescription = al.name,
                                shape = RoundedCornerShape(8.dp),
                                placeholderIcon = Icons.Default.Album,
                                iconSize = 22.dp,
                                modifier = Modifier.size(46.dp),
                            )
                        },
                        modifier = Modifier.clickable { onAlbumClick(al) },
                    )
                }
            }

            if (state.result.artists.isNotEmpty()) {
                item(key = "sec-artists") {
                    SectionHeader("艺术家（${state.result.artists.size}）")
                }
                items(state.result.artists, key = { "a-${it.id}" }) { a ->
                    val cover = remember(a.coverArt) { vm.coverUrl(a.coverArt) }
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = {
                            Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = if (a.albumCount > 0) {
                            { Text("${a.albumCount} 张专辑") }
                        } else null,
                        leadingContent = {
                            CoverArt(
                                url = cover,
                                contentDescription = a.name,
                                shape = CircleShape,
                                placeholderIcon = Icons.Default.Person,
                                iconSize = 22.dp,
                                modifier = Modifier.size(44.dp),
                            )
                        },
                        modifier = Modifier.clickable { onArtistClick(a) },
                    )
                }
            }

            // Confirmed empty in local library
            if (state.isConfirmedEmpty && !state.ptPanelOpen) {
                item(key = "no-results-local") {
                    EmptyStateView(
                        icon = Icons.Default.SearchOff,
                        title = "曲库未找到「${state.query}」",
                        subtitle = "刚导入可点「刷新曲库」，或点「搜索更多音源」。",
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    ) {
                        FilledTonalButton(
                            onClick = vm::scanAndRefresh,
                            enabled = !state.scanning,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.scanning) "扫库中…" else "刷新曲库")
                        }
                        Button(
                            onClick = vm::searchPt,
                            enabled = !state.ptBusy,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.CloudQueue, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("搜索更多音源")
                        }
                    }
                }
            }
        }

        // Sticky bottom selection & submission progress bar (never overlaps list content)
        val showBottomSelectionBar = state.submitProgress != null ||
            (state.bridgeSelectedDownload && state.selectedQueue.isNotEmpty())
        AnimatedVisibility(
            visible = showBottomSelectionBar,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            DownloadSelectionBar(
                selectedCount = state.selectedQueue.size,
                totalBytes = state.selectedTotalBytes,
                failedCount = state.failedSelectionCount,
                plannedCouponSpend = state.plannedDicCouponSpend,
                submitProgress = state.submitProgress,
                busy = state.selectedSubmitBusy || state.torrentImportBusy,
                onReviewConfirm = vm::requestConfirmSelectedQueue,
                onClear = vm::clearSelectedQueue,
            )
        }
    }
}

@Composable
private fun ScopeHeaderRow(
    title: String,
    trailing: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(10.dp))
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )
        if (!trailing.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                trailing,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CollapsibleHistoryCard(
    recent: List<String>,
    rememberHistory: Boolean,
    onSelectQuery: (String) -> Unit,
    onRemoveQuery: (String) -> Unit,
    onClearAll: () -> Unit,
    onToggleRemember: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.History,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "最近搜索",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (rememberHistory && recent.isNotEmpty()) {
                    TextButton(
                        onClick = onClearAll,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text("清空", style = MaterialTheme.typography.labelMedium)
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "收起", modifier = Modifier.size(16.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "记住搜索历史",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = rememberHistory,
                    onCheckedChange = onToggleRemember,
                )
            }

            if (!rememberHistory) {
                Text(
                    "已关闭记录，搜索词不会保存。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (recent.isEmpty()) {
                Text(
                    "暂无历史记录。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                recent.forEach { q ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectQuery(q) }
                            .padding(start = 6.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            q,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { onRemoveQuery(q) },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "删除记录",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtendedSourcesPanel(
    state: SearchState,
    onSelectFilter: (SourceFilter) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenBridgeSettings: () -> Unit,
    onToggleSelect: (PtTorrentCandidate) -> Unit,
    onDirectDownload: (PtTorrentCandidate) -> Unit,
    onToggleShowAll: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenOfficialSite: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CloudQueue,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "更多音源",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (state.selectedSourceFilter.isDic && state.dicFlTokens != null) {
                    SmallBadge(
                        text = "令牌 ${state.dicFlTokens}",
                        container = MaterialTheme.colorScheme.primaryContainer,
                        content = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(16.dp))
                }
            }

            if (!state.bridgeConfigured) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "尚未配置扩展音源服务。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = onOpenBridgeSettings,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("设置", style = MaterialTheme.typography.labelMedium)
                    }
                }
                return@Column
            }

            // Width-adaptive dynamic source filter chips: `全部` first + all configured/discovered sites
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.availableSourceFilters.forEach { filter ->
                    val selected = state.selectedSourceFilter.siteId == filter.siteId
                    val count = state.resultCountFor(filter)
                    val siteErr = state.siteErrorFor(filter)
                    val siteStatus = state.siteStatusFor(filter)
                    val offline = siteErr != null || (siteStatus != null && !siteStatus.ok && !siteStatus.isPhoneOnly)
                    val chipText = buildString {
                        append(filter.label)
                        if (state.ptSearched && !state.ptBusy && state.ptError == null) {
                            if (count > 0) append(" $count")
                        }
                    }

                    Surface(
                        onClick = { onSelectFilter(filter) },
                        shape = RoundedCornerShape(20.dp),
                        color = when {
                            selected -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = if (!selected && offline) {
                            BorderStroke(0.6.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f))
                        } else null,
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 180.dp)
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (offline && !selected) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.error),
                                )
                            }
                            Text(
                                text = chipText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Concise tab-specific scope caption matching active tab's recent_only capability (or 1PTBA/52PT/PTHive fallback)
            if (state.isSiteRecentOnly(state.selectedSourceFilter)) {
                Text(
                    "仅检索最近 50 条音乐发布",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when {
                state.ptBusy -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "正在搜索「${state.query}」…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.ptError != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.ptError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRetry) { Text("重试") }
                    }
                }
                state.ptSearched -> {
                    val activeFilter = state.selectedSourceFilter
                    val visible = state.visiblePtResults
                    val activeSiteError = state.siteErrorFor(activeFilter)
                    val activeSiteStatus = state.siteStatusFor(activeFilter)

                    // Show concise error / offline / neutral status for active filter
                    if (activeFilter.isAll && state.ptSiteErrors.isNotEmpty()) {
                        Text(
                            "部分站点异常：" + state.ptSiteErrors.entries.joinToString("；") { "${it.key}: ${it.value}" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (activeSiteError != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${activeFilter.label}：$activeSiteError",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onRetry) { Text("重试") }
                        }
                    } else if (activeSiteStatus != null && !activeSiteStatus.enabled) {
                        Text(
                            activeSiteStatus.message.ifBlank { "${activeFilter.label} 尚未在服务端启用" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (activeSiteStatus != null && !activeSiteStatus.ok && !activeSiteStatus.isPhoneOnly) {
                        Text(
                            activeSiteStatus.message.ifBlank { "${activeFilter.label} 当前离线或未就绪" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    // Candidate list (top 10 for ALL and each site by default)
                    if (visible.isNotEmpty()) {
                        if (!state.bridgeSelectedDownload) {
                            Text(
                                "当前服务为只读浏览模式，可在设置中检查或使用文件导入。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val selectedIds = state.selectedSelectionIds
                        val selectedReleaseKeys = state.selectedReleaseKeys
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            visible.forEach { candidate ->
                                val sid = candidate.selectionId?.trim()
                                val directEnabled = state.bridgeSelectedDownload && !sid.isNullOrBlank()
                                val isSelected = directEnabled && (
                                    sid in selectedIds || candidate.stableReleaseKey in selectedReleaseKeys
                                    )
                                ExtendedCandidateCard(
                                    candidate = candidate,
                                    showSourceBadge = activeFilter.isAll,
                                    directDownloadEnabled = directEnabled,
                                    isMetadataOnly = candidate.qualityBadge.trim() == "仅目录",
                                    isSelected = isSelected,
                                    isDownloading = state.isCandidateActiveInTasks(candidate),
                                    isFormatIncompatible = state.isCandidateFormatIncompatible(candidate),
                                    busy = state.selectedSubmitBusy,
                                    onToggleSelect = { onToggleSelect(candidate) },
                                    onDirectDownload = { onDirectDownload(candidate) },
                                )
                            }
                        }
                        if (state.hiddenPtResultCount > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                TextButton(onClick = onToggleShowAll) {
                                    Text(
                                        if (state.ptShowAllResults) "仅看前 ${state.activeSourceResultLimit} 项"
                                        else "展开其余 ${state.hiddenPtResultCount} 项",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    } else if (activeSiteError == null) {
                        val emptyText = when {
                            state.isSiteRecentOnly(activeFilter) ->
                                "${activeFilter.label} 最近 50 条音乐发布中未找到「${state.query}」"
                            activeFilter.isAll ->
                                "未找到「${state.query}」，可尝试「歌手 专辑名」"
                            activeSiteStatus != null && (!activeSiteStatus.enabled || (!activeSiteStatus.ok && !activeSiteStatus.isPhoneOnly)) -> null
                            else ->
                                "${activeFilter.label} 暂无「${state.query}」的匹配结果"
                        }
                        emptyText?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Hide DIC-only phone manual links unless DIC actually needs fallback
                    if (state.isDicManualFallbackNeeded) {
                        val dicSearchUrl = remember(state.query) { DicBrowserUrls.searchUrl(state.query) }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onOpenOfficialSite(DicBrowserUrls.LOGIN_URL) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("DIC 登录", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = { dicSearchUrl?.let(onOpenOfficialSite) },
                                enabled = dicSearchUrl != null,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("DIC 站内搜索", style = MaterialTheme.typography.labelMedium)
                            }
                            if (state.bridgeManualImport) {
                                FilledTonalButton(
                                    onClick = onPickFiles,
                                    enabled = !state.torrentImportBusy,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("选择文件", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    } else if (activeFilter.isMteam && state.showMteamBrowserHint) {
                        OutlinedButton(
                            onClick = { onOpenOfficialSite(OFFICIAL_MTEAM_URL) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("打开 M-Team 官网", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtendedCandidateCard(
    candidate: PtTorrentCandidate,
    showSourceBadge: Boolean,
    directDownloadEnabled: Boolean,
    isMetadataOnly: Boolean,
    isSelected: Boolean,
    isDownloading: Boolean,
    isFormatIncompatible: Boolean,
    busy: Boolean,
    onToggleSelect: () -> Unit,
    onDirectDownload: () -> Unit,
) {
    val isDic = candidate.siteId.equals("dic", ignoreCase = true)
    val checked = directDownloadEnabled && isSelected
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (checked) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.34f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (checked) 1.4.dp else 0.5.dp,
            color = if (checked) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (directDownloadEnabled) Modifier.clickable(enabled = !busy, onClick = onToggleSelect)
                else Modifier
            ),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    candidate.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (directDownloadEnabled) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (checked) {
                            SmallBadge(
                                text = "已选",
                                container = MaterialTheme.colorScheme.primary,
                                content = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                        Icon(
                            imageVector = if (checked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = if (checked) "已勾选" else "勾选",
                            tint = if (checked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showSourceBadge) {
                        SmallBadge(
                            text = candidate.siteName,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    SmallBadge(
                        text = candidate.qualityBadge,
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        content = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    if (candidate.sizeBytes > 0L) {
                        SmallBadge(
                            text = formatBytes(candidate.sizeBytes),
                            container = MaterialTheme.colorScheme.surfaceContainerHigh,
                            content = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (candidate.isFreeleech) {
                        SmallBadge(
                            text = "免费",
                            container = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            content = MaterialTheme.colorScheme.primary,
                        )
                    } else if (isDic && candidate.willUseCoupon) {
                        SmallBadge(
                            text = "可用令牌",
                            container = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            content = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (isFormatIncompatible) {
                        SmallBadge(
                            text = "格式提示",
                            container = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            content = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (isDownloading) {
                        SmallBadge(
                            text = "下载中",
                            container = MaterialTheme.colorScheme.primaryContainer,
                            content = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else if (!directDownloadEnabled && !isMetadataOnly) {
                        SmallBadge(
                            text = "暂不可直下",
                            container = MaterialTheme.colorScheme.surfaceContainerHigh,
                            content = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (directDownloadEnabled) {
                    FilledTonalButton(
                        onClick = onDirectDownload,
                        enabled = !busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isDownloading) "再下" else "下载", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadSelectionBar(
    selectedCount: Int,
    totalBytes: Long,
    failedCount: Int,
    plannedCouponSpend: Int,
    submitProgress: BatchSubmitProgress?,
    busy: Boolean,
    onReviewConfirm: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (submitProgress != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                    Text(
                        "正在提交 ${submitProgress.currentIndex}/${submitProgress.totalCount}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        submitProgress.currentTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                val fraction = (submitProgress.currentIndex.toFloat() / submitProgress.totalCount.coerceAtLeast(1)).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = !busy, onClick = onReviewConfirm),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "已选 $selectedCount 项",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (totalBytes > 0L) {
                            Text(
                                "· ${formatBytes(totalBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (failedCount > 0) {
                            SmallBadge(
                                text = "$failedCount 项待处理",
                                container = MaterialTheme.colorScheme.errorContainer,
                                content = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        if (plannedCouponSpend > 0) {
                            SmallBadge(
                                text = "DIC 令牌 ×$plannedCouponSpend",
                                container = MaterialTheme.colorScheme.primaryContainer,
                                content = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        if (failedCount == 0 && plannedCouponSpend == 0) {
                            Text(
                                "点右侧核对后开始下载",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onClear,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("清空", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = onReviewConfirm,
                    enabled = !busy && selectedCount > 0,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (failedCount > 0) "处理并下载" else "确认下载", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedDownloadConfirmDialog(
    items: List<SelectedPtItem>,
    totalBytes: Long,
    dicFlTokens: Int?,
    plannedCouponSpend: Int,
    isCouponOverBudget: Boolean,
    onToggleCoupon: (String) -> Unit,
    onRemoveItem: (String) -> Unit,
    onRefreshExpired: (SelectedPtItem) -> Unit,
    onClearFailed: () -> Unit,
    onClearAll: () -> Unit,
    onOpenBridgeSettings: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasDicItem = items.any { it.isDic }
    val failedCount = items.count { it.hasFailed }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("确认下载", modifier = Modifier.weight(1f))
                if (failedCount > 0 && failedCount < items.size) {
                    TextButton(
                        onClick = onClearFailed,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("清除失败", style = MaterialTheme.typography.labelMedium)
                    }
                }
                TextButton(
                    onClick = onClearAll,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("清空", style = MaterialTheme.typography.labelMedium)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    buildString {
                        append("已选 ${items.size} 项已授权音源")
                        if (totalBytes > 0L) append("（共 ${formatBytes(totalBytes)}）")
                        append("，确认后提交到服务器曲库。")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (hasDicItem && dicFlTokens != null) {
                    val containerColor = if (isCouponOverBudget) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    }
                    val contentColor = if (isCouponOverBudget) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = containerColor,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (isCouponOverBudget) Icons.Default.WarningAmber else Icons.Default.ConfirmationNumber,
                                    contentDescription = null,
                                    tint = if (isCouponOverBudget) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "DIC 免费令牌：预计使用 $plannedCouponSpend 张 / 余额 $dicFlTokens 张",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = contentColor,
                                )
                            }
                            if (isCouponOverBudget) {
                                Text(
                                    "预计消耗超出余额，请先取消勾选部分令牌以免提交失败。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = contentColor,
                                )
                            }
                        }
                    }
                }

                items.forEachIndexed { idx, item ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    buildString {
                                        append(item.siteName)
                                        append(" · ")
                                        append(item.qualityBadge)
                                        if (item.sizeBytes > 0L) {
                                            append(" · ")
                                            append(formatBytes(item.sizeBytes))
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { onRemoveItem(item.selectionId) },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "移除",
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }

                        if (item.formatIncompatible) {
                            Text(
                                "提示：该格式（如 DSD/ISO/APE）在手机端可能无法直接无损播放。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        // Per-item inline failure diagnostic & contextual recovery action
                        item.lastError?.let { errMsg ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        "上次提交失败：$errMsg",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        when (item.failureKind) {
                                            DownloadFailureKind.EXPIRED_SELECTION -> {
                                                OutlinedButton(
                                                    onClick = { onRefreshExpired(item) },
                                                    shape = RoundedCornerShape(8.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                ) {
                                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(13.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("重新搜索刷新", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            DownloadFailureKind.COUPON_UNAVAILABLE -> {
                                                if (item.canToggleCoupon && item.useCoupon) {
                                                    OutlinedButton(
                                                        onClick = { onToggleCoupon(item.selectionId) },
                                                        shape = RoundedCornerShape(8.dp),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    ) {
                                                        Text("改用普通下载", style = MaterialTheme.typography.labelSmall)
                                                    }
                                                }
                                            }
                                            DownloadFailureKind.AUTH_OR_CONFIG -> {
                                                OutlinedButton(
                                                    onClick = onOpenBridgeSettings,
                                                    shape = RoundedCornerShape(8.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                ) {
                                                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(13.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("检查服务设置", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            DownloadFailureKind.DUPLICATE_OR_CONFLICT -> {
                                                OutlinedButton(
                                                    onClick = { onRemoveItem(item.selectionId) },
                                                    shape = RoundedCornerShape(8.dp),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                ) {
                                                    Text("移除此项", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            else -> Unit
                                        }
                                    }
                                }
                            }
                        }

                        // DIC-only freeleech token opt-in control (never shown for other providers)
                        if (item.isDic) {
                            when {
                                item.isFreeleech -> {
                                    Text(
                                        "已免费，无需消耗令牌",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                item.couponEligible -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onToggleCoupon(item.selectionId) }
                                            .padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = item.useCoupon,
                                            onCheckedChange = { onToggleCoupon(item.selectionId) },
                                            modifier = Modifier.size(24.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Column {
                                            Text(
                                                "使用 DIC 免费令牌",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            item.couponNote?.let { note ->
                                                Text(
                                                    note,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    Text(
                                        item.couponNote ?: "不适用免费令牌，确认后将按普通下载提交",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(if (failedCount > 0) "重新提交 (${items.size})" else "确认下载")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun TorrentImportConfirmDialog(
    files: List<PendingTorrentFile>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认下载") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "确认导入以下 ${files.size} 个已授权文件到服务器下载？",
                    style = MaterialTheme.typography.bodySmall,
                )
                files.take(6).forEach { f ->
                    Text(
                        "• ${f.fileName}（${formatBytes(f.sizeBytes)}）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (files.size > 6) {
                    Text(
                        "…以及其余 ${files.size - 6} 个文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text("确认下载") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun CompactBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer
                else MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, contentDescription = "关闭提示", modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun BatchSummaryCard(
    summary: BatchSubmitSummary,
    hasRemainingQueue: Boolean,
    onReviewRemaining: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "提交结果：成功 ${summary.succeededNames.size} 项，失败 ${summary.failures.size} 项",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(15.dp))
                }
            }
            summary.failures.forEach { (title, reason) ->
                Text(
                    "• $title：$reason",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hasRemainingQueue) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    FilledTonalButton(
                        onClick = onReviewRemaining,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Text("查看并处理失败项", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadTasksSectionCard(
    jobs: List<ColaJob>,
    activeCount: Int,
    failedCount: Int,
    loading: Boolean,
    error: String?,
    scanning: Boolean,
    playingTrackId: String?,
    onRefreshJobs: () -> Unit,
    onScanLibrary: () -> Unit,
    onPlayTrack: (ColaTrackRef) -> Unit,
    onRetryJobSearch: (ColaJob) -> Unit,
    onClearFailed: () -> Unit,
    onDismissJob: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "下载任务",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (activeCount > 0) {
                    SmallBadge(
                        text = "进行中 $activeCount",
                        container = MaterialTheme.colorScheme.primaryContainer,
                        content = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                if (failedCount > 0) {
                    SmallBadge(
                        text = "失败 $failedCount",
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (failedCount > 0) {
                    IconButton(
                        onClick = onClearFailed,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = "清空失败任务",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshJobs,
                    enabled = !loading,
                    modifier = Modifier.size(28.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新任务", modifier = Modifier.size(17.dp))
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "收起", modifier = Modifier.size(16.dp))
                }
            }

            if (error != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRefreshJobs) { Text("重试") }
                }
            } else if (jobs.isEmpty() && !loading) {
                Text(
                    "当前没有进行中的下载任务，已完成任务会自动清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                jobs.forEachIndexed { idx, job ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                    DownloadJobItem(
                        job = job,
                        scanning = scanning,
                        playingTrackId = playingTrackId,
                        onScanLibrary = onScanLibrary,
                        onPlayTrack = onPlayTrack,
                        onRetryJobSearch = { onRetryJobSearch(job) },
                        onDismissJob = { onDismissJob(job.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadJobItem(
    job: ColaJob,
    scanning: Boolean,
    playingTrackId: String?,
    onScanLibrary: () -> Unit,
    onPlayTrack: (ColaTrackRef) -> Unit,
    onRetryJobSearch: () -> Unit,
    onDismissJob: () -> Unit,
) {
    val normState = job.state.trim().lowercase()
    val (statusLabel, badgeContainer, badgeContent) = when (normState) {
        "queued" -> Triple("排队中", MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
        "downloading" -> Triple("下载中", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
        "indexing" -> Triple("正在加入曲库", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        "ready", "completed", "done", "finished", "seeding", "imported", "success", "succeeded" ->
            Triple("可播放", MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), MaterialTheme.colorScheme.primary)
        "error", "failed" -> Triple("下载失败", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        else -> Triple(job.state, MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurfaceVariant)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (job.isError) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            0.5.dp,
            if (job.isError) MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    job.name.ifBlank { "下载任务 ${job.id}" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SmallBadge(text = statusLabel, container = badgeContainer, content = badgeContent)
                IconButton(
                    onClick = onDismissJob,
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "隐藏任务",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            if (job.isActive) {
                val clamped = job.progress.coerceIn(0f, 1f)
                val indeterminate = normState == "queued" || (normState == "indexing" && clamped <= 0.01f)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (indeterminate) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { clamped },
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Text(
                            "${(clamped * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            job.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (job.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (normState == "indexing") {
                FilledTonalButton(
                    onClick = onScanLibrary,
                    enabled = !scanning,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (scanning) "扫库中…" else "刷新曲库", style = MaterialTheme.typography.labelMedium)
                }
            }

            if (job.isError) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (job.name.isNotBlank()) {
                        OutlinedButton(
                            onClick = onRetryJobSearch,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("重搜其他音源", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    TextButton(
                        onClick = onDismissJob,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text("移除", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (job.isReady) {
                if (job.tracks.isEmpty()) {
                    OutlinedButton(
                        onClick = onScanLibrary,
                        enabled = !scanning,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("刷新曲库", style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        job.tracks.forEach { track ->
                            val isLoadingThis = playingTrackId == track.id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = playingTrackId == null) { onPlayTrack(track) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            track.title.ifBlank { track.id },
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        track.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                                            Text(
                                                artist,
                                                style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { onPlayTrack(track) },
                                    enabled = playingTrackId == null,
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    if (isLoadingThis) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                    } else {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.width(3.dp))
                                    Text("播放", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
}

@Composable
private fun BestLibraryMatchCard(
    group: RankedSongGroup,
    coverUrl: String?,
    onPlayBest: () -> Unit,
) {
    val song = group.best
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(
                url = coverUrl,
                contentDescription = song.title,
                shape = RoundedCornerShape(10.dp),
                iconSize = 24.dp,
                modifier = Modifier.size(54.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Default.HighQuality,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                    QualityTierBadge(text = group.badge, tier = group.tier)
                }
                Text(
                    song.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    ColaFormatters.joinMeta(song.artist, song.album),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onPlayBest,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(2.dp))
                Text("播放", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun RankedSongRow(
    song: Song,
    coverUrl: String?,
    badge: String,
    tier: AudioQualityTier,
    alternateCount: Int,
    expanded: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onToggleAlternates: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (isPlaying) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            url = coverUrl,
            contentDescription = song.title,
            shape = RoundedCornerShape(8.dp),
            iconSize = 20.dp,
            modifier = Modifier.size(46.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isPlaying) {
                    Icon(
                        Icons.Default.GraphicEq,
                        contentDescription = "正在播放",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isPlaying) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = ColaFormatters.joinMeta(song.artist, song.album)
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QualityTierBadge(text = badge, tier = tier)
                if (alternateCount > 0) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.clickable(onClick = onToggleAlternates),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "+$alternateCount 版本",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Icon(
                                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }
        if (song.duration > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                ColaFormatters.formatSeconds(song.duration),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AlternateSongRow(
    song: Song,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val tier = remember(song) { SongQualityRanker.tierOf(song) }
    val badge = remember(song) { SongQualityRanker.badge(song) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f))
            .clickable(onClick = onClick)
            .padding(start = 74.dp, end = 16.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QualityTierBadge(text = badge, tier = tier)
        Spacer(Modifier.width(8.dp))
        Text(
            song.album?.takeIf { it.isNotBlank() } ?: song.title,
            style = MaterialTheme.typography.bodySmall,
            color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (song.duration > 0) {
            Text(
                ColaFormatters.formatSeconds(song.duration),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QualityTierBadge(text: String, tier: AudioQualityTier) {
    val (container, content) = when (tier) {
        AudioQualityTier.DSD, AudioQualityTier.HI_RES ->
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) to MaterialTheme.colorScheme.primary
        AudioQualityTier.LOSSLESS ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        AudioQualityTier.HIGH_LOSSY ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        AudioQualityTier.STANDARD ->
            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }
    SmallBadge(text = text, container = container, content = content)
}

@Composable
private fun SmallBadge(
    text: String,
    container: Color,
    content: Color,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = container,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun resolveDisplayName(context: Context, uri: Uri, fallback: String): String {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull() ?: fallback
}

private fun openSafeBrowserUrl(context: Context, url: String) {
    if (!DicBrowserUrls.isAllowedUrl(url) && url != OFFICIAL_MTEAM_URL) return
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        context.startActivity(intent)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.ROOT, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.ROOT, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.ROOT, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
