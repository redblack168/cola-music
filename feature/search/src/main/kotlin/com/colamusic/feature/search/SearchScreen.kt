package com.colamusic.feature.search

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
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.AudioQualityTier
import com.colamusic.core.model.RankedSongGroup
import com.colamusic.core.model.Song
import com.colamusic.core.model.SongQualityRanker
import com.colamusic.core.network.bridge.PtDownloadJob
import com.colamusic.core.network.bridge.PtTorrentCandidate
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.SectionHeader
import com.colamusic.core.ui.SongRowSkeleton
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onOpenNowPlaying: () -> Unit,
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    vm: SearchViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by vm.recentQueries.collectAsStateWithLifecycle()
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()
    val expandedGroups = remember { mutableStateMapOf<String, Boolean>() }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "搜索",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = vm::scanAndRefresh, enabled = !state.scanning) {
                if (state.scanning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                } else {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "扫描并刷新曲库",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = vm::updateQuery,
            placeholder = {
                Text(
                    if (state.bridgeConfigured) "搜索歌曲、专辑、艺术家或 PT 无损资源"
                    else "搜索歌曲、专辑、艺术家（支持简繁与拼音）"
                )
            },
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

        if (state.busy || state.ptBusy || state.scanning) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(2.dp),
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }

        state.scanStatusText?.let { scanMsg ->
            Text(
                scanMsg,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }

        state.actionBanner?.let { msg ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = vm::clearBanner, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "关闭提示",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        val hasAnyLibraryResult = state.result.artists.isNotEmpty() ||
            state.result.albums.isNotEmpty() ||
            state.rankedSongs.isNotEmpty()

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            // Active / Ready fnOS download jobs pinned at top
            if (state.jobs.isNotEmpty()) {
                item(key = "sec-jobs") {
                    SectionHeader("fnOS 下载与入库（${state.jobs.size}）")
                }
                items(state.jobs.take(5), key = { "job-${it.jobId}" }) { job ->
                    DownloadJobCard(
                        job = job,
                        playing = state.playingJobId == job.jobId,
                        onPlay = { vm.playCompletedJob(job, onOpenNowPlaying) },
                        onDismiss = { vm.dismissJob(job.jobId) },
                    )
                }
            }

            if (state.query.isBlank()) {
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
                } else {
                    item(key = "initial-empty") {
                        EmptyStateView(
                            icon = Icons.Default.Search,
                            title = "探索你的曲库",
                            subtitle = if (state.bridgeConfigured) {
                                "优先播放曲库最高音质；未找到时自动通过 fnOS Bridge 搜索无损资源。"
                            } else {
                                "支持简繁体自动匹配、中文子串与拼音首字母检索，并自动优选最高音质版本。"
                            },
                        )
                    }
                }
            } else if (state.busy && !hasAnyLibraryResult) {
                items(5, key = { "skel-$it" }) { SongRowSkeleton() }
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
                                "曲库搜索连接失败：$err",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.updateQuery(state.query) }) { Text("重试") }
                        }
                    }
                }
            }

            // Phase 1: Best-Quality Match Hero Card (when library has matching songs)
            if (state.rankedSongs.isNotEmpty()) {
                val topGroup = state.rankedSongs.first()
                item(key = "best-match-hero") {
                    BestLibraryMatchCard(
                        group = topGroup,
                        coverUrl = remember(topGroup.best.coverArt) { vm.coverUrl(topGroup.best.coverArt) },
                        bridgeConfigured = state.bridgeConfigured,
                        ptBusy = state.ptBusy,
                        onPlayBest = {
                            vm.playGroup(0)
                            onOpenNowPlaying()
                        },
                        onSearchHigherPt = { vm.searchPt() },
                    )
                }
            }

            // Library Songs (ranked & deduplicated by quality)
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

            // Library Albums
            if (state.result.albums.isNotEmpty()) {
                item(key = "sec-albums") {
                    SectionHeader("曲库专辑（${state.result.albums.size}）")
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

            // Local-first empty state (or optional PT search when user explicitly enabled Bridge)
            if (state.query.isNotBlank() && state.searched) {
                if (!state.bridgeConfigured) {
                    if (!hasAnyLibraryResult && state.searchError == null) {
                        item(key = "no-results-local") {
                            EmptyStateView(
                                icon = Icons.Default.SearchOff,
                                title = "曲库未找到「${state.query}」",
                                subtitle = "若刚刚导入了新音乐，点击下方按钮可立即触发 Navidrome 扫库并刷新搜索结果。",
                            )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                FilledTonalButton(
                                    onClick = vm::scanAndRefresh,
                                    enabled = !state.scanning,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (state.scanning) "正在扫库刷新…" else "扫描并刷新曲库")
                                }
                            }
                        }
                    }
                } else {
                    // Bridge is configured
                    if (!state.ptSearched && !state.ptBusy) {
                        item(key = "pt-manual-trigger") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                FilledTonalButton(
                                    onClick = { vm.searchPt() },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("在 PT 站搜索「${state.query}」无损资源")
                                }
                            }
                        }
                    }

                    if (state.ptBusy) {
                        item(key = "pt-loading") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    Modifier.padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        "正在通过 fnOS 搜索 DIC / M-Team / 52PT / 1PTBA…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    state.ptError?.let { err ->
                        item(key = "pt-error") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { vm.searchPt() }) { Text("重试") }
                                }
                            }
                        }
                    }

                    if (state.ptSearched && !state.ptBusy && state.ptError == null) {
                        if (state.ptResults.isEmpty()) {
                            item(key = "pt-empty") {
                                EmptyStateView(
                                    icon = Icons.Default.SearchOff,
                                    title = "PT 站点也未找到「${state.query}」",
                                    subtitle = if (state.ptSiteErrors.isNotEmpty()) {
                                        "部分站点异常：" + state.ptSiteErrors.entries.joinToString("；") { "${it.key}: ${it.value}" }
                                    } else {
                                        "尝试输入「歌手 + 专辑名」或英文原名再搜索一次。"
                                    },
                                )
                            }
                        } else {
                            item(key = "sec-pt-results") {
                                SectionHeader("PT 无损资源 · 最高音质优先（${state.ptResults.size}）")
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
                                            "自动匹配专辑：",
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
                            items(state.ptResults, key = { "pt-${it.uniqueKey}" }) { candidate ->
                                PtCandidateCard(
                                    candidate = candidate,
                                    submitting = state.submittingTorrentKey == candidate.uniqueKey,
                                    onDownload = { vm.downloadFromPt(candidate) },
                                )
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
    bridgeConfigured: Boolean,
    ptBusy: Boolean,
    onPlayBest: () -> Unit,
    onSearchHigherPt: () -> Unit,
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPlayBest,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("播放最高音质")
                }
                if (bridgeConfigured && !group.isLosslessOrBetter) {
                    OutlinedButton(
                        onClick = onSearchHigherPt,
                        enabled = !ptBusy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("搜 PT 升级无损")
                    }
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PtCandidateCard(
    candidate: PtTorrentCandidate,
    submitting: Boolean,
    onDownload: () -> Unit,
) {
    val highlight = candidate.isRecommended
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlight) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (highlight) 1.dp else 0.5.dp,
            color = if (highlight) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (highlight) {
                    SmallBadge(
                        text = "最佳音质推荐",
                        container = MaterialTheme.colorScheme.primary,
                        content = MaterialTheme.colorScheme.onPrimary,
                    )
                }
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
                if (candidate.willUseCoupon) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.ConfirmationNumber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(12.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                candidate.couponNote ?: "使用 DIC 优惠券",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                } else if (candidate.isFreeleech) {
                    SmallBadge(
                        text = "免费",
                        container = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        content = MaterialTheme.colorScheme.primary,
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
            val warningNote = candidate.couponNote
            if (!candidate.willUseCoupon && !candidate.isFreeleech && !warningNote.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    warningNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${formatBytes(candidate.sizeBytes)} · 做种 ${candidate.seeders} · 下载 ${candidate.leechers}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onDownload,
                    enabled = !submitting,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (submitting) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                    } else {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        when {
                            submitting -> "推送中…"
                            candidate.willUseCoupon -> "用券下载"
                            else -> "下载到 fnOS"
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadJobCard(
    job: PtDownloadJob,
    playing: Boolean,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallBadge(
                    text = job.siteName,
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    content = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    job.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "清除任务",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            job.couponNote?.takeIf { it.isNotBlank() }?.let { note ->
                Spacer(Modifier.height(2.dp))
                Text(
                    note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(6.dp))
            when {
                job.status == "failed" -> {
                    Text(
                        job.error ?: "下载失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                job.isPlayable -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (job.status == "ready") "已完成并入库，可直接播放" else "下载完成，点击尝试播放",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = onPlay,
                            enabled = !playing,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            if (playing) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                            } else {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("立即播放", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                else -> {
                    val pct = (job.progress.coerceIn(0f, 1f) * 100f).toInt()
                    val statusLabel = when (job.status) {
                        "importing" -> "正在硬链接导入曲库…"
                        "scanning" -> "下载完成，Navidrome 扫库中…"
                        "queued" -> "等待 fnOS qBittorrent 开始…"
                        else -> {
                            val speed = if (job.downloadSpeedBps > 0) " · ${formatBytes(job.downloadSpeedBps)}/s" else ""
                            "fnOS qBittorrent 下载中 $pct%$speed"
                        }
                    }
                    Text(
                        statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    if (job.status == "downloading") {
                        LinearProgressIndicator(
                            progress = { job.progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                        )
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
