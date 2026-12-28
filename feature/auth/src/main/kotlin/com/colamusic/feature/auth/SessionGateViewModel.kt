package com.colamusic.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.colamusic.core.network.SessionStore
import com.colamusic.core.network.emby.EmbySessionStore
import com.colamusic.core.network.plex.PlexSessionStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class SessionGateViewModel @Inject constructor(
    subsonic: SessionStore,
    plex: PlexSessionStore,
    emby: EmbySessionStore,
) : ViewModel() {

    /** Logged in if ANY backend has a saved session. */
    val isLoggedIn: StateFlow<Boolean> = combine(
        subsonic.current, plex.current, emby.current,
    ) { s, p, e ->
        s != null || p != null || e != null
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        subsonic.current.value != null
            || plex.current.value != null
            || emby.current.value != null,
    )
}
