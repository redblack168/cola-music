package com.colamusic.core.model

import java.util.Locale

/**
 * Coarse audio quality tiers used to rank duplicate tracks in the user's library
 * and decide whether a higher-quality release should be fetched from PT sites.
 */
enum class AudioQualityTier(val rank: Int, val shortLabel: String) {
    DSD(500, "DSD"),
    HI_RES(400, "Hi-Res"),
    LOSSLESS(300, "无损"),
    HIGH_LOSSY(200, "HQ"),
    STANDARD(100, "标准"),
}

data class RankedSongGroup(
    val best: Song,
    val alternates: List<Song>,
    val tier: AudioQualityTier,
    val badge: String,
    val score: Long,
) {
    val totalVersions: Int get() = 1 + alternates.size
    val isLosslessOrBetter: Boolean get() = tier.rank >= AudioQualityTier.LOSSLESS.rank
}

/**
 * Deterministic audio quality scorer and duplicate-track grouper.
 *
 * When a user's Navidrome/Emby/Plex library contains multiple copies of the same
 * track (e.g., an MP3 320k alongside a 24-bit/96kHz FLAC), [groupAndRank] surfaces
 * the highest-fidelity version first while keeping alternates accessible.
 */
object SongQualityRanker {

    private val DSD_SUFFIXES = setOf("dsf", "dff", "dsd")
    private val PUNCT_WS_REGEX = Regex("[\\p{Punct}\\s·•—–-]+")

    fun tierOf(song: Song): AudioQualityTier {
        val ext = song.suffix?.lowercase(Locale.ROOT)
        if (ext in DSD_SUFFIXES) return AudioQualityTier.DSD

        val lossless = song.isLossless ||
            song.contentType?.lowercase(Locale.ROOT)?.let { ct ->
                ct.contains("flac") || ct.contains("alac") || ct.contains("wav") || ct.contains("aiff")
            } == true

        if (lossless) {
            val depth = song.bitDepth ?: 0
            val rate = song.sampleRate ?: 0
            return if (depth >= 24 || rate > 48_000) AudioQualityTier.HI_RES else AudioQualityTier.LOSSLESS
        }

        val br = song.bitRate ?: 0
        val efficientLossy = ext in setOf("opus", "aac", "m4a", "ogg")
        return if (br >= 256 || (efficientLossy && br >= 192)) {
            AudioQualityTier.HIGH_LOSSY
        } else {
            AudioQualityTier.STANDARD
        }
    }

    fun score(song: Song): Long {
        val tier = tierOf(song)
        val ext = song.suffix?.lowercase(Locale.ROOT).orEmpty()
        val formatBonus = when (ext) {
            "dsf" -> 600_000L
            "dff" -> 500_000L
            "flac" -> 500_000L
            "alac" -> 450_000L
            "wav" -> 400_000L
            "aiff", "aif" -> 380_000L
            "ape" -> 300_000L
            "opus" -> 220_000L
            "m4a", "aac" -> 200_000L
            "ogg" -> 180_000L
            "mp3" -> 150_000L
            else -> 0L
        }
        val depthScore = (song.bitDepth ?: if (tier.rank >= AudioQualityTier.LOSSLESS.rank) 16 else 0)
            .coerceIn(0, 64) * 50_000L
        val rateScore = (song.sampleRate ?: 0).coerceIn(0, 3_000_000) / 10L
        val bitRateScore = (song.bitRate ?: 0).coerceIn(0, 20_000) * 10L
        val sizeTieBreaker = (song.size ?: 0L).coerceIn(0L, 500_000_000L) / 1_000_000L

        return tier.rank * 10_000_000L + formatBonus + depthScore + rateScore + bitRateScore + sizeTieBreaker
    }

    fun badge(song: Song): String {
        val tier = tierOf(song)
        val ext = song.suffix?.uppercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        val depth = song.bitDepth?.takeIf { it > 0 }
        val khz = song.sampleRate?.takeIf { it > 0 }?.let { formatKhz(it) }

        return when (tier) {
            AudioQualityTier.DSD -> ext ?: "DSD"
            AudioQualityTier.HI_RES -> when {
                depth != null && khz != null -> "Hi-Res $depth/$khz"
                khz != null -> "Hi-Res $khz"
                ext != null -> "Hi-Res $ext"
                else -> "Hi-Res"
            }
            AudioQualityTier.LOSSLESS -> when {
                depth != null && khz != null && ext != null -> "$ext $depth/$khz"
                ext != null -> ext
                else -> "无损"
            }
            AudioQualityTier.HIGH_LOSSY, AudioQualityTier.STANDARD -> when {
                ext != null && (song.bitRate ?: 0) > 0 -> "$ext ${song.bitRate}k"
                (song.bitRate ?: 0) > 0 -> "${song.bitRate}k"
                ext != null -> ext
                else -> tier.shortLabel
            }
        }
    }

    fun bestOverall(songs: List<Song>): Song? = songs.maxByOrNull { score(it) }

    /**
     * Groups duplicate versions of the same track while preserving first-seen relevance order,
     * picking the highest-quality file as [RankedSongGroup.best].
     *
     * Callers may supply [normalizePart] (e.g. OpenCC Traditional→Simplified + NFKC) so
     * duplicate copies across multiple Navidrome music folders collapse cleanly even when
     * tags differ in Chinese script or punctuation.
     */
    fun groupAndRank(
        songs: List<Song>,
        normalizePart: (String) -> String = ::normalizeKeyPart,
    ): List<RankedSongGroup> {
        if (songs.isEmpty()) return emptyList()

        val buckets = LinkedHashMap<String, MutableList<Song>>()
        for (song in songs) {
            val key = dedupKey(song, normalizePart)
            buckets.getOrPut(key) { mutableListOf() }.add(song)
        }

        return buckets.values.map { group ->
            val sorted = group.sortedByDescending { score(it) }
            val best = sorted.first()
            RankedSongGroup(
                best = best,
                alternates = sorted.drop(1),
                tier = tierOf(best),
                badge = badge(best),
                score = score(best),
            )
        }
    }

    private fun dedupKey(song: Song, normalizePart: (String) -> String): String {
        val normTitle = normalizeKeyPart(normalizePart(song.title))
        val normArtist = normalizeKeyPart(normalizePart(song.artist.orEmpty()))
        // If artist is missing, include a 5-second duration bucket so distinct songs with
        // the same title aren't collapsed together accidentally.
        return if (normArtist.isNotEmpty()) {
            "$normTitle|$normArtist"
        } else {
            "$normTitle|d${song.duration / 5}"
        }
    }

    private fun normalizeKeyPart(raw: String): String {
        val nfkc = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
        return nfkc.trim().lowercase(Locale.ROOT).replace(PUNCT_WS_REGEX, "")
    }

    private fun formatKhz(sampleRateHz: Int): String {
        val khz = sampleRateHz / 1000.0
        return if (sampleRateHz % 1000 == 0) {
            "${sampleRateHz / 1000}k"
        } else {
            String.format(Locale.ROOT, "%.1fk", khz)
        }
    }
}
