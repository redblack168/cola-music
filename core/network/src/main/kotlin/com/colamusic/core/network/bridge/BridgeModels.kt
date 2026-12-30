package com.colamusic.core.network.bridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BridgeSiteStatus(
    val id: String,
    val name: String,
    val enabled: Boolean = false,
    val ok: Boolean = false,
    val message: String = "",
    val mode: String? = null,
    @SerialName("phone_only") val phoneOnly: Boolean = false,
    @SerialName("fl_tokens") val flTokens: Int? = null,
    @SerialName("recent_only") val recentOnly: Boolean? = null,
) {
    /**
     * True when this site is reported as phone-browser-only backup (explicit `phone_only`/`mode`,
     * or `id == "dic"` with `enabled == false`). When DIC is enabled on the NAS (`enabled == true`
     * without an explicit phone-only flag), normal `enabled`/`ok`/`message` semantics apply.
     */
    val isPhoneOnly: Boolean
        get() = phoneOnly ||
            mode.equals("phone_only", ignoreCase = true) ||
            mode.equals("phone-only", ignoreCase = true) ||
            mode.equals("browser_only", ignoreCase = true) ||
            mode.equals("manual", ignoreCase = true) ||
            (id.equals("dic", ignoreCase = true) && !enabled)
}

@Serializable
data class BridgeStatusResponse(
    val ok: Boolean = false,
    val version: String = "",
    @SerialName("qbittorrent_ok") val qbittorrentOk: Boolean = false,
    @SerialName("qbittorrent_version") val qbittorrentVersion: String? = null,
    @SerialName("qbittorrent_default_save_path") val qbittorrentDefaultSavePath: String? = null,
    @SerialName("music_destination") val musicDestination: String? = null,
    @SerialName("navidrome_ok") val navidromeOk: Boolean = false,
    @SerialName("manual_import") val manualImport: Boolean = false,
    @SerialName("selected_download") val selectedDownload: Boolean = false,
    val sites: List<BridgeSiteStatus> = emptyList(),
) {
    val resolvedMusicDestination: String?
        get() = musicDestination?.takeIf { it.isNotBlank() }
            ?: qbittorrentDefaultSavePath?.takeIf { it.isNotBlank() }
}

@Serializable
data class PtTorrentCandidate(
    @SerialName("site_id") val siteId: String,
    @SerialName("site_name") val siteName: String,
    @SerialName("torrent_id") val torrentId: String,
    val title: String,
    val subtitle: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val format: String = "AUDIO",
    val encoding: String = "",
    val media: String? = null,
    @SerialName("quality_badge") val qualityBadge: String = "音频",
    @SerialName("quality_tier") val qualityTier: String = "standard",
    @SerialName("is_split_tracks") val isSplitTracks: Boolean? = null,
    @SerialName("quality_score") val qualityScore: Int = 0,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    val seeders: Int = 0,
    val leechers: Int = 0,
    @SerialName("is_freeleech") val isFreeleech: Boolean = false,
    @SerialName("will_use_coupon") val willUseCoupon: Boolean = false,
    @SerialName("coupon_note") val couponNote: String? = null,
    @SerialName("download_hint") val downloadHint: String? = null,
    @SerialName("details_url") val detailsUrl: String? = null,
    @SerialName("is_recommended") val isRecommended: Boolean = false,
    @SerialName("selection_id") val selectionId: String? = null,
) {
    val uniqueKey: String get() = "$siteId:$torrentId"

    /** Stable identity for a release across backend restarts when ephemeral `selection_id` tokens expire. */
    val stableReleaseKey: String
        get() {
            val site = siteId.trim().lowercase()
            val tid = torrentId.trim()
            if (tid.isNotEmpty()) return "$site:$tid"
            return "$site:${title.trim().lowercase()}:${qualityBadge.trim().lowercase()}:$sizeBytes"
        }
}

