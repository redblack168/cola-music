package com.colamusic.core.model

data class StreamInfo(
    val url: String,
    val kind: StreamKind,
    val requestedFormat: String?,   // "raw" for original/lossless-preferred; null when server chooses transcode codec
    val maxBitRate: Int?,
    val contentType: String?,
    val requestedPolicy: QualityPolicy = QualityPolicy.Original,
)

enum class StreamKind(val badge: String) {
    Original("原始"),
    Transcoded("转码"),
    Downloaded("离线"),
    Unknown("?"),
}

enum class QualityPolicy {
    Original,           // always request format=raw, no maxBitRate
    LosslessPreferred,  // request format=raw; warn when actual Media3 input is lossy
    MobileSmart,        // wifi → raw; mobile → 320kbps server transcode unless override
}

/**
 * Audio format reported by Media3 for the selected audio track (decoder input),
 * kept distinct from static library tags and requested stream parameters.
 * Does not claim OS AudioFlinger / USB-DAC bit-perfect output.
 */
data class ObservedAudioFormat(
    val sampleMimeType: String? = null,
    val containerMimeType: String? = null,
    val codecs: String? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val bitrateBps: Int? = null,
    val bitDepth: Int? = null,
) {

    val formatLabel: String?
        get() {
            val mime = (sampleMimeType ?: containerMimeType)?.lowercase() ?: return null
            return when {
                mime.contains("flac") -> "FLAC"
                mime.contains("alac") -> "ALAC"
                mime.contains("raw") || mime.contains("pcm") || mime.contains("wav") -> "PCM/WAV"
                mime.contains("opus") -> "OPUS"
                mime.contains("vorbis") -> "OGG"
                mime.contains("mp4a") || mime.contains("aac") -> "AAC"
                mime.contains("mpeg") || mime.contains("mp3") -> "MP3"
                else -> mime.substringAfter('/').uppercase()
            }
        }

    /**
     * True only when observed MIME proves a lossless source codec/container (FLAC/ALAC/WAV/AIFF/APE/DSD).
     * Bare PCM decoder output (`audio/raw`/`audio/pcm`) without a lossless container returns null (unverified),
     * NEVER treated as proof of a lossless source. False when observed MIME is a known lossy codec.
     */
    val isLossless: Boolean?
        get() {
            val sample = sampleMimeType?.lowercase()
            val container = containerMimeType?.lowercase()
            if (isKnownLossyMime(sample) || isKnownLossyMime(container)) return false
            if (isConfirmedLosslessMime(sample) || isConfirmedLosslessMime(container)) return true
            return null
        }

    private companion object {
        fun isKnownLossyMime(mime: String?): Boolean {
            if (mime == null) return false
            return mime.contains("mpeg") || mime.contains("mp3") || mime.contains("mp4a") ||
                mime.contains("aac") || mime.contains("opus") || mime.contains("vorbis") ||
                mime.contains("ac3") || mime.contains("eac3")
        }

        fun isConfirmedLosslessMime(mime: String?): Boolean {
            if (mime == null) return false
            return mime.contains("flac") || mime.contains("alac") || mime.contains("wav") ||
                mime.contains("aiff") || mime.contains("ape") || mime.contains("dsd")
        }
    }
}

/**
 * Live playback quality state combining the item's actual requested stream plan
 * (preserved across transitions) and the observed Media3 decoder input format.
 */
data class PlaybackQualityState(
    val streamKind: StreamKind = StreamKind.Unknown,
    val requestedPolicy: QualityPolicy = QualityPolicy.Original,
    val requestedFormat: String? = null,
    val requestedMaxBitRateKbps: Int? = null,
    val observed: ObservedAudioFormat? = null,
) {
    /** True ONLY when Media3 has observed a known lossy codec/container on the active track. */
    val isConfirmedLossy: Boolean
        get() = observed?.isLossless == false

    /** True when a server transcode bitrate cap was requested, without claiming confirmed lossy yet. */
    val isRequestedTranscodeCap: Boolean
        get() = streamKind == StreamKind.Transcoded && !isConfirmedLossy

    /**
     * Effective stream kind: detects silent server transcode when raw was requested
     * on a lossless-tagged track yet Media3 observed a lossy codec.
     */
    fun effectiveKind(tagIsLossless: Boolean): StreamKind =
        if (streamKind == StreamKind.Original && tagIsLossless && isConfirmedLossy) {
            StreamKind.Transcoded
        } else {
            streamKind
        }

    /**
     * True when the user selected [QualityPolicy.LosslessPreferred] and either Media3
     * confirmed a lossy codec or a transcode cap was requested.
     */
    val losslessDowngradeWarning: Boolean
        get() = requestedPolicy == QualityPolicy.LosslessPreferred &&
            (isConfirmedLossy || isRequestedTranscodeCap)
}
