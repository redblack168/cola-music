package com.colamusic.core.lyrics

import android.content.Context
import com.colamusic.core.common.Logx
import com.colamusic.core.database.dao.LyricCacheDao
import com.colamusic.core.database.entity.LyricCacheEntity
import com.colamusic.core.model.Lyrics
import com.colamusic.core.model.LyricsSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LyricsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val resolver: LyricsResolver,
    private val dao: LyricCacheDao,
) {
    private val _current = MutableStateFlow<Lyrics?>(null)
    val current: StateFlow<Lyrics?> = _current.asStateFlow()

    private val dir: File by lazy { File(context.filesDir, "lyrics").apply { mkdirs() } }

    @Volatile private var activeSongId: String? = null

    fun setActiveSong(songId: String?) {
        activeSongId = songId
        if (_current.value?.songId != songId) _current.value = null
    }

    private fun publishIfStillActive(lyrics: Lyrics?, requestedSongId: String) {
        val active = activeSongId ?: requestedSongId
        if (requestedSongId != active) {
            Logx.d("lyr", "drop stale result for $requestedSongId (active=$active)")
            return
        }
        _current.value = lyrics
    }

    suspend fun loadFor(request: LyricsRequest, forceRefresh: Boolean = false): Lyrics? {
        val now = System.currentTimeMillis()

        if (!forceRefresh) {
            dao.find(request.songId)?.let { cached ->
                if (cached.expiresAtMs > now) {
                    if (cached.bodyPath == null) {
                        // Negative cache hit (instrumental / previously unmatched within MISS_TTL_MS)
                        publishIfStillActive(null, request.songId)
                        return null
                    }
                    val parsed = readCached(cached)
                    if (parsed != null) {
                        publishIfStillActive(parsed, request.songId)
                        return parsed
                    }
                }
            }
        }

        val fresh = resolver.resolve(request)
        if (fresh != null) {
            persist(fresh)
            publishIfStillActive(fresh, request.songId)
        } else {
            dao.upsert(
                LyricCacheEntity(
                    songId = request.songId,
                    source = LyricsSource.None.name,
                    isSynced = false,
                    confidence = 0f,
                    fetchedAtMs = now,
                    expiresAtMs = now + MISS_TTL_MS,
                    bodyPath = null,
                    note = "no match above threshold",
                )
            )
            publishIfStillActive(null, request.songId)
        }
        return fresh
    }

    suspend fun rematch(request: LyricsRequest): Lyrics? {
        dao.delete(request.songId)
        return loadFor(request, forceRefresh = true)
    }

    suspend fun candidatesFor(request: LyricsRequest): List<LyricsCandidateView> =
        resolver.allCandidates(request).map { (c, score) ->
            LyricsCandidateView(
                source = c.source,
                title = c.title.orEmpty(),
                artist = c.artist.orEmpty(),
                album = c.album,
                durationSec = c.durationSec,
                isSynced = c.isSynced,
                lineCount = c.lines.size,
                score = score,
                preview = c.lines.take(3).joinToString("\n") { it.text }.take(200),
                raw = c.raw,
                lines = c.lines,
            )
        }

    suspend fun useCandidate(songId: String, view: LyricsCandidateView) {
        val lyrics = Lyrics(
            songId = songId,
            source = view.source,
            isSynced = view.isSynced,
            lines = view.lines,
            confidence = 1f,
            fetchedAtMs = System.currentTimeMillis(),
            raw = view.raw,
        )
        dao.delete(songId)
        persist(lyrics)
        _current.value = lyrics
    }

    fun clearCurrent() { _current.value = null }

    private suspend fun readCached(entity: LyricCacheEntity): Lyrics? = withContext(Dispatchers.IO) {
        val path = entity.bodyPath ?: return@withContext null
        val file = safeFile(path) ?: return@withContext null
        if (!file.exists()) return@withContext null
        val raw = runCatching { file.readText() }.getOrNull() ?: return@withContext null
        val parsed = LrcParser.parse(raw)
        val source = runCatching { LyricsSource.valueOf(entity.source) }.getOrDefault(LyricsSource.None)
        Lyrics(
            songId = entity.songId,
            source = source,
            isSynced = entity.isSynced && parsed.synced,
            lines = parsed.lines,
            confidence = entity.confidence,
            fetchedAtMs = entity.fetchedAtMs,
            raw = raw,
        )
    }

    private suspend fun persist(lyrics: Lyrics) {
        val fileName = "${safeFileStem(lyrics.songId)}.lrc"
        val body = lyrics.raw ?: lyrics.lines.joinToString("\n") {
            val t = it.timeMs
            if (t != null) "[${fmt(t)}]${it.text}" else it.text
        }
        val written = withContext(Dispatchers.IO) {
            val file = safeFile(fileName) ?: return@withContext false
            runCatching {
                file.writeText(body)
                true
            }.onFailure {
                Logx.w("lyr/cache", "write failed: ${it.message}")
            }.getOrDefault(false)
        }

        val now = System.currentTimeMillis()
        runCatching {
            dao.upsert(
                LyricCacheEntity(
                    songId = lyrics.songId,
                    source = lyrics.source.name,
                    isSynced = lyrics.isSynced,
                    confidence = lyrics.confidence,
                    fetchedAtMs = now,
                    expiresAtMs = now + HIT_TTL_MS,
                    bodyPath = if (written) fileName else null,
                    note = null,
                )
            )
        }
    }

    private fun safeFile(name: String): File? {
        val f = File(dir, name)
        val rootPath = dir.canonicalPath
        val filePath = runCatching { f.canonicalPath }.getOrNull() ?: return null
        return if (filePath.startsWith(rootPath + File.separator)) f else null
    }

    internal companion object {
        const val HIT_TTL_MS = 30L * 24 * 60 * 60 * 1_000
        const val MISS_TTL_MS = 6L * 60 * 60 * 1_000
        private val SAFE_STEM = Regex("^[A-Za-z0-9_-]{1,80}$")

        internal fun fmt(ms: Long): String {
            val m = ms / 60_000
            val s = (ms % 60_000) / 1_000.0
            return String.format(Locale.ROOT, "%02d:%05.2f", m, s)
        }

        internal fun safeFileStem(songId: String): String {
            if (SAFE_STEM.matches(songId)) return songId
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(songId.toByteArray(Charsets.UTF_8))
            return "h_" + digest.joinToString("") { "%02x".format(it) }
        }
    }
}
