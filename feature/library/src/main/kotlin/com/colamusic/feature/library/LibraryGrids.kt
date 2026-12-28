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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.Playlist
import com.colamusic.core.model.Song
import com.colamusic.core.ui.AlbumCard
import com.colamusic.core.ui.AlbumCardSkeleton
import com.colamusic.core.ui.ColaFormatters
import com.colamusic.core.ui.CoverArt
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.SongRowSkeleton
import com.colamusic.feature.library.internal.streamPolicy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter

@Composable
fun AlbumsTab(
    albums: List<Album>,
    loading: Boolean,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    onClick: (Album) -> Unit,
) {
    val policy = streamPolicy()
    if (loading && albums.isEmpty()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = false,
        ) {
            items(8) { AlbumCardSkeleton() }
        }
        return
    }

    if (albums.isEmpty()) {
        EmptyStateView(
            icon = Icons.Default.Album,
            title = "暂无专辑",
            subtitle = "你的音乐库中还没有可显示的专辑。",
        )
        return
    }

    val gridState = rememberLazyGridState()
    LaunchedEffect(gridState, albums.size) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = info.totalItemsCount
            total > 0 && lastVisible >= total - 12
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { onLoadMore() }
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 148.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(albums, key = { it.id }) { album ->
            val cover = remember(album.coverArt) { policy.coverArtUrl(album.coverArt, 320) }
            AlbumCard(
                title = album.name,
                subtitle = album.artist,
                coverUrl = cover,
                year = album.year,
                onClick = { onClick(album) },
            )
        }
        if (loadingMore) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "loading-more") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
fun ArtistsTab(
    artists: List<Artist>,
    loading: Boolean,
    onClick: (Artist) -> Unit,
) {
    val policy = streamPolicy()
    if (loading && artists.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = false) {
            items(8) { SongRowSkeleton() }
        }
        return
    }
    if (artists.isEmpty()) {
        EmptyStateView(
            icon = Icons.Default.Person,
            title = "暂无艺术家",
            subtitle = "服务器尚未索引到艺术家列表。",
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        items(artists, key = { it.id }) { a ->
            val cover = remember(a.coverArt) { policy.coverArtUrl(a.coverArt, 160) }
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = {
                    Text(a.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        if (a.albumCount > 0) "${a.albumCount} 张专辑" else "艺术家",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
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
                modifier = Modifier.clickable { onClick(a) },
            )
        }
    }
}

@Composable
fun LikedSongsTab(
    songs: List<Song>,
    loading: Boolean,
    currentSongId: String?,
    onPlay: (Int) -> Unit,
) {
    val policy = streamPolicy()
    if (loading && songs.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = false) {
            items(8) { SongRowSkeleton() }
        }
        return
    }
    if (songs.isEmpty()) {
        EmptyStateView(
            icon = Icons.Default.Favorite,
            title = "还没有喜欢的歌曲",
            subtitle = "在播放页点击爱心图标，即可收藏你喜欢的曲目。",
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        itemsIndexed(songs, key = { _, s -> s.id }) { i, s ->
            val cover = remember(s.coverArt) { policy.coverArtUrl(s.coverArt, 160) }
            val isCurrent = s.id == currentSongId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                        else Color.Transparent
                    )
                    .clickable { onPlay(i) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(
                    url = cover,
                    contentDescription = s.title,
                    shape = RoundedCornerShape(8.dp),
                    iconSize = 20.dp,
                    modifier = Modifier.size(46.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isCurrent) {
                            Icon(
                                Icons.Default.GraphicEq,
                                contentDescription = "正在播放",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            s.title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        ColaFormatters.joinMeta(s.artist, s.album),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (s.duration > 0) {
                    Text(
                        ColaFormatters.formatSeconds(s.duration),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Icon(
                    Icons.Default.Favorite,
                    contentDescription = "已收藏",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun PlaylistsTab(
    playlists: List<Playlist>,
    loading: Boolean,
    onClick: (Playlist) -> Unit,
) {
    val policy = streamPolicy()
    if (loading && playlists.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = false) {
            items(6) { SongRowSkeleton() }
        }
        return
    }
    if (playlists.isEmpty()) {
        EmptyStateView(
            icon = Icons.AutoMirrored.Filled.PlaylistPlay,
            title = "还没有歌单",
            subtitle = "在播放页点击「加入歌单」即可快速新建。",
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        items(playlists, key = { it.id }) { p ->
            val cover = remember(p.coverArt) { policy.coverArtUrl(p.coverArt, 160) }
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = {
                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Text(
                        ColaFormatters.joinMeta("${p.songCount} 首", p.owner),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingContent = {
                    CoverArt(
                        url = cover,
                        contentDescription = p.name,
                        shape = RoundedCornerShape(8.dp),
                        placeholderIcon = Icons.AutoMirrored.Filled.PlaylistPlay,
                        iconSize = 24.dp,
                        modifier = Modifier.size(48.dp),
                    )
                },
                modifier = Modifier.clickable { onClick(p) },
            )
        }
    }
}