@Serializable
data class PtSearchResponse(
    val query: String = "",
    @SerialName("resolved_albums") val resolvedAlbums: List<String> = emptyList(),
    val recommended: PtTorrentCandidate? = null,
    val results: List<PtTorrentCandidate> = emptyList(),
    @SerialName("site_results") val siteResults: Map<String, List<PtTorrentCandidate>> = emptyMap(),
    @SerialName("site_errors") val siteErrors: Map<String, String> = emptyMap(),
) {
    /**
     * Per-provider candidate lists keyed by normalized lowercase site ID (e.g. `mteam`, `dic`, `1ptba`, `52pt`, `lunacd`).
     * Falls back to grouping [results] by normalized `siteId` for older servers that do not send `site_results`.
     * Ignores blank/control-only keys and merges duplicate normalized keys safely.
     */
    fun resolvedSiteResults(): Map<String, List<PtTorrentCandidate>> {
        if (siteResults.isNotEmpty()) {
            val normalized = LinkedHashMap<String, List<PtTorrentCandidate>>(siteResults.size)
            for ((rawKey, list) in siteResults) {
                val key = rawKey.trim().lowercase().filter { !it.isISOControl() }
                if (key.isEmpty()) continue
                val existing = normalized[key]
                normalized[key] = if (existing == null) list else (existing + list).distinctBy { it.stableReleaseKey }
            }
            return normalized
        }
        val grouped = LinkedHashMap<String, MutableList<PtTorrentCandidate>>()
        for (c in results) {
            val key = c.siteId.trim().lowercase().filter { !it.isISOControl() }
            if (key.isEmpty()) continue
            grouped.getOrPut(key) { mutableListOf() }.add(c)
        }
        return grouped
    }

    /** Matches `site_errors` by either provider ID (e.g. `lunacd`) or display name (e.g. `LunaCD`). */
    fun siteErrorFor(siteId: String, displayName: String? = null): String? {
        val normId = siteId.trim()
        val normDisplay = displayName?.trim()
        for ((rawKey, rawVal) in siteErrors) {
            val k = rawKey.trim()
            val v = rawVal.trim()
            if (k.isEmpty() || v.isEmpty()) continue
            if (k.equals(normId, ignoreCase = true)) return v
            if (!normDisplay.isNullOrEmpty() && k.equals(normDisplay, ignoreCase = true)) return v
        }
        return null
    }
}

@Serializable
data class ColaTrackRef(
    val id: String,
    val title: String = "",
    val artist: String? = null,
)

@Serializable
data class ColaJob(
    val id: String,
    val state: String = "queued",
    val name: String = "",
    val progress: Float = 0f,
    val detail: String? = null,
    val tracks: List<ColaTrackRef> = emptyList(),
) {
    private val normalizedState: String
        get() = state.trim().lowercase()

    val isIndexing: Boolean
        get() = normalizedState == "indexing"

    val isActive: Boolean
        get() = normalizedState == "queued" || normalizedState == "downloading" || isIndexing

    val isReady: Boolean
        get() = normalizedState == "ready" ||
            normalizedState == "completed" ||
            normalizedState == "done" ||
            normalizedState == "finished" ||
            normalizedState == "seeding" ||
            normalizedState == "imported" ||
            normalizedState == "success" ||
            normalizedState == "succeeded"

    val isError: Boolean
        get() = normalizedState == "error" || normalizedState == "failed"
}

@Serializable
internal data class ColaSelectRequest(
    @SerialName("selection_id") val selectionId: String,
)

@Serializable
internal data class ColaSelectCouponRequest(
    @SerialName("selection_id") val selectionId: String,
    @SerialName("use_coupon") val useCoupon: Boolean,
)

@Serializable
data class PtDownloadRequest(
    @SerialName("site_id") val siteId: String,
    @SerialName("torrent_id") val torrentId: String,
    val title: String,
    val query: String = "",
    val artist: String? = null,
    val album: String? = null,
    @SerialName("use_coupon") val useCoupon: Boolean = true,
    @SerialName("download_hint") val downloadHint: String? = null,
)

@Serializable
data class PtDownloadJob(
    @SerialName("job_id") val jobId: String,
    @SerialName("site_id") val siteId: String,
    @SerialName("site_name") val siteName: String,
    @SerialName("torrent_id") val torrentId: String,
    @SerialName("torrent_hash") val torrentHash: String? = null,
    val title: String,
    val query: String = "",
    val artist: String? = null,
    val album: String? = null,
    @SerialName("used_coupon") val usedCoupon: Boolean = false,
    @SerialName("coupon_note") val couponNote: String? = null,
    val status: String = "queued",
    val progress: Float = 0f,
    @SerialName("download_speed_bps") val downloadSpeedBps: Long = 0L,
    @SerialName("eta_seconds") val etaSeconds: Int = -1,
    @SerialName("save_path") val savePath: String? = null,
    @SerialName("navidrome_song_id") val navidromeSongId: String? = null,
    @SerialName("navidrome_album_id") val navidromeAlbumId: String? = null,
    @SerialName("navidrome_match_title") val navidromeMatchTitle: String? = null,
    val error: String? = null,
    @SerialName("created_at") val createdAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
) {
    val isActive: Boolean
        get() = status == "queued" || status == "downloading" || status == "importing" || status == "scanning"

    val isPlayable: Boolean
        get() = status == "ready" || status == "completed"
}

@Serializable
internal data class BridgeErrorBody(
    val detail: String? = null,
)
