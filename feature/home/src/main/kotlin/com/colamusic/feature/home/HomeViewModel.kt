package com.colamusic.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.common.LibrarySyncTrigger
import com.colamusic.core.common.Outcome
import com.colamusic.core.database.dao.RecentSongDao
import com.colamusic.core.database.entity.RecentSongEntity
import com.colamusic.core.model.Album
import com.colamusic.core.model.Song
import com.colamusic.core.network.ActiveServerPreferences
import com.colamusic.core.network.MusicServerRepository
import com.colamusic.core.network.ServerType
import com.colamusic.core.network.scanAndWait
import com.colamusic.core.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repo: MusicServerRepository,
    private val controller: PlayerController,
    private val recentSongDao: RecentSongDao,
    private val syncTrigger: LibrarySyncTrigger,
    activeServer: ActiveServerPreferences,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeState(serverType = activeServer.valueNow()))
    val state: StateFlow<HomeState> = _state.asStateFlow()

    val recentlyPlayed: StateFlow<List<RecentSongEntity>> = recentSongDao.observe(20)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun playRecent(e: RecentSongEntity) {
        controller.play(
            Song(
                id = e.songId,
                title = e.title,
                album = e.album,
                albumId = e.albumId,
                artist = e.artist,
                artistId = null,
                duration = e.duration,
                coverArt = e.coverArt,
            )
        )
    }

    init {
        activeServer.active
            .onEach { t ->
                _state.update { it.copy(serverType = t) }
                refresh()
            }
            .launchIn(viewModelScope)

        repo.selectedMusicFolderId
            .drop(1)
            .onEach { refresh() }
            .launchIn(viewModelScope)
    }

    fun scanAndRefresh() {
        if (_state.value.scanning) return
        viewModelScope.launch {
            _state.update { it.copy(scanning = true) }
            repo.scanAndWait(maxWaitMs = 12_000L, pollIntervalMs = 1_000L)
            syncTrigger.syncNow(replaceExisting = true)
            _state.update { it.copy(scanning = false) }
            refresh()
        }
    }

    fun refresh() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            coroutineScope {
                val frequentD = async { repo.frequent(30) }
                val recentD = async { repo.recent(20) }
                val starredD = async { repo.starred() }
                val newestD = async { repo.newest(30) }

                val frequent = frequentD.await()
                val recent = recentD.await()
                val starred = starredD.await()
                val newest = newestD.await()

                _state.update {
                    it.copy(
                        loading = false,
                        mostPlayed = (frequent as? Outcome.Success)?.value.orEmpty(),
                        recent = (recent as? Outcome.Success)?.value.orEmpty(),
                        favorites = (starred as? Outcome.Success)?.value?.albums.orEmpty(),
                        newest = (newest as? Outcome.Success)?.value.orEmpty(),
                        error = listOfNotNull(
                            (frequent as? Outcome.Failure)?.message,
                            (recent as? Outcome.Failure)?.message,
                            (newest as? Outcome.Failure)?.message,
                        ).firstOrNull(),
                    )
                }
            }
        }
    }

    fun shuffleAll(onStarted: () -> Unit = {}) {
        _state.update { it.copy(shuffling = true) }
        viewModelScope.launch {
            when (val o = repo.randomSongs(size = 200)) {
                is Outcome.Success -> {
                    if (o.value.isNotEmpty()) {
                        controller.playShuffle(o.value)
                        onStarted()
                    }
                    _state.update { it.copy(shuffling = false) }
                }
                is Outcome.Failure -> _state.update {
                    it.copy(shuffling = false, error = o.message ?: "随机播放失败")
                }
            }
        }
    }
}

data class HomeState(
    val serverType: ServerType = ServerType.Subsonic,
    val loading: Boolean = true,
    val scanning: Boolean = false,
    val shuffling: Boolean = false,
    val mostPlayed: List<Album> = emptyList(),
    val recent: List<Album> = emptyList(),
    val favorites: List<Album> = emptyList(),
    val newest: List<Album> = emptyList(),
    val error: String? = null,
)
