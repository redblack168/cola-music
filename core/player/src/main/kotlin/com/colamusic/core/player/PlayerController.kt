package com.colamusic.core.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.colamusic.core.common.Logx
import com.colamusic.core.database.dao.RecentSongDao
import com.colamusic.core.database.entity.RecentSongEntity
import com.colamusic.core.download.DownloadRepository
import com.colamusic.core.lyrics.LyricsRepository
import com.colamusic.core.lyrics.LyricsRequest
import com.colamusic.core.model.QualityPolicy
import com.colamusic.core.model.Song
import com.colamusic.core.model.StreamInfo
import com.colamusic.core.model.StreamKind
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single entry point the UI uses to talk to the MediaSession.
 *
 * Obtains a [MediaController] tied to our [MusicService] asynchronously.
 * play() and playQueue() await the controller via a StateFlow so the
 * first tap after cold start doesn't silently drop.
 */
@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamPolicy: StreamPolicy,
    private val preferences: PlayerPreferences,
    private val downloads: DownloadRepository,
    private val lyricsRepo: LyricsRepository,
    private val recentSongDao: RecentSongDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controllerFlow = MutableStateFlow<MediaController?>(null)
    private var positionTicker: Job? = null

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _streamKind = MutableStateFlow(StreamKind.Unknown)
    val streamKind: StateFlow<StreamKind> = _streamKind.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _shuffle = MutableStateFlow(false)
    val shuffleOn: StateFlow<Boolean> = _shuffle.asStateFlow()

    /** 0 = off, 1 = repeat all, 2 = repeat one. Mirrors Media3 Player.REPEAT_MODE_*. */
    private val _repeat = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeat.asStateFlow()

    /** Queue snapshot, rebuilt on timeline change. */
    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    /** Epoch-millis when the sleep timer will pause, or null if none scheduled. */
    private val _sleepDeadline = MutableStateFlow<Long?>(null)
    val sleepDeadline: StateFlow<Long?> = _sleepDeadline.asStateFlow()
    private var sleepJob: Job? = null

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var playJob: Job? = null
    private var sleepEndListener: Player.Listener? = null
    private var lastQueueIds: List<String> = emptyList()

    fun connect() {
        if (controllerFlow.value != null || controllerFuture != null) return
        try {
            val token = SessionToken(context, ComponentName(context, MusicService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            controllerFuture = future
            future.addListener({
                controllerFuture = null
                runCatching {
                    val c = future.get()
                    c.addListener(playerListener)
                    controllerFlow.value = c
                    pushState(c)
                    startPositionTicker(c)
                    Logx.i("player", "MediaController connected")
                }.onFailure {
                    Logx.e("player", "Failed to connect to MusicService", it)
                    _error.value = it.message
                }
            }, ContextCompat.getMainExecutor(context))
        } catch (t: Throwable) {
            controllerFuture = null
            Logx.e("player", "connect() threw", t)
            _error.value = t.message
        }
    }

    fun release() {
        positionTicker?.cancel()
        positionTicker = null
        playJob?.cancel()
        playJob = null
        clearSleepTimerInternal()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controllerFlow.value?.removeListener(playerListener)
        controllerFlow.value?.release()
        controllerFlow.value = null
    }

    /**
     * Media3 does not emit position updates on its own — it only fires player
     * listener callbacks on state changes (play / pause / seek). Synced lyrics
     * need sub-second position ticks, so poll [MediaController.currentPosition]
     * at ~4 Hz while playing. When paused we drop to a 1 Hz idle tick so the
     * seek bar still reflects fresh values after seekTo.
     */
    private fun startPositionTicker(c: MediaController) {
        positionTicker?.cancel()
        positionTicker = scope.launch {
            while (isActive) {
                val playing = runCatching { c.isPlaying }.getOrDefault(false)
                val pos = runCatching { c.currentPosition }.getOrDefault(_positionMs.value)
                val dur = runCatching { c.duration }.getOrDefault(_durationMs.value)
                if (pos >= 0 && pos != _positionMs.value) _positionMs.value = pos
                if (dur > 0 && dur != _durationMs.value) _durationMs.value = dur
                delay(if (playing) 250L else 1000L)
            }
        }
    }

    /** Suspends until the controller is ready or 5 s elapse. */
    private suspend fun awaitController(): MediaController? {
        controllerFlow.value?.let { return it }
        connect()
        return withTimeoutOrNull(5_000) { controllerFlow.filterNotNull().first() }
    }

    private fun logRecent(song: Song) {
        scope.launch {
            runCatching {
                recentSongDao.upsert(
                    RecentSongEntity(
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        albumId = song.albumId,
                        coverArt = song.coverArt,
                        duration = song.duration,
                        playedAtMs = System.currentTimeMillis(),
                    )
                )
            }.onFailure { Logx.w("player", "recent log failed: ${it.message}") }
        }
    }

    fun play(song: Song): Job {
        playJob?.cancel()
        val job = scope.launch {
            prefetchMetadata(song)
            logRecent(song)
            try {
                val policy = preferences.policy.first()
                val allow = preferences.allowMobileOriginal.first()
                val info = resolveStream(song, policy, allow)
                if (info.url.isBlank()) {
                    Logx.w("player", "play() skipped: empty stream url for ${song.id}")
                    _error.value = "未登录或流地址为空"
                    return@launch
                }
                val c = awaitController() ?: run {
                    Logx.e("player", "play() timed out waiting for MediaController")
                    _error.value = "播放服务未就绪"
                    return@launch
                }
                c.setMediaItem(song.toMediaItem(info))
                c.prepare()
                c.playWhenReady = true
                _currentSong.value = song
                _streamKind.value = info.kind
                _error.value = null
                Logx.i("player", "play(${song.id}) kind=${info.kind} url=${info.url.take(80)}")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logx.e("player", "play(${song.id}) failed", t)
                _error.value = t.message
            }
        }
        playJob = job
        return job
    }

    /** Shuffles [songs] and plays the queue from index 0. */
    fun playShuffle(songs: List<Song>) {
        if (songs.isEmpty()) return
        playQueue(songs.shuffled(), startIndex = 0)
    }

    fun playQueue(songs: List<Song>, startIndex: Int = 0): Job {
        if (songs.isEmpty()) return scope.launch {}
        playJob?.cancel()
        val safeStart = startIndex.coerceIn(0, songs.lastIndex)
        val job = scope.launch {
            val startSong = songs[safeStart]
            prefetchMetadata(startSong)
            logRecent(startSong)
            try {
                val policy = preferences.policy.first()
                val allow = preferences.allowMobileOriginal.first()
                val resolved: List<Pair<Song, StreamInfo>> = withContext(Dispatchers.IO) {
                    coroutineScope {
                        songs.map { song ->
                            async { song to resolveStream(song, policy, allow) }
                        }.awaitAll()
                    }
                }
                val startInfo = resolved[safeStart].second
                if (startInfo.url.isBlank()) {
                    Logx.w("player", "playQueue() skipped: empty stream url for ${startSong.id}")
                    _error.value = "未登录或流地址为空"
                    return@launch
                }
                val items = resolved.map { (song, info) -> song.toMediaItem(info) }
                val c = awaitController() ?: run {
                    Logx.e("player", "playQueue() timed out waiting for MediaController")
                    _error.value = "播放服务未就绪"
                    return@launch
                }
                c.setMediaItems(items, safeStart, 0L)
                c.prepare()
                c.playWhenReady = true
                _currentSong.value = startSong
                _streamKind.value = startInfo.kind
                _error.value = null
                Logx.i("player", "playQueue() size=${items.size} start=$safeStart")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logx.e("player", "playQueue() failed", t)
                _error.value = t.message
            }
        }
        playJob = job
        return job
    }

    fun toggle() {
        val c = controllerFlow.value ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun seekTo(ms: Long) { controllerFlow.value?.seekTo(ms) }
    fun next() { controllerFlow.value?.seekToNextMediaItem() }
    fun previous() { controllerFlow.value?.seekToPreviousMediaItem() }

    fun setShuffleEnabled(on: Boolean) {
        val c = controllerFlow.value ?: return
        c.shuffleModeEnabled = on
        _shuffle.value = on
    }

    fun toggleShuffle() = setShuffleEnabled(!_shuffle.value)

    /** Cycle off → all → one → off. */
    fun cycleRepeat() {
        val c = controllerFlow.value ?: return
        val next = when (_repeat.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        c.repeatMode = next
        _repeat.value = next
    }

    fun removeFromQueue(index: Int) {
        val c = controllerFlow.value ?: return
        if (index < 0 || index >= c.mediaItemCount) return
        c.removeMediaItem(index)
    }

    fun moveInQueue(from: Int, to: Int) {
        val c = controllerFlow.value ?: return
        if (from == to) return
        if (from < 0 || from >= c.mediaItemCount) return
        if (to < 0 || to >= c.mediaItemCount) return
        c.moveMediaItem(from, to)
    }

    fun jumpTo(index: Int) {
        val c = controllerFlow.value ?: return
        if (index < 0 || index >= c.mediaItemCount) return
        c.seekTo(index, 0L)
        c.playWhenReady = true
    }

    private fun clearSleepTimerInternal() {
        sleepJob?.cancel()
        sleepJob = null
        sleepEndListener?.let { listener ->
            controllerFlow.value?.removeListener(listener)
        }
        sleepEndListener = null
        _sleepDeadline.value = null
    }

    /** Schedule a pause after [minutes] minutes. Pass 0 / null to cancel. */
    fun setSleepTimer(minutes: Int?) {
        clearSleepTimerInternal()
        if (minutes == null || minutes <= 0) return
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        _sleepDeadline.value = deadline
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            runCatching { controllerFlow.value?.pause() }
            _sleepDeadline.value = null
            sleepJob = null
        }
    }

    fun sleepAtEndOfSong() {
        clearSleepTimerInternal()
        // We flag via deadline=-1 so the UI knows "end of song" is armed.
        _sleepDeadline.value = -1L
        sleepJob = scope.launch {
            val c = awaitController() ?: run {
                _sleepDeadline.value = null
                return@launch
            }
            val listener = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    c.pause()
                    c.removeListener(this)
                    if (sleepEndListener === this) sleepEndListener = null
                    _sleepDeadline.value = null
                    sleepJob = null
                }
            }
            sleepEndListener = listener
            c.addListener(listener)
        }
    }

    /**
     * Kicks off a best-effort background fetch of the song's lyrics (via the
     * full provider chain, cached to Room + filesDir/lyrics/). Lyrics screen
     * and notification will see the cached copy next time without a round-trip.
     *
     * The metadata (title/artist/album/track/disc/duration/bitRate/sampleRate/
     * bitDepth/suffix/coverArt) is already part of the Song object we received
     * from the library browse, so there's nothing additional to persist there —
     * the existing Room caching happens on album load.
     *
     * Note on "store back to the server": Navidrome / Subsonic does not expose
     * write endpoints for track tags or lyrics — only favorites, ratings,
     * playlists, shares. Lyrics therefore always cache client-side.
     */
    private fun prefetchMetadata(song: Song) {
        // Tell the lyrics repo which song is now "active" — any in-flight
        // resolver work for a previous song will silently drop its result
        // when it completes (race fix; without this, a slow lookup for the
        // previous track can overwrite the new track's lyrics flow).
        lyricsRepo.setActiveSong(song.id)
        scope.launch {
            runCatching {
                lyricsRepo.loadFor(
                    LyricsRequest(
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        durationSec = song.duration,
                        track = song.track,
                        disc = song.disc,
                    ),
                    forceRefresh = false,
                )
            }.onFailure { Logx.w("player", "lyrics prefetch for ${song.id} failed: ${it.message}") }
        }
    }

    /** Offline-first — file URI if downloaded, else delegate to [StreamPolicy]. */
    private suspend fun resolveStream(song: Song, policy: QualityPolicy, allow: Boolean): StreamInfo {
        val local = runCatching { downloads.offlineFileFor(song.id) }
            .onFailure { Logx.w("player", "offlineFileFor(${song.id}) failed: ${it.message}") }
            .getOrNull()
        if (local != null) {
            return StreamInfo(
                url = local.toURI().toString(),
                kind = StreamKind.Downloaded,
                requestedFormat = song.suffix,
                maxBitRate = null,
                contentType = song.contentType,
            )
        }
        return streamPolicy.resolve(song, policy, allow)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlayingNow: Boolean) {
            _isPlaying.value = isPlayingNow
            controllerFlow.value?.let { pushState(it) }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val song = mediaItem?.toSongOrNull()
            if (song != null) {
                _currentSong.value = song
                logRecent(song)
                // Refresh the stream-kind chip (original vs. transcoded etc.)
                // AND kick a lyrics prefetch for the new track. Without this,
                // auto-advance through a queue would never populate lyrics
                // because prefetchMetadata is only called from play/playQueue.
                prefetchMetadata(song)
                scope.launch {
                    val policy = preferences.policy.first()
                    val allow = preferences.allowMobileOriginal.first()
                    _streamKind.value = resolveStream(song, policy, allow).kind
                }
            }
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            controllerFlow.value?.let { pushState(it) }
        }
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            controllerFlow.value?.let { rebuildQueue(it) }
        }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _shuffle.value = shuffleModeEnabled
        }
        override fun onRepeatModeChanged(repeatMode: Int) {
            _repeat.value = repeatMode
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            Logx.e("player", "Playback error: ${error.errorCodeName} ${error.message}", error)
            _error.value = "${error.errorCodeName}: ${error.message}"
        }
    }

    private fun rebuildQueue(c: MediaController) {
        val count = c.mediaItemCount
        val ids = ArrayList<String>(count)
        for (i in 0 until count) {
            ids += c.getMediaItemAt(i).mediaId
        }
        // Skip full list rebuild when only metadata (e.g. live lyric line) changed.
        if (ids == lastQueueIds && _queue.value.size == count) return
        lastQueueIds = ids
        val out = ArrayList<Song>(count)
        for (i in 0 until count) {
            c.getMediaItemAt(i).toSongOrNull()?.let { out += it }
        }
        _queue.value = out
    }

    private fun pushState(c: MediaController) {
        _isPlaying.value = c.isPlaying
        _positionMs.value = c.currentPosition
        _durationMs.value = if (c.duration > 0) c.duration else 0L
        _shuffle.value = c.shuffleModeEnabled
        _repeat.value = c.repeatMode
        rebuildQueue(c)
        val mi = runCatching { c.currentMediaItem }.getOrNull()
        val song = mi?.toSongOrNull()
        if (song != null && _currentSong.value?.id != song.id) {
            _currentSong.value = song
            prefetchMetadata(song)
        }
    }

    private fun Song.toMediaItem(info: StreamInfo): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setUri(info.url)
            .setCustomCacheKey(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setAlbumArtist(artist)
                    .setTrackNumber(track)
                    .setDiscNumber(disc)
                    .setExtras(android.os.Bundle().apply {
                        putString(META_SUFFIX, suffix)
                        putInt(META_BITRATE, bitRate ?: 0)
                        putInt(META_SAMPLE_RATE, sampleRate ?: 0)
                        putInt(META_BIT_DEPTH, bitDepth ?: 0)
                        putString(META_STREAM_KIND, info.kind.name)
                        putString(META_COVER_ART, coverArt)
                        putInt(META_DURATION, duration)
                        putString(META_ALBUM_ID, albumId)
                        putString(META_ARTIST_ID, artistId)
                        putBoolean(META_STARRED, starred)
                        putString(META_PATH, path)
                        putString(META_REAL_ARTIST, artist)
                    })
                    .build()
            )
            .build()

    private fun MediaItem.toSongOrNull(): Song? {
        val e = mediaMetadata.extras ?: return null
        return Song(
            id = mediaId,
            title = mediaMetadata.title?.toString() ?: "",
            album = mediaMetadata.albumTitle?.toString(),
            albumId = e.getString(META_ALBUM_ID),
            artist = e.getString(META_REAL_ARTIST) ?: mediaMetadata.artist?.toString(),
            artistId = e.getString(META_ARTIST_ID),
            track = mediaMetadata.trackNumber,
            disc = mediaMetadata.discNumber,
            duration = e.getInt(META_DURATION, 0),
            bitRate = e.getInt(META_BITRATE).takeIf { it > 0 },
            sampleRate = e.getInt(META_SAMPLE_RATE).takeIf { it > 0 },
            bitDepth = e.getInt(META_BIT_DEPTH).takeIf { it > 0 },
            suffix = e.getString(META_SUFFIX),
            coverArt = e.getString(META_COVER_ART),
            starred = e.getBoolean(META_STARRED, false),
            path = e.getString(META_PATH),
        )
    }

    companion object {
        private const val META_SUFFIX = "cola.suffix"
        private const val META_BITRATE = "cola.bitrate"
        private const val META_SAMPLE_RATE = "cola.sampleRate"
        private const val META_BIT_DEPTH = "cola.bitDepth"
        private const val META_STREAM_KIND = "cola.streamKind"
        private const val META_COVER_ART = "cola.coverArt"
        private const val META_DURATION = "cola.duration"
        private const val META_ALBUM_ID = "cola.albumId"
        private const val META_ARTIST_ID = "cola.artistId"
        private const val META_STARRED = "cola.starred"
        private const val META_PATH = "cola.path"
        const val META_REAL_ARTIST = "cola.realArtist"
    }
}
