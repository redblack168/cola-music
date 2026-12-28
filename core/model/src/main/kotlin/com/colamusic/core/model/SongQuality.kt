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
    /** Formats lacking bundled decoders in stock Android Media3 ExoPlayer (no FFmpeg/DSD extension). */
    private val UNSUPPORTED_NATIVE_SUFFIXES = setOf("dsf", "dff", "dsd", "ape", "alac", "aif", "aiff")
    private val PUNCT_WS_REGEX = Regex("[\\p{Punct}\\s·•—–-]+")
    private val VERSION_LIVE_REGEX = Regex("""(\blive\b|现场|現場|演唱会|演唱會)""")
    private val VERSION_INSTRUMENTAL_REGEX = Regex("""(\binstrumental\b|\bkaraoke\b|伴奏|纯音乐|純音樂|卡拉ok)""")
    private val VERSION_ACOUSTIC_REGEX = Regex("""(\bacoustic\b|\bunplugged\b|不插电|不插電|木吉他)""")
    private val VERSION_DEMO_REGEX = Regex("""(\bdemo\b|小样|小樣)""")
    private val VERSION_REMIX_REGEX = Regex("""(\bremix\b|混音)""")

    fun isNativelyCompatible(song: Song): Boolean {
        val ext = song.suffix?.lowercase(Locale.ROOT)
        if (ext != null && ext in UNSUPPORTED_NATIVE_SUFFIXES) return false
        val ct = song.contentType?.lowercase(Locale.ROOT)
        if (ct != null && (ct.contains("dsd") || ct.contains("alac") || ct.contains("ape") || ct.contains("aiff"))) {
            return false
        }
        return true
    }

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

    /**
     * Ranks tracks for playback selection. Playable lossless formats (FLAC/WAV) keep full
     * top priority and are preferred over unsupported native formats (DSF/DFF/APE/ALAC/AIFF)
     * when duplicates exist, without downranking FLAC below lossy codecs.
     */
    fun score(song: Song): Long {
        val tier = tierOf(song)
        val compatible = isNativelyCompatible(song)
        val ext = song.suffix?.lowercase(Locale.ROOT).orEmpty()
        val formatBonus = when (ext) {
            "flac" -> 600_000L
            "wav" -> 500_000L
            "dsf" -> 450_000L
            "dff" -> 420_000L
            "alac" -> 400_000L
            "aiff", "aif" -> 380_000L
            "ape" -> 300_000L
            "opus" -> 220_000L
            "m4a", "aac" -> 200_000L
            "ogg" -> 180_000L
            "mp3" -> 150_000L
            else -> 0L
        }
        // Compatible lossless (FLAC/WAV) always outranks unsupported lossless/DSD formats,
        // while unsupported lossless still ranks above lossy codecs when no compatible lossless exists.
        val effectiveTierRank = when {
            tier.rank >= AudioQualityTier.LOSSLESS.rank && compatible -> when (tier) {
                AudioQualityTier.HI_RES -> 600
                AudioQualityTier.LOSSLESS -> 500
                else -> 500
            }
            tier.rank >= AudioQualityTier.LOSSLESS.rank -> when (tier) {
                AudioQualityTier.DSD -> 420
                AudioQualityTier.HI_RES -> 380
                else -> 340
            }
            else -> tier.rank
        }
        val depthScore = (song.bitDepth ?: if (tier.rank >= AudioQualityTier.LOSSLESS.rank) 16 else 0)
            .coerceIn(0, 64) * 50_000L
        val rateScore = (song.sampleRate ?: 0).coerceIn(0, 3_000_000) / 10L
        val bitRateScore = (song.bitRate ?: 0).coerceIn(0, 20_000) * 10L
        val sizeTieBreaker = (song.size ?: 0L).coerceIn(0L, 500_000_000L) / 1_000_000L

        return effectiveTierRank * 10_000_000L + formatBonus + depthScore + rateScore + bitRateScore + sizeTieBreaker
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
     * picking the highest-quality compatible file as [RankedSongGroup.best].
     *
     * Distinct performance versions (studio, live, instrumental, acoustic, demo, remix) are
     * preserved as separate groups even if [normalizePart] strips noise words.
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

    internal fun versionQualifier(rawTitle: String): String {
        val lowered = java.text.Normalizer.normalize(rawTitle, java.text.Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
        val tags = ArrayList<String>(4)
        if (VERSION_LIVE_REGEX.containsMatchIn(lowered)) tags += "live"
        if (VERSION_INSTRUMENTAL_REGEX.containsMatchIn(lowered)) tags += "inst"
        if (VERSION_ACOUSTIC_REGEX.containsMatchIn(lowered)) tags += "acoustic"
        if (VERSION_DEMO_REGEX.containsMatchIn(lowered)) tags += "demo"
        if (VERSION_REMIX_REGEX.containsMatchIn(lowered)) tags += "remix"
        return if (tags.isEmpty()) "studio" else tags.joinToString("+")
    }

    private fun dedupKey(song: Song, normalizePart: (String) -> String): String {
        val version = versionQualifier(song.title)
        val normTitle = normalizeKeyPart(normalizePart(song.title))
        val normArtist = normalizeKeyPart(normalizePart(song.artist.orEmpty()))
        // If artist is missing, include a 5-second duration bucket so distinct songs with
        // the same title aren't collapsed together accidentally.
        return if (normArtist.isNotEmpty()) {
            "$normTitle|$normArtist|$version"
        } else {
            "$normTitle|d${song.duration / 5}|$version"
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
