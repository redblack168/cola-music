package com.colamusic.feature.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.Playlist
import com.colamusic.core.ui.ErrorRetryView

@Composable
fun LibraryScreen(
    onAlbumClick: (Album) -> Unit,
    onArtistClick: (Artist) -> Unit,
    onPlaylistClick: (Playlist) -> Unit,
    onNowPlayingClick: () -> Unit,
    vm: LibraryViewModel = hiltViewModel(),
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val state by vm.state.collectAsStateWithLifecycle()
    val currentSong by vm.currentSong.collectAsStateWithLifecycle()

    val tabs = listOf(
        "专辑" to state.albums.size,
        "艺术家" to state.artists.size,
        "歌单" to state.playlists.size,
        "我喜欢" to state.starredSongs.size,
        "收藏专辑" to state.starredAlbums.size,
    )

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "曲库",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = vm::refresh, enabled = !state.loading) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = "刷新曲库",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        ScrollableTabRow(
            selectedTabIndex = tab,
            edgePadding = 12.dp,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            tabs.forEachIndexed { i, (label, count) ->
                val text = if (!state.loading && count > 0) "$label ($count)" else label
                Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = {
                        Text(
                            text,
                            fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                )
            }
        }

        state.error?.let { err ->
            ErrorRetryView(message = "加载失败：$err", onRetry = vm::refresh)
        }

        when (tab) {
            0 -> AlbumsTab(
                albums = state.albums,
                loading = state.loading,
                loadingMore = state.loadingMore,
                onLoadMore = vm::loadMoreAlbums,
                onClick = onAlbumClick,
            )
            1 -> ArtistsTab(
                artists = state.artists,
                loading = state.loading,
                onClick = onArtistClick,
            )
            2 -> PlaylistsTab(
                playlists = state.playlists,
                loading = state.loading,
                onClick = onPlaylistClick,
            )
            3 -> LikedSongsTab(
                songs = state.starredSongs,
                loading = state.loading,
                currentSongId = currentSong?.id,
                onPlay = { i ->
                    vm.playLikedFrom(i)
                    onNowPlayingClick()
                },
            )
            4 -> AlbumsTab(
                albums = state.starredAlbums,
                loading = state.loading,
                loadingMore = false,
                onLoadMore = {},
                onClick = onAlbumClick,
            )
        }
    }
}
