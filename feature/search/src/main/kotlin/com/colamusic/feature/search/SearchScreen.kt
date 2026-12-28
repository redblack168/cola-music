package com.colamusic.feature.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudQueue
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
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
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }
    var secondaryOptionsOpen by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Multi-file picker for secondary manual fallback (never requests storage permissions)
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

    // Refresh capabilities and tasks on screen resume when connected (never transmits queries)
    LaunchedEffect(lifecycleOwner, state.bridgeConfigured) {
        if (!state.bridgeConfigured) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.refreshBridgeCapabilitiesAndJobs()
        }
    }

    // Lifecycle-aware bounded polling ONLY when task list is visible AND active jobs exist
    LaunchedEffect(lifecycleOwner, state.bridgeConfigured, state.colaTasksOpen, state.hasActiveColaJobs) {
        if (!state.bridgeConfigured || !state.colaTasksOpen || !state.hasActiveColaJobs) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.pollColaJobsWhileActive()
        }
    }

    // Single explicit Chinese confirmation dialog for selected item(s)
    if (state.confirmingSelectedQueue && state.selectedQueue.isNotEmpty()) {
        val items = state.selectedQueue
        AlertDialog(
            onDismissRequest = vm::dismissConfirmSelectedQueue,
            title = { Text("确认下载") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "确认下载已选的 ${items.size} 项已授权音源到服务器曲库？完成后可直接在曲库中播放。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    items.take(6).forEach { item ->
                        Text(
                            "• ${item.title}（${item.siteName} · ${item.qualityBadge}${if (item.sizeBytes > 0) " · ${formatBytes(item.sizeBytes)}" else ""}）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (items.size > 6) {
                        Text(
                            "…以及其余 ${items.size - 6} 项",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = vm::confirmSubmitSelectedQueue) {
                    Text("确认下载")
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissConfirmSelectedQueue) {
                    Text("取消")
                }
            },
        )
    }

    // Explicit Chinese confirmation dialog for secondary manual file selection
    if (state.pendingTorrentImports.isNotEmpty()) {
        val files = state.pendingTorrentImports
        AlertDialog(
            onDismissRequest = vm::dismissPendingTorrentImports,
            title = { Text("确认下载") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "确认导入以下 ${files.size} 个已授权文件并开始下载？请确认你拥有所选内容的合法使用授权。",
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
                Button(onClick = vm::confirmTorrentImports) {
                    Text("确认下载")
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissPendingTorrentImports) {
                    Text("取消")
                }
            },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "搜索",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = vm::scanAndRefresh,
                enabled = !state.scanning,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                if (state.scanning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(if (state.scanning) "扫库中…" else "刷新曲库", style = MaterialTheme.typography.labelLarge)
            }
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = vm::updateQuery,
            placeholder = { Text("搜索歌曲、专辑、艺术家（支持简繁与拼音）") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { vm.updateQuery("") }) {
                        Icon(Icons.Default.Close, contentDescription = "清空")
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )

        // Clean listener-facing action row: manual extended search + accessible download tasks
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalButton(
                onClick = vm::searchPt,
                enabled = !state.ptBusy,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                if (state.ptBusy) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                } else {
                    Icon(Icons.Default.CloudQueue, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text("搜索更多音源", style = MaterialTheme.typography.labelLarge)
            }

            if (state.bridgeConfigured) {
                val badgeCount = state.activeColaJobCount.takeIf { it > 0 } ?: state.readyColaJobCount
                OutlinedButton(
                    onClick = { vm.toggleColaTasks() },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (badgeCount > 0) "下载任务 · $badgeCount" else "下载任务",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (state.bridgeSelectedDownload && state.selectedQueue.isNotEmpty()) {
                Button(
                    onClick = vm::requestConfirmSelectedQueue,
                    enabled = !state.selectedSubmitBusy,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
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
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }

        state.actionBanner?.takeIf { it.isNotBlank() }?.let { msg ->
            BannerSurface(
                text = msg,
                isError = false,
                onDismiss = vm::clearBanner,
            )
        }

        state.fnosActionError?.takeIf { it.isNotBlank() }?.let { err ->
            BannerSurface(
                text = err,
                isError = true,
                onDismiss = vm::clearFnosError,
            )
        }

        val hasAnyLibraryResult = state.result.artists.isNotEmpty() ||
            state.result.albums.isNotEmpty() ||
            state.rankedSongs.isNotEmpty()

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            // Persistent cross-search selection list ("已选 N 项") so user can review/remove before one confirmation
            if (state.bridgeSelectedDownload && state.selectedQueue.isNotEmpty()) {
                item(key = "selected-queue-card") {
                    SelectedQueueCard(
                        items = state.selectedQueue,
                        busy = state.selectedSubmitBusy,
                        onRemove = vm::removeSelectedItem,
                        onClear = vm::clearSelectedQueue,
                        onSubmit = vm::requestConfirmSelectedQueue,
                    )
                }
            }

            // Per-item batch result summary when partial failures occurred
            state.lastBatchSummary?.takeIf { it.failures.isNotEmpty() }?.let { summary ->
                item(key = "batch-summary-card") {
                    BatchSummaryCard(
                        summary = summary,
                        onDismiss = vm::clearBatchSummary,
                    )
                }
            }

            // Accessible Download Tasks panel (stays accessible even when query is cleared or after relaunch)
            if (state.bridgeConfigured && state.colaTasksOpen) {
                item(key = "download-tasks-panel") {
                    DownloadTasksSectionCard(
                        jobs = state.colaJobs,
                        loading = state.colaJobsLoading,
                        error = state.colaJobsError,
                        scanning = state.scanning,
                        playingTrackId = state.playingTrackId,
                        onRefreshJobs = { vm.refreshColaJobs() },
                        onScanLibrary = vm::scanAndRefresh,
                        onPlayTrack = { track -> vm.playReadyTrack(track, onOpenNowPlaying) },
                        onDismiss = { vm.toggleColaTasks(false) },
                    )
                }
            }

            // Optional one-tap normalized query chip (e.g. Traditional -> Simplified), manual only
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

            if (state.query.isBlank()) {
                if (state.ptPanelOpen) {
                    item(key = "pt-panel-empty-query") {
                        ExtendedSearchStatusCard(
                            state = state,
                            secondaryOptionsOpen = secondaryOptionsOpen,
                            onToggleSecondary = { secondaryOptionsOpen = !secondaryOptionsOpen },
                            onRetry = vm::searchPt,
                            onDismiss = vm::dismissPtPanel,
                            onOpenBridgeSettings = onOpenBridgeSettings,
                            onPickAuthorizedFiles = {
                                torrentPicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                            },
                            onOpenOfficialSite = { url -> openSafeBrowserUrl(context, url) },
                        )
                    }
                }
                if (recent.isNotEmpty()) {
                    item(key = "history-header") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "最近搜索",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.clearRecent() }) { Text("清空") }
                        }
                    }
                    items(recent, key = { "h-$it" }) { q ->
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            headlineContent = {
                                Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            leadingContent = {
                                Icon(
                                    Icons.Default.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailingContent = {
                                IconButton(onClick = { vm.removeRecent(q) }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "移除",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            modifier = Modifier.clickable { vm.runRecent(q) },
                        )
                    }
                } else if (!state.colaTasksOpen) {
                    item(key = "initial-empty") {
                        EmptyStateView(
                            icon = Icons.Default.Search,
                            title = "探索你的曲库",
                            subtitle = "本地缓存即时响应，曲库结果异步补全；想找未入库的高音质版本，可点击上方「搜索更多音源」。",
                        )
                    }
                }
            } else if (state.busy && !hasAnyLibraryResult) {
                items(4, key = { "skel-$it" }) { SongRowSkeleton() }
            }

            state.searchError?.let { err ->
                item(key = "search-error") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "曲库搜索失败：$err",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.runRecent(state.query) }) { Text("重试") }
                        }
                    }
                }
            }

            // Explicit manual Extended Search Panel (shown ONLY when user tapped 搜索更多音源)
            if (state.query.isNotBlank() && state.ptPanelOpen) {
                item(key = "pt-metadata-panel") {
                    ExtendedSearchStatusCard(
                        state = state,
                        secondaryOptionsOpen = secondaryOptionsOpen,
                        onToggleSecondary = { secondaryOptionsOpen = !secondaryOptionsOpen },
                        onRetry = vm::searchPt,
                        onDismiss = vm::dismissPtPanel,
                        onOpenBridgeSettings = onOpenBridgeSettings,
                        onPickAuthorizedFiles = {
                            torrentPicker.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*"))
                        },
                        onOpenOfficialSite = { url -> openSafeBrowserUrl(context, url) },
                    )
                }
                if (state.ptSearched && !state.ptBusy && state.ptError == null && state.ptResults.isNotEmpty()) {
                    val visibleResults = state.visiblePtResults
                    val selectedIds = state.selectedSelectionIds
                    val selectedReleaseKeys = state.selectedReleaseKeys
                    item(key = "sec-pt-results") {
                        SectionHeader(
                            if (state.hiddenPtResultCount > 0 && !state.ptShowAllResults) {
                                "精选音质选项（前 ${visibleResults.size} 项 / 共 ${state.ptResults.size} 项）"
                            } else {
                                "可选音质版本（${state.ptResults.size}）"
                            },
                        )
                    }
                    if (state.ptResolvedAlbums.isNotEmpty()) {
                        item(key = "pt-resolved-albums") {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "关联专辑：",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                state.ptResolvedAlbums.forEach { albumHint ->
                                    SmallBadge(
                                        text = albumHint,
                                        container = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        content = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                    items(visibleResults, key = { "pt-${it.uniqueKey}" }) { candidate ->
                        val sid = candidate.selectionId?.trim()
                        val directEnabled = state.bridgeSelectedDownload && !sid.isNullOrBlank()
                        val isSelected = directEnabled && (
                            sid in selectedIds || candidate.stableReleaseKey in selectedReleaseKeys
                            )
                        ExtendedCandidateCard(
                            candidate = candidate,
                            directDownloadEnabled = directEnabled,
                            isSelected = isSelected,
                            busy = state.selectedSubmitBusy,
                            onToggleSelect = { vm.togglePtSelection(candidate) },
                            onDirectDownload = { vm.requestSingleSelectDownload(candidate) },
                        )
                    }
                    if (state.hiddenPtResultCount > 0) {
                        item(key = "pt-toggle-more") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                TextButton(onClick = vm::toggleShowAllPtResults) {
                                    Text(
                                        if (state.ptShowAllResults) "仅看前 ${SearchViewModel.TOP_PT_RESULTS_LIMIT} 项"
                                        else "展开其余 ${state.hiddenPtResultCount} 项",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Best-Quality Match Hero Card (when library has matching songs)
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
            }

            // Library Songs (ranked & deduplicated by quality off-main)
            if (state.rankedSongs.isNotEmpty()) {
                item(key = "sec-songs") {
                    SectionHeader("曲库歌曲 · 已按最高音质优选（${state.rankedSongs.size}）")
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

            // Library Albums (shows local cached albums promptly, then merges remote albums)
            if (state.result.albums.isNotEmpty()) {
                item(key = "sec-albums") {
                    val suffix = if (state.remoteBusy) " · 正在查询曲库…" else ""
                    SectionHeader("曲库专辑（${state.result.albums.size}）$suffix")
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

            // Library Artists
            if (state.result.artists.isNotEmpty()) {
                item(key = "sec-artists") {
                    SectionHeader("曲库艺术家（${state.result.artists.size}）")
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

            // No-match state: clean listener actions for Refresh + Extended Search
            if (state.isConfirmedEmpty) {
                item(key = "no-results-local") {
                    EmptyStateView(
                        icon = Icons.Default.SearchOff,
                        title = "曲库未找到「${state.query}」",
                        subtitle = "若刚添加了新音乐，可点击「刷新曲库」；也可点击「搜索更多音源」查找高音质版本。",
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
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.scanning) "扫库中…" else "刷新曲库")
                        }
                        Button(
                            onClick = vm::searchPt,
                            enabled = !state.ptBusy,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.CloudQueue, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("搜索更多音源")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BannerSurface(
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
            Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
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
                Icon(
                    Icons.Default.Close,
                    contentDescription = "关闭提示",
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectedQueueCard(
    items: List<SelectedPtItem>,
    busy: Boolean,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已选 ${items.size} 项",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onClear,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("清空")
                }
                Button(
                    onClick = onSubmit,
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("下载")
                }
            }
            items.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            buildString {
                                append(item.siteName)
                                append(" · ")
                                append(item.qualityBadge)
                                if (item.sizeBytes > 0) {
                                    append(" · ")
                                    append(formatBytes(item.sizeBytes))
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onRemove(item.selectionId) },
                        enabled = !busy,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "移除",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchSummaryCard(
    summary: BatchSubmitSummary,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        }
    }
}

@Composable
private fun DownloadTasksSectionCard(
    jobs: List<ColaJob>,
    loading: Boolean,
    error: String?,
    scanning: Boolean,
    playingTrackId: String?,
    onRefreshJobs: () -> Unit,
    onScanLibrary: () -> Unit,
    onPlayTrack: (ColaTrackRef) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "下载任务",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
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
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (jobs.isEmpty() && !loading) {
                Text(
                    "暂无下载任务。搜索更多音源并确认下载后，可在此查看进度并直接播放。",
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
) {
    val (statusLabel, badgeContainer, badgeContent) = when (job.state) {
        "queued" -> Triple(
            "排队中",
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        "downloading" -> Triple(
            "下载中",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        "indexing" -> Triple(
            "正在加入曲库",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        "ready" -> Triple(
            "可播放",
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            MaterialTheme.colorScheme.primary,
        )
        "error" -> Triple(
            "下载失败",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple(
            job.state,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
        }

        if (job.isActive) {
            val clamped = job.progress.coerceIn(0f, 1f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(
                    progress = { clamped },
                    modifier = Modifier
                        .weight(1f)
                        .height(5.dp),
                )
                Text(
                    "${(clamped * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        job.detail?.takeIf { it.isNotBlank() }?.let { detail ->
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = if (job.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (job.state == "indexing") {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtendedSearchStatusCard(
    state: SearchState,
    secondaryOptionsOpen: Boolean,
    onToggleSecondary: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    onOpenBridgeSettings: () -> Unit,
    onPickAuthorizedFiles: () -> Unit,
    onOpenOfficialSite: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(16.dp))
                }
            }

            when {
                !state.bridgeConfigured -> {
                    Text(
                        "扩展音源服务尚未配置。如需查找并下载曲库中暂无的高音质音乐，可在高级设置中完成连接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = onOpenBridgeSettings,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("前往设置")
                        }
                    }
                }
                state.ptBusy -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "正在查找「${state.query}」的可选高音质版本…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.ptError != null -> {
                    Text(
                        state.ptError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onRetry, shape = RoundedCornerShape(10.dp)) {
                            Text("重试")
                        }
                        OutlinedButton(onClick = onOpenBridgeSettings, shape = RoundedCornerShape(10.dp)) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("检查设置")
                        }
                    }
                }
                state.isPtAllProvidersFailed -> {
                    val detail = "部分音源暂时不可用：" +
                        state.ptSiteErrors.entries.joinToString("；") { "${it.key}: ${it.value}" }
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onRetry, shape = RoundedCornerShape(10.dp)) {
                            Text("重试")
                        }
                        OutlinedButton(onClick = onOpenBridgeSettings, shape = RoundedCornerShape(10.dp)) {
                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("检查设置")
                        }
                    }
                }
                state.isPtConfirmedEmpty -> {
                    Text(
                        "未找到「${state.query}」的匹配音源，可尝试改用「歌手 专辑名」重新搜索。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.hasPartialPtFailure -> {
                    Text(
                        "部分音源暂时不可用，已展示其余可用结果：" +
                            state.ptSiteErrors.entries.joinToString("；") { "${it.key}: ${it.value}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                else -> {
                    Text(
                        if (state.bridgeSelectedDownload) {
                            "已为你预选兼容的最高音质无损版本，可多选跨搜索收集后统一确认下载。"
                        } else {
                            "当前仅展示音源版本信息，确认服务支持后可直接一键下载。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Secondary options (always available independently of site_errors; compact under 更多选项)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleSecondary)
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "更多选项（手动选择文件 / 官方浏览器备用）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (secondaryOptionsOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (secondaryOptionsOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "若服务端尚未登录对应站点，可在手机浏览器打开 DIC Music 并保存已授权种子，再点「选择文件」从系统「文件」导入或直接分享到 Cola。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val dicSearchUrl = remember(state.query) { DicBrowserUrls.searchUrl(state.query) }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FilledTonalButton(
                            onClick = onPickAuthorizedFiles,
                            enabled = state.bridgeConfigured && state.bridgeManualImport && !state.torrentImportBusy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("选择文件", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onOpenOfficialSite(DicBrowserUrls.LOGIN_URL) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("DIC 登录", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { dicSearchUrl?.let(onOpenOfficialSite) },
                            enabled = dicSearchUrl != null,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("DIC 站内搜索", style = MaterialTheme.typography.labelMedium)
                        }
                        if (state.bridgeConfigured && state.showMteamBrowserHint) {
                            OutlinedButton(
                                onClick = { onOpenOfficialSite(OFFICIAL_MTEAM_URL) },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("打开 M-Team 官网", style = MaterialTheme.typography.labelMedium)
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
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.HighQuality,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "曲库最高音质匹配",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.weight(1f))
                QualityTierBadge(text = group.badge, tier = group.tier)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverArt(
                    url = coverUrl,
                    contentDescription = song.title,
                    shape = RoundedCornerShape(10.dp),
                    iconSize = 24.dp,
                    modifier = Modifier.size(54.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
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
                    if (group.totalVersions > 1) {
                        Text(
                            "共 ${group.totalVersions} 个版本，已自动优先最高音质",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onPlayBest,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("播放最高音质")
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

/**
 * Listener-friendly audio release candidate card preserving server rank.
 * Shows source name, quality badge, title, and size; enables multi-selection and direct
 * `下载` ONLY when `selected_download` is enabled AND a non-blank `selection_id` is present.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtendedCandidateCard(
    candidate: PtTorrentCandidate,
    directDownloadEnabled: Boolean,
    isSelected: Boolean,
    busy: Boolean,
    onToggleSelect: () -> Unit,
    onDirectDownload: () -> Unit,
) {
    val highlight = isSelected || candidate.isRecommended
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlight) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (isSelected) 1.2.dp else if (highlight) 0.9.dp else 0.5.dp,
            color = if (highlight) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .then(
                if (directDownloadEnabled) Modifier.clickable(enabled = !busy, onClick = onToggleSelect)
                else Modifier
            ),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SmallBadge(
                        text = candidate.siteName,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    SmallBadge(
                        text = candidate.qualityBadge,
                        container = MaterialTheme.colorScheme.tertiaryContainer,
                        content = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                    if (candidate.isRecommended) {
                        SmallBadge(
                            text = "优选音质",
                            container = MaterialTheme.colorScheme.primary,
                            content = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    when (candidate.isSplitTracks) {
                        true -> SmallBadge(
                            text = "分轨",
                            container = MaterialTheme.colorScheme.surfaceContainerHigh,
                            content = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        false -> SmallBadge(
                            text = "整轨",
                            container = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                            content = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        null -> Unit
                    }
                }
                if (directDownloadEnabled) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选" else "选择",
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                candidate.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            candidate.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                Spacer(Modifier.height(2.dp))
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val isCatalogOnlyItem = candidate.qualityBadge == "仅目录" ||
                (candidate.sizeBytes <= 0L && !directDownloadEnabled)
            if (!isCatalogOnlyItem || directDownloadEnabled) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (candidate.sizeBytes > 0L) formatBytes(candidate.sizeBytes) else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (directDownloadEnabled) {
                        FilledTonalButton(
                            onClick = onDirectDownload,
                            enabled = !busy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("下载", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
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
