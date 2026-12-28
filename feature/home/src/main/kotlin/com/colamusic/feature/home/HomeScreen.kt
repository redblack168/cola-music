package com.colamusic.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.database.entity.RecentSongEntity
import com.colamusic.core.model.Album
import com.colamusic.core.player.StreamPolicy
import com.colamusic.core.ui.AlbumCard
import com.colamusic.core.ui.AlbumCardSkeleton
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.ErrorRetryView
import com.colamusic.core.ui.SectionHeader
import com.colamusic.feature.home.internal.streamPolicy

@Composable
fun HomeScreen(
    onAlbumClick: (Album) -> Unit,
    onNowPlayingClick: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recent by vm.recentlyPlayed.collectAsStateWithLifecycle()
    val policy = streamPolicy()

    val isEmptyContent = !state.loading &&
        state.error == null &&
        recent.isEmpty() &&
        state.mostPlayed.isEmpty() &&
        state.recent.isEmpty() &&
        state.favorites.isEmpty() &&
        state.newest.isEmpty()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        // Branded top header
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "可乐音乐",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${state.serverType.displayName} · 无损直连",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = { vm.scanAndRefresh() },
                    enabled = !state.loading && !state.scanning,
                ) {
                    if (state.scanning) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "扫描并刷新首页",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Quick Shuffle Hero Card
        item(key = "shuffle-hero") {
            val heroBrush = Brush.horizontalGradient(
                colors = listOf(
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = !state.shuffling) {
                        vm.shuffleAll(onStarted = onNowPlayingClick)
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(heroBrush)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(42.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.shuffling) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(20.dp),
                                )
                            } else {
                                Icon(
                                    Icons.Default.Shuffle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.shuffling) "正在挑选曲目…" else "全库漫游随机",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            "从你的曲库随机抽取 200 首即刻开听",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (state.loading && state.mostPlayed.isEmpty() && state.newest.isEmpty()) {
            items(2, key = { "skel-sec-$it" }) {
                HomeSkeletonSection()
                Spacer(Modifier.height(14.dp))
            }
        } else {
            state.error?.let { err ->
                item(key = "error") {
                    ErrorRetryView(
                        message = "加载失败：$err",
                        onRetry = vm::refresh,
                    )
                }
            }

            if (isEmptyContent) {
                item(key = "empty") {
                    EmptyStateView(
                        icon = Icons.Default.LibraryMusic,
                        title = "曲库还没有内容",
                        subtitle = "请确认服务器已完成音乐库扫描，然后点击重试。",
                        actionLabel = "刷新",
                        onAction = vm::refresh,
                    )
                }
            }

            if (recent.isNotEmpty()) {
                item(key = "recent-songs") {
                    SectionHeader("最近听过")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recent, key = { it.songId }) { s ->
                            val cover = remember(s.coverArt) { policy.coverArtUrl(s.coverArt, 320) }
                            RecentSongCard(
                                entity = s,
                                cover = cover,
                                onClick = {
                                    vm.playRecent(s)
                                    onNowPlayingClick()
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }

            if (state.mostPlayed.isNotEmpty()) {
                item(key = "most-played") {
                    AlbumCarouselSection("最多播放", state.mostPlayed, policy, onAlbumClick)
                }
            }
            if (state.recent.isNotEmpty()) {
                item(key = "recent-albums") {
                    AlbumCarouselSection("最近播放", state.recent, policy, onAlbumClick)
                }
            }
            if (state.favorites.isNotEmpty()) {
                item(key = "favorites") {
                    AlbumCarouselSection("我的收藏", state.favorites, policy, onAlbumClick)
                }
            }
            if (state.newest.isNotEmpty()) {
                item(key = "newest") {
                    AlbumCarouselSection("最近添加", state.newest, policy, onAlbumClick)
                }
            }
        }
    }
}

@Composable
private fun HomeSkeletonSection() {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            com.colamusic.core.ui.ShimmerBox(Modifier.width(96.dp).height(18.dp), RoundedCornerShape(4.dp))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            userScrollEnabled = false,
        ) {
            items(4) {
                AlbumCardSkeleton(Modifier.width(148.dp))
            }
        }
    }
}

@Composable
private fun AlbumCarouselSection(
    title: String,
    items: List<Album>,
    policy: StreamPolicy,
    onClick: (Album) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SectionHeader(title)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.id }) { album ->
                val cover = remember(album.coverArt) { policy.coverArtUrl(album.coverArt, 320) }
                AlbumCard(
                    title = album.name,
                    subtitle = album.artist,
                    coverUrl = cover,
                    year = album.year,
                    onClick = { onClick(album) },
                    modifier = Modifier.width(150.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun RecentSongCard(
    entity: RecentSongEntity,
    cover: String?,
    onClick: () -> Unit,
) {
    Column(
        Modifier
            .width(144.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        CoverArt(
            url = cover,
            contentDescription = entity.title,
            shape = RoundedCornerShape(10.dp),
            placeholderIcon = Icons.Default.MusicNote,
            iconSize = 32.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = entity.title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = entity.artist ?: "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
