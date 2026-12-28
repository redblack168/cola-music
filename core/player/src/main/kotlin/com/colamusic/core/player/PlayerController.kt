package com.colamusic.core.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.colamusic.core.common.Logx
import com.colamusic.core.database.dao.RecentSongDao
import com.colamusic.core.database.entity.RecentSongEntity
import com.colamusic.core.download.DownloadRepository
import com.colamusic.core.lyrics.LyricsRepository
import com.colamusic.core.lyrics.LyricsRequest
import com.colamusic.core.model.ObservedAudioFormat
import com.colamusic.core.model.PlaybackQualityState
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

    private val _playbackQuality = MutableStateFlow(PlaybackQualityState())
    val playbackQuality: StateFlow<PlaybackQualityState> = _playbackQuality.asStateFlow()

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

    internal fun setActiveTrackQuality(song: Song, quality: PlaybackQualityState) {
        // Always clear stale observed codec when switching tracks.
        val clean = quality.copy(observed = null)
        _currentSong.value = song
        _playbackQuality.value = clean
        _streamKind.value = clean.effectiveKind(song.isLossless)
    }

    internal fun applyObservedFormat(observed: ObservedAudioFormat?) {
        val next = _playbackQuality.value.copy(observed = observed)
        _playbackQuality.value = next
        _streamKind.value = next.effectiveKind(_currentSong.value?.isLossless == true)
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
                setActiveTrackQuality(song, qualityFromStreamInfo(info))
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
                setActiveTrackQuality(startSong, qualityFromStreamInfo(startInfo))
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
     * full provider chain, cached to Room + filesDir/lyrics/).
     */
    private fun prefetchMetadata(song: Song) {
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
                requestedPolicy = policy,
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
                // Preserve the item's actual baked policy/kind and immediately clear stale codec.
                setActiveTrackQuality(song, mediaItem.toPlaybackQualityState())
                logRecent(song)
                prefetchMetadata(song)
            } else {
                applyObservedFormat(null)
            }
        }
        override fun onTracksChanged(tracks: Tracks) {
            val observed = extractObservedAudio(tracks)
            if (observed != null) {
                applyObservedFormat(observed)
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
        if (song != null && (_currentSong.value?.id != song.id || _playbackQuality.value.streamKind == StreamKind.Unknown)) {
            setActiveTrackQuality(song, mi.toPlaybackQualityState())
            prefetchMetadata(song)
        }
        val observed = runCatching { extractObservedAudio(c.currentTracks) }.getOrNull()
        if (observed != null) {
            applyObservedFormat(observed)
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
                    .setExtras(packMediaItemExtras(this, info))
                    .build()
            )
            .build()

    private fun MediaItem.toSongOrNull(): Song? {
        val e = mediaMetadata.extras ?: return null
        return unpackSongFromExtras(
            mediaId = mediaId,
            title = mediaMetadata.title?.toString() ?: "",
            album = mediaMetadata.albumTitle?.toString(),
            artistFallback = mediaMetadata.artist?.toString(),
            track = mediaMetadata.trackNumber,
            disc = mediaMetadata.discNumber,
            extras = BundleExtrasReader(e),
        )
    }

    private fun MediaItem.toPlaybackQualityState(): PlaybackQualityState {
        val e = mediaMetadata.extras ?: return PlaybackQualityState()
        return unpackQualityFromExtras(BundleExtrasReader(e))
    }

    internal interface ExtrasReader {
        fun getString(key: String): String?
        fun getInt(key: String, default: Int = 0): Int
        fun getLong(key: String, default: Long = 0L): Long
        fun getBoolean(key: String, default: Boolean = false): Boolean
    }

    private class BundleExtrasReader(private val bundle: Bundle) : ExtrasReader {
        override fun getString(key: String): String? = bundle.getString(key)
        override fun getInt(key: String, default: Int): Int = bundle.getInt(key, default)
        override fun getLong(key: String, default: Long): Long = bundle.getLong(key, default)
        override fun getBoolean(key: String, default: Boolean): Boolean = bundle.getBoolean(key, default)
    }

    companion object {
        internal const val META_SUFFIX = "cola.suffix"
        internal const val META_BITRATE = "cola.bitrate"
        internal const val META_SAMPLE_RATE = "cola.sampleRate"
        internal const val META_BIT_DEPTH = "cola.bitDepth"
        internal const val META_CHANNEL_COUNT = "cola.channelCount"
        internal const val META_CONTENT_TYPE = "cola.contentType"
        internal const val META_SIZE = "cola.size"
        internal const val META_STREAM_KIND = "cola.streamKind"
        internal const val META_REQUESTED_POLICY = "cola.requestedPolicy"
        internal const val META_REQUESTED_FORMAT = "cola.requestedFormat"
        internal const val META_MAX_BITRATE = "cola.maxBitRate"
        internal const val META_COVER_ART = "cola.coverArt"
        internal const val META_DURATION = "cola.duration"
        internal const val META_ALBUM_ID = "cola.albumId"
        internal const val META_ARTIST_ID = "cola.artistId"
        internal const val META_STARRED = "cola.starred"
        internal const val META_PATH = "cola.path"
        const val META_REAL_ARTIST = "cola.realArtist"

        internal fun qualityFromStreamInfo(info: StreamInfo): PlaybackQualityState =
            PlaybackQualityState(
                streamKind = info.kind,
                requestedPolicy = info.requestedPolicy,
                requestedFormat = info.requestedFormat,
                requestedMaxBitRateKbps = info.maxBitRate,
                observed = null,
            )

        internal fun packExtrasMap(song: Song, info: StreamInfo): Map<String, Any?> = mapOf(
            META_SUFFIX to song.suffix,
            META_BITRATE to (song.bitRate ?: 0),
            META_SAMPLE_RATE to (song.sampleRate ?: 0),
            META_BIT_DEPTH to (song.bitDepth ?: 0),
            META_CHANNEL_COUNT to (song.channelCount ?: 0),
            META_CONTENT_TYPE to song.contentType,
            META_SIZE to (song.size ?: 0L),
            META_STREAM_KIND to info.kind.name,
            META_REQUESTED_POLICY to info.requestedPolicy.name,
            META_REQUESTED_FORMAT to info.requestedFormat,
            META_MAX_BITRATE to (info.maxBitRate ?: 0),
            META_COVER_ART to song.coverArt,
            META_DURATION to song.duration,
            META_ALBUM_ID to song.albumId,
            META_ARTIST_ID to song.artistId,
            META_STARRED to song.starred,
            META_PATH to song.path,
            META_REAL_ARTIST to song.artist,
        )

        private fun packMediaItemExtras(song: Song, info: StreamInfo): Bundle = Bundle().apply {
            for ((k, v) in packExtrasMap(song, info)) {
                when (v) {
                    is String -> putString(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is Boolean -> putBoolean(k, v)
                }
            }
        }

        internal fun unpackSongFromExtras(
            mediaId: String,
            title: String,
            album: String?,
            artistFallback: String?,
            track: Int?,
            disc: Int?,
            extras: ExtrasReader,
        ): Song = Song(
            id = mediaId,
            title = title,
            album = album,
            albumId = extras.getString(META_ALBUM_ID),
            artist = extras.getString(META_REAL_ARTIST) ?: artistFallback,
            artistId = extras.getString(META_ARTIST_ID),
            track = track,
            disc = disc,
            duration = extras.getInt(META_DURATION, 0),
            bitRate = extras.getInt(META_BITRATE).takeIf { it > 0 },
            sampleRate = extras.getInt(META_SAMPLE_RATE).takeIf { it > 0 },
            bitDepth = extras.getInt(META_BIT_DEPTH).takeIf { it > 0 },
            channelCount = extras.getInt(META_CHANNEL_COUNT).takeIf { it > 0 },
            contentType = extras.getString(META_CONTENT_TYPE),
            suffix = extras.getString(META_SUFFIX),
            size = extras.getLong(META_SIZE).takeIf { it > 0L },
            coverArt = extras.getString(META_COVER_ART),
            starred = extras.getBoolean(META_STARRED, false),
            path = extras.getString(META_PATH),
        )

        internal fun unpackQualityFromExtras(extras: ExtrasReader): PlaybackQualityState {
            val kind = extras.getString(META_STREAM_KIND)
                ?.let { runCatching { StreamKind.valueOf(it) }.getOrNull() }
                ?: StreamKind.Unknown
            val policy = extras.getString(META_REQUESTED_POLICY)
                ?.let { runCatching { QualityPolicy.valueOf(it) }.getOrNull() }
                ?: QualityPolicy.Original
            return PlaybackQualityState(
                streamKind = kind,
                requestedPolicy = policy,
                requestedFormat = extras.getString(META_REQUESTED_FORMAT),
                requestedMaxBitRateKbps = extras.getInt(META_MAX_BITRATE).takeIf { it > 0 },
                observed = null,
            )
        }

        /**
         * Extracts the selected audio track's decoder-input [Format] from Media3 [Tracks].
         * Returns null if no audio track is currently selected.
         */
        internal fun extractObservedAudio(tracks: Tracks): ObservedAudioFormat? {
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        return extractObservedAudio(group.getTrackFormat(i))
                    }
                }
            }
            return null
        }

        internal fun extractObservedAudio(format: Format): ObservedAudioFormat? {
            val sampleMime = format.sampleMimeType?.takeIf { it.isNotBlank() }
            val containerMime = format.containerMimeType?.takeIf { it.isNotBlank() }
            val codecs = format.codecs?.takeIf { it.isNotBlank() }
            val sampleRate = format.sampleRate.takeIf { it != Format.NO_VALUE && it > 0 }
            val channels = format.channelCount.takeIf { it != Format.NO_VALUE && it > 0 }
            val bitrate = format.bitrate.takeIf { it != Format.NO_VALUE && it > 0 }
            val bitDepth = when (format.pcmEncoding) {
                C.ENCODING_PCM_8BIT -> 8
                C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
                C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
                C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
                else -> null
            }
            if (sampleMime == null && containerMime == null && sampleRate == null && bitrate == null) {
                return null
            }
            return ObservedAudioFormat(
                sampleMimeType = sampleMime,
                containerMimeType = containerMime,
                codecs = codecs,
                sampleRateHz = sampleRate,
                channelCount = channels,
                bitrateBps = bitrate,
                bitDepth = bitDepth,
            )
        }
    }
}
