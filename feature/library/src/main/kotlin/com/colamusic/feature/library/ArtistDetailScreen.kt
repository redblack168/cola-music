package com.colamusic.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.player.StreamPolicy
import com.colamusic.core.ui.AlbumCard
import com.colamusic.core.ui.AlbumCardSkeleton
import com.colamusic.core.ui.EmptyStateView
import com.colamusic.core.ui.ErrorRetryView
import com.colamusic.feature.library.internal.streamPolicy

@Composable
fun ArtistDetailScreen(
    artistName: String?,
    onBack: () -> Unit,
    onAlbumClick: (Album) -> Unit,
    vm: ArtistDetailViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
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
                artistName ?: "艺术家",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!state.loading && state.albums.isNotEmpty()) {
                Text(
                    "${state.albums.size} 张专辑",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        when {
            state.loading -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = false,
                ) {
                    items(6) { AlbumCardSkeleton() }
                }
            }
            state.error != null -> {
                ErrorRetryView(
                    message = "加载失败：${state.error}",
                    onRetry = vm::refresh,
                )
            }
            state.albums.isEmpty() -> {
                EmptyStateView(
                    icon = Icons.Default.Album,
                    title = "暂无专辑",
                    subtitle = "该艺术家下还没有可显示的专辑。",
                )
            }
            else -> ArtistAlbumsGrid(state.albums, policy, onAlbumClick)
        }
    }
}

@Composable
private fun ArtistAlbumsGrid(
    albums: List<Album>,
    policy: StreamPolicy,
    onAlbumClick: (Album) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 148.dp),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(albums, key = { it.id }) { album ->
            val cover = remember(album.coverArt) { policy.coverArtUrl(album.coverArt, 320) }
            AlbumCard(
                title = album.name,
                subtitle = album.year?.takeIf { it > 0 }?.toString() ?: album.artist,
                coverUrl = cover,
                year = album.year,
                onClick = { onAlbumClick(album) },
            )
        }
    }
}
