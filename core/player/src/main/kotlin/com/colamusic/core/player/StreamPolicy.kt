package com.colamusic.core.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.colamusic.core.model.QualityPolicy
import com.colamusic.core.model.Song
import com.colamusic.core.model.StreamInfo
import com.colamusic.core.model.StreamKind
import com.colamusic.core.network.ActiveServerPreferences
import com.colamusic.core.network.ServerType
import com.colamusic.core.network.SessionStore
import com.colamusic.core.network.SubsonicUrls
import com.colamusic.core.network.emby.EmbySessionStore
import com.colamusic.core.network.plex.PlexSessionStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single gate between a [Song] and the Media3 player. Never bypass this when
 * setting media items — the UI quality chip and diagnostics depend on it.
 *
 * Default policy is [QualityPolicy.Original]: always request the original
 * bytes. For Subsonic that means `format=raw` with no `maxBitRate`; for
 * Plex we use the direct `Part.key` URL (the [Song.path] we mapped at
 * ingest) with the token appended. Only [QualityPolicy.MobileSmart] on
 * a metered connection requests transcoded audio by default.
 */
@Singleton
class StreamPolicy @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionStore: SessionStore,
    private val plexSession: PlexSessionStore,
    private val embySession: EmbySessionStore,
    private val activeServer: ActiveServerPreferences,
) {
    fun resolve(song: Song, policy: QualityPolicy, allowOnMobileData: Boolean = false): StreamInfo {
        val metered = isMeteredConnection()
        val kind: StreamKind
        val formatRaw: Boolean
        val maxBitRate: Int?

        when (policy) {
            QualityPolicy.Original, QualityPolicy.LosslessPreferred -> {
                formatRaw = true
                maxBitRate = null
                kind = StreamKind.Original
            }
            QualityPolicy.MobileSmart -> {
                if (metered && !allowOnMobileData) {
                    formatRaw = false
                    maxBitRate = 320
                    kind = StreamKind.Transcoded
                } else {
                    formatRaw = true
                    maxBitRate = null
                    kind = StreamKind.Original
                }
            }
        }

        val server = activeServer.valueNow()
        val effectiveFormatRaw = if (server == ServerType.Subsonic) formatRaw else true
        val effectiveMaxBitRate = if (server == ServerType.Subsonic) maxBitRate else null
        val effectiveKind = if (effectiveFormatRaw) StreamKind.Original else StreamKind.Transcoded

        val url = when (server) {
            ServerType.Plex -> plexStreamUrl(song) ?: ""
            ServerType.Emby, ServerType.Jellyfin -> embyStreamUrl(song) ?: ""
            ServerType.Subsonic -> {
                val cfg = sessionStore.current.value
                    ?: return StreamInfo("", StreamKind.Unknown, null, null, null)
                SubsonicUrls.streamUrl(cfg, song.id, formatRaw = effectiveFormatRaw, maxBitRate = effectiveMaxBitRate)
            }
        }

        return StreamInfo(
            url = url,
            kind = effectiveKind,
            requestedFormat = if (effectiveFormatRaw) "raw" else "mp3",
            maxBitRate = effectiveMaxBitRate,
            contentType = song.contentType,
        )
    }

    /** Resolves an authenticated direct download URL for the currently active backend. */
    fun downloadUrl(songId: String, path: String? = null): String? {
        return when (activeServer.valueNow()) {
            ServerType.Subsonic -> {
                val cfg = sessionStore.current.value ?: return null
                SubsonicUrls.downloadUrl(cfg, songId)
            }
            ServerType.Emby, ServerType.Jellyfin -> {
                val cfg = embySession.current.value ?: return null
                val base = cfg.baseUrl.trimEnd('/')
                "$base/Audio/$songId/stream?static=true&DeviceId=${cfg.deviceId}&api_key=${cfg.accessToken}"
            }
            ServerType.Plex -> {
                val plex = plexSession.current.value ?: return null
                val p = path?.takeIf { it.isNotBlank() } ?: return null
                "${plex.baseUrl.trimEnd('/')}$p?X-Plex-Token=${plex.token}"
            }
        }
    }

    fun coverArtUrl(coverArtId: String?, size: Int = 640): String? {
        if (coverArtId == null) return null
        return when (activeServer.valueNow()) {
            ServerType.Plex -> plexCoverUrl(coverArtId, size)
            ServerType.Emby, ServerType.Jellyfin -> embyCoverUrl(coverArtId, size)
            ServerType.Subsonic -> {
                val cfg = sessionStore.current.value ?: return null
                SubsonicUrls.coverArtUrl(cfg, coverArtId, size)
            }
        }
    }

    // ---- Plex helpers ----

    private fun plexStreamUrl(song: Song): String? {
        val plex = plexSession.current.value ?: return null
        // song.path was mapped from PlexPart.key, e.g. "/library/parts/123/1234567890/file.flac".
        val path = song.path ?: return null
        val base = plex.baseUrl.trimEnd('/')
        return "$base$path?X-Plex-Token=${plex.token}"
    }

    // ---- Emby helpers ----

    private fun embyStreamUrl(song: Song): String? {
        val cfg = embySession.current.value ?: return null
        val base = cfg.baseUrl.trimEnd('/')
        return "$base/Audio/${song.id}/stream" +
            "?static=true" +
            "&DeviceId=${cfg.deviceId}" +
            "&api_key=${cfg.accessToken}"
    }

    private fun embyCoverUrl(itemId: String, size: Int): String? {
        val cfg = embySession.current.value ?: return null
        val base = cfg.baseUrl.trimEnd('/')
        return "$base/Items/$itemId/Images/Primary" +
            "?maxWidth=$size&maxHeight=$size&quality=90" +
            "&api_key=${cfg.accessToken}"
    }

    private fun plexCoverUrl(thumbPath: String, size: Int): String? {
        val plex = plexSession.current.value ?: return null
        val base = plex.baseUrl.trimEnd('/')
        val inner = if (thumbPath.startsWith("http")) thumbPath else "$base$thumbPath"
        val encoded = java.net.URLEncoder.encode(inner, "UTF-8")
        return "$base/photo/:/transcode?width=$size&height=$size&url=$encoded&X-Plex-Token=${plex.token}"
    }

    private fun isMeteredConnection(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val net = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(net) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
