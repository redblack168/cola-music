package com.colamusic.core.network

import com.colamusic.core.common.Outcome
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.LibraryScanStatus
import com.colamusic.core.model.MusicFolder
import com.colamusic.core.model.Playlist
import com.colamusic.core.model.SearchResult
import com.colamusic.core.model.Song
import com.colamusic.core.network.emby.EmbyRepository
import com.colamusic.core.network.plex.PlexRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delegates every [MusicServerRepository] call to whichever concrete
 * implementation matches [ActiveServerPreferences.active]. Feature VMs
 * inject this single interface and never know which backend is live.
 *
 * Logout clears all backends so a fresh login lands in a clean slate.
 * The login() entry point routes to the backend matching the config's
 * ServerType — callers pass [SubsonicConfig.baseUrl] etc. regardless of
 * backend and the dispatcher figures out where it goes.
 */
@Singleton
class DispatchingMusicServerRepository @Inject constructor(
    private val subsonic: SubsonicRepository,
    private val plex: PlexRepository,
    private val emby: EmbyRepository,
    private val activePrefs: ActiveServerPreferences,
) : MusicServerRepository {

    private val active: MusicServerRepository
        get() = when (activePrefs.valueNow()) {
            ServerType.Subsonic -> subsonic
            ServerType.Plex -> plex
            // Emby and Jellyfin share the EmbyRepository — Jellyfin is a hard
            // fork of Emby and the REST surface we rely on (auth, Items,
            // Audio/stream, Images/Primary, PlayedItems, FavoriteItems) is
            // identical. The two separate chips just let the user pick the
            // label that matches their actual server.
            ServerType.Emby, ServerType.Jellyfin -> emby
        }

    override val currentConfig: SubsonicConfig? get() = active.currentConfig

    override val selectedMusicFolderId: StateFlow<String?> get() = subsonic.selectedMusicFolderId

    override fun selectMusicFolder(folderId: String?) = active.selectMusicFolder(folderId)

    override suspend fun musicFolders(): Outcome<List<MusicFolder>> = active.musicFolders()

    override suspend fun triggerScan(): Outcome<LibraryScanStatus> = active.triggerScan()

    override suspend fun scanStatus(): Outcome<LibraryScanStatus> = active.scanStatus()

    override suspend fun ping(): Outcome<Boolean> = active.ping()

    /**
     * login() is the one method that has to route based on *intended*
     * server type, not the currently-active one. The caller sets
     * `ActiveServerPreferences` BEFORE calling login(), so `active`
     * already points at the right backend.
     */
    override suspend fun login(config: SubsonicConfig): Outcome<SessionProbe> {
        val type = activePrefs.valueNow()
        val target = pickRepo(type)
        val result = target.login(config)
        if (result is Outcome.Success) {
            // Wipe any prior session from a different backend only after the new login succeeds.
            listOf(subsonic, plex, emby).forEach { repo ->
                if (repo != target) repo.logout()
            }
        }
        return result
    }

    override fun logout() {
        // Clear all — logout is unambiguous.
        subsonic.logout()
        plex.logout()
        emby.logout()
    }

    private fun pickRepo(type: ServerType): MusicServerRepository = when (type) {
        ServerType.Subsonic -> subsonic
        ServerType.Plex -> plex
        ServerType.Emby, ServerType.Jellyfin -> emby
    }

    override suspend fun newest(size: Int, offset: Int): Outcome<List<Album>> =
        active.newest(size, offset)

    override suspend fun recent(size: Int, offset: Int): Outcome<List<Album>> =
        active.recent(size, offset)

    override suspend fun frequent(size: Int, offset: Int): Outcome<List<Album>> =
        active.frequent(size, offset)

    override suspend fun starred(): Outcome<SearchResult> = active.starred()

    override suspend fun allAlbumsByName(size: Int, offset: Int): Outcome<List<Album>> =
        active.allAlbumsByName(size, offset)

    override suspend fun artists(): Outcome<List<Artist>> = active.artists()

    override suspend fun artistAlbums(artistId: String): Outcome<List<Album>> =
        active.artistAlbums(artistId)

    override suspend fun albumSongs(albumId: String): Outcome<AlbumWithSongs> =
        active.albumSongs(albumId)

    override suspend fun songById(songId: String): Outcome<Song> =
        active.songById(songId)

    override suspend fun randomSongs(size: Int): Outcome<List<Song>> =
        active.randomSongs(size)

    override suspend fun search(query: String): Outcome<SearchResult> =
        active.search(query)

    override suspend fun playlists(): Outcome<List<Playlist>> = active.playlists()

    override suspend fun playlist(id: String): Outcome<PlaylistWithSongs> = active.playlist(id)

    override suspend fun createPlaylist(name: String, songIds: List<String>): Outcome<String> =
        active.createPlaylist(name, songIds)

    override suspend fun addToPlaylist(playlistId: String, songIds: List<String>): Outcome<Unit> =
        active.addToPlaylist(playlistId, songIds)

    override suspend fun star(
        songId: String?, albumId: String?, artistId: String?,
    ): Outcome<Unit> = active.star(songId, albumId, artistId)

    override suspend fun unstar(
        songId: String?, albumId: String?, artistId: String?,
    ): Outcome<Unit> = active.unstar(songId, albumId, artistId)

    override suspend fun scrobble(songId: String): Outcome<Unit> = active.scrobble(songId)
}
