package com.colamusic.core.network

import com.colamusic.core.common.Logx
import com.colamusic.core.common.Outcome
import com.colamusic.core.common.outcome
import com.colamusic.core.model.Album
import com.colamusic.core.model.Artist
import com.colamusic.core.model.LibraryScanStatus
import com.colamusic.core.model.MusicFolder
import com.colamusic.core.model.Playlist
import com.colamusic.core.model.SearchResult
import com.colamusic.core.model.Song
import com.colamusic.core.network.dto.AlbumDetailDto
import com.colamusic.core.network.dto.AlbumDto
import com.colamusic.core.network.dto.ArtistDto
import com.colamusic.core.network.dto.PlaylistDetailDto
import com.colamusic.core.network.dto.PlaylistDto
import com.colamusic.core.network.dto.Search3Body
import com.colamusic.core.network.dto.SongDto
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubsonicRepository @Inject constructor(
    private val api: SubsonicApi,
    private val sessionStore: SessionStore,
    private val folderStore: MusicFolderSelectionStore,
) : MusicServerRepository {
    override val currentConfig: SubsonicConfig? get() = sessionStore.current.value

    override val selectedMusicFolderId: StateFlow<String?> get() = folderStore.selectedFolderId

    override fun selectMusicFolder(folderId: String?) = folderStore.select(folderId)

    override suspend fun musicFolders(): Outcome<List<MusicFolder>> = outcome {
        val r = api.getMusicFolders().response
        checkOk(r.status, r.error, "musicFolders")
        r.musicFolders?.musicFolder.orEmpty().map { dto ->
            val idStr = dto.id.content
            MusicFolder(
                id = idStr,
                name = dto.name?.takeIf { it.isNotBlank() } ?: "目录 $idStr",
            )
        }
    }

    override suspend fun triggerScan(): Outcome<LibraryScanStatus> = outcome {
        val r = api.startScan().response
        if (r.status != "ok") {
            // Subsonic error code 50 = "User is not authorized for the given operation" (non-admin account).
            if (r.error?.code == 50) {
                return@outcome LibraryScanStatus(scanning = false, supported = false)
            }
            checkOk(r.status, r.error, "startScan")
        }
        val body = r.scanStatus
        LibraryScanStatus(
            scanning = body?.scanning ?: false,
            count = body?.count,
            supported = true,
        )
    }

    override suspend fun scanStatus(): Outcome<LibraryScanStatus> = outcome {
        val r = api.getScanStatus().response
        checkOk(r.status, r.error, "getScanStatus")
        val body = r.scanStatus
        LibraryScanStatus(
            scanning = body?.scanning ?: false,
            count = body?.count,
            supported = true,
        )
    }

    override suspend fun ping(): Outcome<Boolean> = outcome {
        val resp = api.ping().response
        if (resp.status != "ok") error(resp.error?.message ?: "Ping failed: ${resp.status}")
        true
    }

    /** Tries a login with the supplied config. Persists only after ping succeeds. */
    override suspend fun login(config: SubsonicConfig): Outcome<SessionProbe> = outcome {
        sessionStore.setPending(config)
        try {
            val ping = api.ping().response
            if (ping.status != "ok") {
                error(ping.error?.message ?: "Auth failed")
            }
            val extensions = runCatching {
                api.getOpenSubsonicExtensions().response.openSubsonicExtensions
            }.getOrDefault(emptyList())
            sessionStore.save(config)
            folderStore.clear()
            SessionProbe(
                serverVersion = ping.serverVersion,
                openSubsonic = ping.openSubsonic,
                extensionNames = extensions.map { it.name },
            ).also { Logx.i("net", "Logged in: $it") }
        } finally {
            sessionStore.setPending(null)
        }
    }

    override fun logout() {
        folderStore.clear()
        sessionStore.clear()
    }

    private fun checkOk(status: String, err: com.colamusic.core.network.dto.SubsonicError?, op: String) {
        if (status != "ok") {
            if (err?.code == 70) {
                throw NoSuchElementException(err.message.ifBlank { "$op: not found" })
            }
            error(err?.message ?: "$op failed: $status")
        }
    }

    override suspend fun newest(size: Int, offset: Int): Outcome<List<Album>> = outcome {
        val r = api.getAlbumList2("newest", size = size, offset = offset, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "newest")
        r.albumList2?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun recent(size: Int, offset: Int): Outcome<List<Album>> = outcome {
        val r = api.getAlbumList2("recent", size = size, offset = offset, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "recent")
        r.albumList2?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun frequent(size: Int, offset: Int): Outcome<List<Album>> = outcome {
        val r = api.getAlbumList2("frequent", size = size, offset = offset, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "frequent")
        r.albumList2?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun starred(): Outcome<SearchResult> = outcome {
        val r = api.getStarred2(musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "starred")
        val s = r.starred2
        SearchResult(
            artists = s?.artist.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() },
            albums = s?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() },
            songs = s?.song.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() },
        )
    }

    override suspend fun allAlbumsByName(size: Int, offset: Int): Outcome<List<Album>> = outcome {
        val r = api.getAlbumList2("alphabeticalByName", size = size, offset = offset, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "allAlbumsByName")
        r.albumList2?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun artists(): Outcome<List<Artist>> = outcome {
        val r = api.getArtists(musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "artists")
        r.artists?.index.orEmpty()
            .flatMap { it.artist }
            .filter { it.id.isNotBlank() }
            .map { it.toDomain() }
    }

    override suspend fun artistAlbums(artistId: String): Outcome<List<Album>> = outcome {
        val r = api.getArtist(artistId).response
        checkOk(r.status, r.error, "artistAlbums")
        r.artist?.album.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun albumSongs(albumId: String): Outcome<AlbumWithSongs> = outcome {
        val r = api.getAlbum(albumId).response
        checkOk(r.status, r.error, "albumSongs")
        val detail = r.album ?: throw NoSuchElementException("Album $albumId not found")
        detail.toDomain()
    }

    override suspend fun songById(songId: String): Outcome<Song> = outcome {
        val r = api.getSong(songId).response
        checkOk(r.status, r.error, "songById")
        val dto = r.song?.takeIf { it.id.isNotBlank() }
            ?: throw NoSuchElementException("Song $songId not found")
        dto.toDomain()
    }

    override suspend fun randomSongs(size: Int): Outcome<List<Song>> = outcome {
        val r = api.getRandomSongs(size = size, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "randomSongs")
        r.randomSongs?.song.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun search(query: String): Outcome<SearchResult> = outcome {
        val r = api.search3(query, musicFolderId = folderStore.current()).response
        checkOk(r.status, r.error, "search")
        val s = r.searchResult3 ?: Search3Body()
        SearchResult(
            artists = s.artist.filter { it.id.isNotBlank() }.map { it.toDomain() },
            albums = s.album.filter { it.id.isNotBlank() }.map { it.toDomain() },
            songs = s.song.filter { it.id.isNotBlank() }.map { it.toDomain() },
        )
    }

    override suspend fun playlists(): Outcome<List<Playlist>> = outcome {
        val r = api.getPlaylists().response
        checkOk(r.status, r.error, "playlists")
        r.playlists?.playlist.orEmpty().filter { it.id.isNotBlank() }.map { it.toDomain() }
    }

    override suspend fun playlist(id: String): Outcome<PlaylistWithSongs> = outcome {
        val r = api.getPlaylist(id).response
        checkOk(r.status, r.error, "playlist")
        r.playlist?.toDomain() ?: throw NoSuchElementException("Playlist $id not found")
    }

    override suspend fun createPlaylist(name: String, songIds: List<String>): Outcome<String> = outcome {
        val resp = api.createPlaylist(name = name, songIds = songIds).response
        if (resp.status != "ok") error(resp.error?.message ?: "createPlaylist failed")
        resp.playlist?.id ?: error("createPlaylist: server returned no id")
    }

    override suspend fun addToPlaylist(playlistId: String, songIds: List<String>): Outcome<Unit> = outcome {
        if (songIds.isEmpty()) return@outcome
        val resp = api.updatePlaylist(playlistId = playlistId, songIdToAdd = songIds).response
        if (resp.status != "ok") error(resp.error?.message ?: "updatePlaylist failed")
    }

    override suspend fun star(songId: String?, albumId: String?, artistId: String?): Outcome<Unit> = outcome {
        api.star(songId, albumId, artistId).response.let {
            if (it.status != "ok") error(it.error?.message ?: "Star failed")
        }
    }

    override suspend fun unstar(songId: String?, albumId: String?, artistId: String?): Outcome<Unit> = outcome {
        api.unstar(songId, albumId, artistId).response.let {
            if (it.status != "ok") error(it.error?.message ?: "Unstar failed")
        }
    }

    override suspend fun scrobble(songId: String): Outcome<Unit> = outcome {
        api.scrobble(songId).response.let {
            if (it.status != "ok") Logx.w("scrobble", it.error?.message ?: "failed")
        }
    }
}

data class SessionProbe(
    val serverVersion: String?,
    val openSubsonic: Boolean,
    val extensionNames: List<String>,
)

data class AlbumWithSongs(val album: Album, val songs: List<Song>)
data class PlaylistWithSongs(val playlist: Playlist, val songs: List<Song>)

private fun AlbumDto.toDomain(): Album = Album(
    id = id,
    name = name?.takeIf { it.isNotBlank() }
        ?: title?.takeIf { it.isNotBlank() }
        ?: album?.takeIf { it.isNotBlank() }
        ?: "(未知专辑)",
    artist = artist?.takeIf { it.isNotBlank() }
        ?: displayArtist?.takeIf { it.isNotBlank() }
        ?: "(未知艺术家)",
    artistId = artistId,
    year = year,
    genre = genre,
    coverArt = coverArt,
    songCount = songCount,
    duration = duration,
    created = created,
    starred = starred != null,
)

private fun AlbumDetailDto.toDomain(): AlbumWithSongs = AlbumWithSongs(
    album = Album(
        id = id,
        name = name?.takeIf { it.isNotBlank() }
            ?: title?.takeIf { it.isNotBlank() }
            ?: "(未知专辑)",
        artist = artist?.takeIf { it.isNotBlank() }
            ?: displayArtist?.takeIf { it.isNotBlank() }
            ?: "(未知艺术家)",
        artistId = artistId,
        year = year,
        genre = genre,
        coverArt = coverArt,
        songCount = songCount,
        duration = duration,
    ),
    songs = song.filter { it.id.isNotBlank() }.map { it.toDomain() },
)

private fun SongDto.toDomain(): Song {
    val fallbackFromPath = path
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.substringBeforeLast('.')
        ?.takeIf { it.isNotBlank() }
    return Song(
        id = id,
        title = title?.takeIf { it.isNotBlank() } ?: fallbackFromPath ?: "(未知曲目)",
        album = album?.takeIf { it.isNotBlank() },
        albumId = albumId,
        artist = artist?.takeIf { it.isNotBlank() } ?: displayArtist?.takeIf { it.isNotBlank() },
        artistId = artistId,
        track = track,
        disc = discNumber,
        duration = duration,
        bitRate = bitRate,
        sampleRate = samplingRate,
        bitDepth = bitDepth,
        channelCount = channelCount,
        contentType = contentType,
        suffix = suffix,
        size = size,
        coverArt = coverArt,
        starred = starred != null,
        path = path,
    )
}

private fun ArtistDto.toDomain(): Artist = Artist(
    id = id,
    name = name?.takeIf { it.isNotBlank() } ?: "(未知艺术家)",
    albumCount = albumCount,
    coverArt = coverArt,
)

private fun PlaylistDto.toDomain(): Playlist = Playlist(
    id = id,
    name = name?.takeIf { it.isNotBlank() } ?: "(未命名歌单)",
    owner = owner,
    public = public,
    songCount = songCount,
    duration = duration,
    comment = comment,
    coverArt = coverArt,
)

private fun PlaylistDetailDto.toDomain(): PlaylistWithSongs = PlaylistWithSongs(
    playlist = Playlist(
        id = id,
        name = name?.takeIf { it.isNotBlank() } ?: "(未命名歌单)",
        owner = owner,
        public = public,
        songCount = songCount,
        duration = duration,
    ),
    songs = entry.filter { it.id.isNotBlank() }.map { it.toDomain() },
)
