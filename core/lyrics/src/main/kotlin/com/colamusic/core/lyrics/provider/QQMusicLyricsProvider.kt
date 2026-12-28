package com.colamusic.core.lyrics.provider

import android.util.Base64
import com.colamusic.core.common.Logx
import com.colamusic.core.lyrics.LrcParser
import com.colamusic.core.lyrics.LyricsCandidate
import com.colamusic.core.lyrics.LyricsProvider
import com.colamusic.core.lyrics.LyricsRequest
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.model.LyricsSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class QQMusicLyricsProvider @Inject constructor(
    @Named("plain") private val client: OkHttpClient,
    private val json: Json,
    private val normalizer: TextNormalizer,
) : LyricsProvider {
    override val source: LyricsSource = LyricsSource.QQMusic
    override val safeDefault: Boolean = false

    private val breaker = CircuitBreaker()

    override suspend fun lookup(request: LyricsRequest): List<LyricsCandidate> {
        if (request.title.isBlank() || !breaker.allow()) return emptyList()
        return runCatching { doLookup(request) }
            .onFailure { breaker.fail(); Logx.d("lyr/qq", "lookup failed: ${it.message}") }
            .onSuccess { breaker.success() }
            .getOrDefault(emptyList())
    }

    private fun doLookup(request: LyricsRequest): List<LyricsCandidate> {
        val title = normalizer.searchableTitle(request.title).ifBlank { request.title }
        val artist = normalizer.searchableArtist(request.artist).ifBlank { request.artist.orEmpty() }
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")

        val searchUrl = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("ct", "24")
            .addQueryParameter("qqmusic_ver", "1298")
            .addQueryParameter("format", "json")
            .addQueryParameter("t", "0")
            .addQueryParameter("p", "1")
            .addQueryParameter("n", "5")
            .addQueryParameter("w", query)
            .build().toString()

        val searchBody = fetch(searchUrl) ?: return emptyList()
        val search = runCatching { json.decodeFromString(SearchEnvelope.serializer(), searchBody) }
            .getOrElse { Logx.d("lyr/qq", "search parse failed: $it"); return emptyList() }
        val songs = search.data?.song?.list.orEmpty()
        if (songs.isEmpty()) return emptyList()

        val out = ArrayList<LyricsCandidate>(songs.size.coerceAtMost(3))
        for (s in songs.take(3)) {
            val mid = s.songmid ?: continue
            val lyricUrl = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg".toHttpUrl().newBuilder()
                .addQueryParameter("songmid", mid)
                .addQueryParameter("format", "json")
                .build().toString()
            val body = runCatching { fetchWithReferer(lyricUrl) }.getOrNull() ?: continue
            val lyric = runCatching { json.decodeFromString(LyricEnvelope.serializer(), body) }
                .getOrNull() ?: continue
            val b64 = lyric.lyric?.takeIf { it.isNotBlank() } ?: continue
            val lrc = runCatching {
                String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull() ?: continue
            if (lrc.isBlank()) continue
            val parsed = LrcParser.parse(lrc)
            out.add(
                LyricsCandidate(
                    source = LyricsSource.QQMusic,
                    title = s.songname ?: request.title,
                    artist = s.singer?.joinToString(" & ") { it.name.orEmpty() },
                    album = s.albumname ?: request.album,
                    durationSec = s.interval ?: request.durationSec,
                    isSynced = parsed.synced,
                    lines = parsed.lines,
                    raw = lrc,
                    providerScore = 0.85f,
                )
            )
        }
        return out
    }

    private fun fetch(url: String): String? {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (compatible; cola-music/0.5.0)")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("QQ HTTP ${resp.code}")
            return resp.body?.string()
        }
    }

    private fun fetchWithReferer(url: String): String? {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (compatible; cola-music/0.5.0)")
            .header("Referer", "https://y.qq.com/")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("QQ lyric HTTP ${resp.code}")
            return resp.body?.string()
        }
    }

    @Serializable data class SearchEnvelope(val data: SearchData? = null, val code: Int = 0)
    @Serializable data class SearchData(val song: SongSection? = null)
    @Serializable data class SongSection(val list: List<QQSong> = emptyList())
    @Serializable data class QQSong(
        val songmid: String? = null,
        val songname: String? = null,
        val albumname: String? = null,
        val interval: Int? = null,
        val singer: List<QQSinger>? = null,
    )
    @Serializable data class QQSinger(val id: Long? = null, val name: String? = null)
    @Serializable data class LyricEnvelope(
        val code: Int = 0,
        val lyric: String? = null,
        val trans: String? = null,
    )

    private class CircuitBreaker(
        private val failThreshold: Int = 3,
        private val coolDownMs: Long = 60_000L,
    ) {
        private val failures = AtomicInteger(0)
        private val openUntil = AtomicLong(0L)
        fun allow(): Boolean = System.currentTimeMillis() >= openUntil.get()
        fun success() { failures.set(0) }
        fun fail() {
            if (failures.incrementAndGet() >= failThreshold) {
                openUntil.set(System.currentTimeMillis() + coolDownMs)
                failures.set(0)
            }
        }
    }
}
