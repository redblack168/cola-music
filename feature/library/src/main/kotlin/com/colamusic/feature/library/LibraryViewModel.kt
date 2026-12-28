package com.colamusic.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.Outcome
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.Playlist
import com.colamusic.core.model.Song
import com.colamusic.core.network.ActiveServerPreferences
import com.colamusic.core.network.MusicServerRepository
import com.colamusic.core.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repo: MusicServerRepository,
    private val controller: PlayerController,
    activeServer: ActiveServerPreferences,
) : ViewModel() {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    val currentSong: StateFlow<Song?> = controller.currentSong

    init {
        refresh()
        activeServer.active.drop(1).onEach { refresh() }.launchIn(viewModelScope)
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, loadingMore = false, endReached = false) }
            coroutineScope {
                val albumsD = async { repo.allAlbumsByName(PAGE_SIZE, 0) }
                val artistsD = async { repo.artists() }
                val playlistsD = async { repo.playlists() }
                val starredD = async { repo.starred() }

                val albums = albumsD.await()
                val artists = artistsD.await()
                val playlists = playlistsD.await()
                val starred = starredD.await()

                val albumList = (albums as? Outcome.Success)?.value.orEmpty()
                val starredResult = (starred as? Outcome.Success)?.value
                val err = listOfNotNull(
                    (albums as? Outcome.Failure)?.message,
                    (artists as? Outcome.Failure)?.message,
                ).firstOrNull()

                _state.update {
                    it.copy(
                        loading = false,
                        albums = albumList,
                        artists = (artists as? Outcome.Success)?.value.orEmpty(),
                        playlists = (playlists as? Outcome.Success)?.value.orEmpty(),
                        starredAlbums = starredResult?.albums.orEmpty(),
                        starredSongs = starredResult?.songs.orEmpty(),
                        endReached = albumList.size < PAGE_SIZE,
                        error = if (albumList.isEmpty()) err else null,
                    )
                }
            }
        }
    }

    fun playLikedFrom(index: Int) {
        val songs = _state.value.starredSongs
        if (songs.isEmpty() || index !in songs.indices) return
        controller.playQueue(songs, startIndex = index)
    }

    fun loadMoreAlbums() {
        val s = _state.value
        if (s.loading || s.loadingMore || s.endReached) return
        val offset = s.albums.size
        _state.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            when (val page = repo.allAlbumsByName(PAGE_SIZE, offset)) {
                is Outcome.Success -> {
                    val incoming = page.value
                    _state.update { cur ->
                        val merged = (cur.albums + incoming).distinctBy { it.id }
                        cur.copy(
                            albums = merged,
                            loadingMore = false,
                            endReached = incoming.size < PAGE_SIZE || merged.size == cur.albums.size,
                        )
                    }
                }
                is Outcome.Failure -> {
                    _state.update { it.copy(loadingMore = false) }
                }
            }
        }
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}

data class LibraryState(
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val endReached: Boolean = false,
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val starredAlbums: List<Album> = emptyList(),
    val starredSongs: List<Song> = emptyList(),
    val error: String? = null,
)
