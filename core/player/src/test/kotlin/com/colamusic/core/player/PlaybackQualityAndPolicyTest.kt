package com.colamusic.core.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import com.colamusic.core.database.dao.RecentSongDao
import com.colamusic.core.download.DownloadRepository
import com.colamusic.core.lyrics.LyricsRepository
import com.colamusic.core.model.ObservedAudioFormat
import com.colamusic.core.model.PlaybackQualityState
import com.colamusic.core.model.QualityPolicy
import com.colamusic.core.model.Song
import com.colamusic.core.model.StreamInfo
import com.colamusic.core.model.StreamKind
import com.colamusic.core.network.ServerType
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackQualityAndPolicyTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleFlacSong(id: String = "s-flac") = Song(
        id = id,
        title = "晴天",
        album = "叶惠美",
        albumId = "alb-1",
        artist = "周杰伦",
        artistId = "art-1",
        track = 3,
        disc = 1,
        duration = 269,
        bitRate = 2850,
        sampleRate = 96_000,
        bitDepth = 24,
        channelCount = 2,
        contentType = "audio/flac",
        suffix = "flac",
        size = 95_420_112L,
        coverArt = "cov-1",
        starred = true,
        path = "/music/Jay/03.flac",
    )

    private fun mapReader(map: Map<String, Any?>) = object : PlayerController.ExtrasReader {
        override fun getString(key: String): String? = map[key] as? String
        override fun getInt(key: String, default: Int): Int = (map[key] as? Int) ?: default
        override fun getLong(key: String, default: Long): Long = (map[key] as? Long) ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = (map[key] as? Boolean) ?: default
    }

    @Test
    fun streamPolicyHonorsFormatRawAndNeverGuessesTranscodedCodec() {
        val origMetered = StreamPolicy.computePlan(
            policy = QualityPolicy.Original,
            metered = true,
            allowOnMobileData = false,
            server = ServerType.Subsonic,
        )
        assertTrue(origMetered.formatRaw)
        assertNull(origMetered.maxBitRate)
        assertEquals(StreamKind.Original, origMetered.kind)
        assertEquals("raw", origMetered.requestedFormat)

        val losslessMetered = StreamPolicy.computePlan(
            policy = QualityPolicy.LosslessPreferred,
            metered = true,
            allowOnMobileData = false,
            server = ServerType.Subsonic,
        )
        assertTrue(losslessMetered.formatRaw)
        assertNull(losslessMetered.maxBitRate)
        assertEquals("raw", losslessMetered.requestedFormat)

        val mobileSmartMetered = StreamPolicy.computePlan(
            policy = QualityPolicy.MobileSmart,
            metered = true,
            allowOnMobileData = false,
            server = ServerType.Subsonic,
        )
        assertFalse(mobileSmartMetered.formatRaw)
        assertEquals(320, mobileSmartMetered.maxBitRate)
        assertEquals(StreamKind.Transcoded, mobileSmartMetered.kind)
        // Must NOT guess "mp3" or "opus" when format= is omitted.
        assertNull(mobileSmartMetered.requestedFormat)

        val mobileSmartAllowed = StreamPolicy.computePlan(
            policy = QualityPolicy.MobileSmart,
            metered = true,
            allowOnMobileData = true,
            server = ServerType.Subsonic,
        )
        assertTrue(mobileSmartAllowed.formatRaw)
        assertNull(mobileSmartAllowed.maxBitRate)
        assertEquals("raw", mobileSmartAllowed.requestedFormat)
    }

    @Test
    fun mediaItemExtrasPreserveChannelsContentTypeSizeAndBakedItemPolicy() {
        val song = sampleFlacSong()
        val info = StreamInfo(
            url = "http://nas:4533/rest/stream.view?id=s-flac&format=raw",
            kind = StreamKind.Transcoded,
            requestedFormat = null,
            maxBitRate = 320,
            contentType = song.contentType,
            requestedPolicy = QualityPolicy.MobileSmart,
        )

        val packed = PlayerController.packExtrasMap(song, info)
        val reader = mapReader(packed)

        val restoredSong = PlayerController.unpackSongFromExtras(
            mediaId = song.id,
            title = song.title,
            album = song.album,
            artistFallback = "Shadowed Lyric Line",
            track = song.track,
            disc = song.disc,
            extras = reader,
        )
        assertEquals(2, restoredSong.channelCount)
        assertEquals("audio/flac", restoredSong.contentType)
        assertEquals(95_420_112L, restoredSong.size)
        assertEquals(24, restoredSong.bitDepth)
        assertEquals(96_000, restoredSong.sampleRate)
        assertEquals("周杰伦", restoredSong.artist)

        val restoredQuality = PlayerController.unpackQualityFromExtras(reader)
        assertEquals(StreamKind.Transcoded, restoredQuality.streamKind)
        assertEquals(QualityPolicy.MobileSmart, restoredQuality.requestedPolicy)
        assertNull(restoredQuality.requestedFormat)
        assertEquals(320, restoredQuality.requestedMaxBitRateKbps)
        assertNull(restoredQuality.observed)
    }

    @Test
    fun extractObservedAudioDistinguishesLosslessFlacFromLossyCodec() {
        val flacFmt = Format.Builder()
            .setSampleMimeType("audio/flac")
            .setSampleRate(96_000)
            .setChannelCount(2)
            .setAverageBitrate(2_850_000)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build()
        val obsFlac = PlayerController.extractObservedAudio(flacFmt)!!
        assertEquals("FLAC", obsFlac.formatLabel)
        assertEquals(96_000, obsFlac.sampleRateHz)
        assertEquals(2, obsFlac.channelCount)
        assertEquals(24, obsFlac.bitDepth)
        assertEquals(true, obsFlac.isLossless)

        val opusFmt = Format.Builder()
            .setSampleMimeType("audio/opus")
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setAverageBitrate(320_000)
            .build()
        val obsOpus = PlayerController.extractObservedAudio(opusFmt)!!
        assertEquals("OPUS", obsOpus.formatLabel)
        assertEquals(false, obsOpus.isLossless)
    }

    @Test
    fun playerControllerClearsStaleCodecOnTransitionAndWarnsOnLosslessDowngrade() {
        val controller = PlayerController(
            context = mockk<Context>(relaxed = true),
            streamPolicy = mockk<StreamPolicy>(relaxed = true),
            preferences = mockk<PlayerPreferences>(relaxed = true),
            downloads = mockk<DownloadRepository>(relaxed = true),
            lyricsRepo = mockk<LyricsRepository>(relaxed = true),
            recentSongDao = mockk<RecentSongDao>(relaxed = true),
        )

        val flacSong = sampleFlacSong("s-1")
        // Track 1: LosslessPreferred requested raw, server silently returned MP3 (lossy).
        controller.setActiveTrackQuality(
            flacSong,
            PlaybackQualityState(
                streamKind = StreamKind.Original,
                requestedPolicy = QualityPolicy.LosslessPreferred,
                requestedFormat = "raw",
            ),
        )
        assertNull(controller.playbackQuality.value.observed)
        assertFalse(controller.playbackQuality.value.losslessDowngradeWarning)

        controller.applyObservedFormat(
            ObservedAudioFormat(
                sampleMimeType = "audio/mpeg",
                sampleRateHz = 44_100,
                channelCount = 2,
                bitrateBps = 320_000,
            )
        )
        assertEquals("MP3", controller.playbackQuality.value.observed?.formatLabel)
        assertTrue(controller.playbackQuality.value.losslessDowngradeWarning)
        assertEquals(StreamKind.Transcoded, controller.streamKind.value)

        // Transition to Track 2: stale MP3 codec MUST be cleared immediately and baked policy kept.
        val nextSong = sampleFlacSong("s-2")
        controller.setActiveTrackQuality(
            nextSong,
            PlaybackQualityState(
                streamKind = StreamKind.Downloaded,
                requestedPolicy = QualityPolicy.LosslessPreferred,
                requestedFormat = "flac",
            ),
        )
        assertNull(controller.playbackQuality.value.observed)
        assertEquals(StreamKind.Downloaded, controller.streamKind.value)
        assertFalse(controller.playbackQuality.value.losslessDowngradeWarning)

        // Track 2 observes true FLAC -> no warning.
        controller.applyObservedFormat(
            ObservedAudioFormat(
                sampleMimeType = "audio/flac",
                sampleRateHz = 96_000,
                channelCount = 2,
                bitDepth = 24,
            )
        )
        assertEquals("FLAC", controller.playbackQuality.value.observed?.formatLabel)
        assertFalse(controller.playbackQuality.value.losslessDowngradeWarning)
        assertEquals(StreamKind.Downloaded, controller.streamKind.value)
    }

    @Test
    fun barePcmDecoderOutputIsNotProofOfLosslessSource() {
        val rawPcmFmt = Format.Builder()
            .setSampleMimeType("audio/raw")
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        val obsRawPcm = PlayerController.extractObservedAudio(rawPcmFmt)!!
        assertEquals(16, obsRawPcm.bitDepth)
        // Bare PCM without a lossless container cannot prove lossless source.
        assertNull(obsRawPcm.isLossless)

        val pcmMime = ObservedAudioFormat(sampleMimeType = "audio/pcm", sampleRateHz = 44_100)
        assertNull(pcmMime.isLossless)

        val wavContainerPcm = ObservedAudioFormat(
            sampleMimeType = "audio/raw",
            containerMimeType = "audio/wav",
            sampleRateHz = 44_100,
        )
        assertEquals(true, wavContainerPcm.isLossless)

        val mp3ContainerPcm = ObservedAudioFormat(
            sampleMimeType = "audio/raw",
            containerMimeType = "audio/mpeg",
            sampleRateHz = 44_100,
        )
        assertEquals(false, mp3ContainerPcm.isLossless)
    }

    @Test
    fun requestedTranscodeCapAloneIsNotConfirmedLossy() {
        val requestedCap = PlaybackQualityState(
            streamKind = StreamKind.Transcoded,
            requestedPolicy = QualityPolicy.MobileSmart,
            requestedFormat = null,
            requestedMaxBitRateKbps = 320,
            observed = null,
        )
        assertFalse(requestedCap.isConfirmedLossy)
        assertTrue(requestedCap.isRequestedTranscodeCap)
        assertFalse(requestedCap.losslessDowngradeWarning)

        val confirmedOpus = requestedCap.copy(
            observed = ObservedAudioFormat(sampleMimeType = "audio/opus", bitrateBps = 320_000),
        )
        assertTrue(confirmedOpus.isConfirmedLossy)
        assertFalse(confirmedOpus.isRequestedTranscodeCap)
    }
}
