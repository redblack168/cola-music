package com.colamusic.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.model.Song
import com.colamusic.core.player.StreamPolicy
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.ErrorRetryView
import com.colamusic.core.ui.SongRowSkeleton
import com.colamusic.feature.library.internal.streamPolicy

@Composable
fun AlbumDetailScreen(
    onBack: () -> Unit,
    onOpenNowPlaying: () -> Unit,
    vm: AlbumDetailViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()
    val policy = streamPolicy()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Spacer(Modifier.width(4.dp))
            Text(
                state.album?.name ?: "专辑详情",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            state.album?.let { album ->
                IconButton(onClick = { vm.toggleStar() }) {
                    Icon(
                        if (album.starred) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (album.starred) "取消收藏" else "收藏",
                        tint = if (album.starred) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            state.loading -> {
                LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = false) {
                    items(8) { SongRowSkeleton() }
                }
            }
            state.error != null -> {
                ErrorRetryView(
                    message = "加载专辑失败：${state.error}",
                    onRetry = vm::refresh,
                )
            }
            else -> AlbumBody(state, currentSong?.id, policy, vm, onOpenNowPlaying)
        }
    }
}

@Composable
private fun AlbumBody(
    state: AlbumDetailState,
    currentSongId: String?,
    policy: StreamPolicy,
    vm: AlbumDetailViewModel,
    onOpenNowPlaying: () -> Unit,
) {
    val coverUrl = remember(state.album?.coverArt) {
        state.album?.coverArt?.let { policy.coverArtUrl(it, 640) }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item(key = "header") {
            AlbumHeader(
                album = state.album,
                coverUrl = coverUrl,
                songCount = state.songs.size,
                totalDurationSec = state.songs.sumOf { it.duration },
                downloadQueued = state.downloadQueued,
                onPlayAll = {
                    vm.playAll()
                    onOpenNowPlaying()
                },
                onShuffle = {
                    vm.playShuffle()
                    onOpenNowPlaying()
                },
                onDownloadAll = { vm.downloadAll() },
            )
        }
        if (state.songs.isEmpty()) {
            item(key = "empty") {
                EmptyStateView(
                    icon = Icons.Default.Album,
                    title = "专辑内没有曲目",
                    subtitle = "服务器未返回该专辑的歌曲列表。",
                )
            }
        } else {
            itemsIndexed(state.songs, key = { _, song -> song.id }) { index, song ->
                SongRow(
                    position = index + 1,
                    song = song,
                    isPlaying = song.id == currentSongId,
                    onClick = {
                        vm.playFrom(index)
                        onOpenNowPlaying()
                    },
                )
            }
        }
    }
}

@Composable
private fun AlbumHeader(
    album: Album?,
    coverUrl: String?,
    songCount: Int,
    totalDurationSec: Int,
    downloadQueued: Boolean,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    val headerBrush = Brush.verticalGradient(
        listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f),
            Color.Transparent,
        ),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(headerBrush)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverArt(
                url = coverUrl,
                contentDescription = album?.name,
                shape = RoundedCornerShape(14.dp),
                placeholderIcon = Icons.Default.Album,
                iconSize = 48.dp,
                modifier = Modifier.size(144.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    album?.name ?: "",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    album?.artist ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    ColaFormatters.joinMeta(
                        album?.year?.takeIf { it > 0 }?.toString(),
                        "$songCount 首",
                        ColaFormatters.formatSeconds(totalDurationSec),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onPlayAll,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("播放", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = onShuffle,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("随机", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onDownloadAll,
                enabled = !downloadQueued && songCount > 0,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    if (downloadQueued) Icons.Default.DownloadDone else Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    if (downloadQueued) "已入队" else "下载",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SongRow(
    position: Int,
    song: Song,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(
                if (isPlaying) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp), contentAlignment = Alignment.CenterStart) {
            if (isPlaying) {
                Icon(
                    Icons.Default.GraphicEq,
                    contentDescription = "正在播放",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Text(
                    "%2d".format(position),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isPlaying) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = ColaFormatters.joinMeta(
                song.artist,
                song.suffix?.uppercase(),
                song.bitRate?.takeIf { it > 0 }?.let { "${it}k" },
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            ColaFormatters.formatSeconds(song.duration),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
