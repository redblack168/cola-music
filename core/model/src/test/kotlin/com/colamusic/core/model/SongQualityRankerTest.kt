package com.colamusic.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongQualityRankerTest {

    private fun song(
        id: String,
        title: String = "晴天",
        artist: String? = "周杰伦",
        suffix: String? = "mp3",
        bitRate: Int? = 320,
        bitDepth: Int? = null,
        sampleRate: Int? = null,
        duration: Int = 269,
    ) = Song(
        id = id,
        title = title,
        album = "叶惠美",
        albumId = "alb-1",
        artist = artist,
        artistId = "art-1",
        duration = duration,
        bitRate = bitRate,
        sampleRate = sampleRate,
        bitDepth = bitDepth,
        suffix = suffix,
    )

    @Test
    fun ranksQualityTiersStrictlyFromDsdDownToStandardLossy() {
        val dsd = song("1", suffix = "dsf", bitRate = 5644, sampleRate = 2_822_400, bitDepth = 1)
        val hiRes = song("2", suffix = "flac", bitRate = 3200, bitDepth = 24, sampleRate = 96_000)
        val cdFlac = song("3", suffix = "flac", bitRate = 1000, bitDepth = 16, sampleRate = 44_100)
        val mp3High = song("4", suffix = "mp3", bitRate = 320)
        val mp3Low = song("5", suffix = "mp3", bitRate = 128)

        assertEquals(AudioQualityTier.DSD, SongQualityRanker.tierOf(dsd))
        assertEquals(AudioQualityTier.HI_RES, SongQualityRanker.tierOf(hiRes))
        assertEquals(AudioQualityTier.LOSSLESS, SongQualityRanker.tierOf(cdFlac))
        assertEquals(AudioQualityTier.HIGH_LOSSY, SongQualityRanker.tierOf(mp3High))
        assertEquals(AudioQualityTier.STANDARD, SongQualityRanker.tierOf(mp3Low))

        assertTrue(SongQualityRanker.score(dsd) > SongQualityRanker.score(hiRes))
        assertTrue(SongQualityRanker.score(hiRes) > SongQualityRanker.score(cdFlac))
        assertTrue(SongQualityRanker.score(cdFlac) > SongQualityRanker.score(mp3High))
        assertTrue(SongQualityRanker.score(mp3High) > SongQualityRanker.score(mp3Low))
    }

    @Test
    fun groupAndRankCollapsesDuplicatesAndPromotesBestQuality() {
        val mp3 = song("s-mp3", title = "晴天", artist = "周杰伦", suffix = "mp3", bitRate = 320)
        val flac16 = song("s-16", title = "晴天 ", artist = "周杰伦", suffix = "flac", bitDepth = 16, sampleRate = 44_100)
        val flac24 = song("s-24", title = " 晴天", artist = "周杰伦", suffix = "flac", bitDepth = 24, sampleRate = 96_000)
        val other = song("s-other", title = "以父之名", artist = "周杰伦", suffix = "flac", bitDepth = 16, sampleRate = 44_100)

        val grouped = SongQualityRanker.groupAndRank(listOf(mp3, other, flac16, flac24))

        assertEquals(2, grouped.size)
        val qingtian = grouped[0]
        assertEquals("s-24", qingtian.best.id)
        assertEquals(listOf("s-16", "s-mp3"), qingtian.alternates.map { it.id })
        assertEquals(3, qingtian.totalVersions)
        assertEquals("Hi-Res 24/96k", qingtian.badge)

        assertEquals("s-other", grouped[1].best.id)
        assertEquals("FLAC 16/44.1k", grouped[1].badge)
    }

    @Test
    fun badgesFormatCleanlyForAllTiers() {
        assertEquals("DSF", SongQualityRanker.badge(song("1", suffix = "dsf")))
        assertEquals("Hi-Res 24/96k", SongQualityRanker.badge(song("2", suffix = "flac", bitDepth = 24, sampleRate = 96_000)))
        assertEquals("FLAC 16/44.1k", SongQualityRanker.badge(song("3", suffix = "flac", bitDepth = 16, sampleRate = 44_100)))
        assertEquals("MP3 320k", SongQualityRanker.badge(song("4", suffix = "mp3", bitRate = 320)))
    }

    @Test
    fun collapsesTraditionalAndSimplifiedChineseDuplicatesAcrossFolders() {
        val folder1Mp3 = song("f1", title = "愛在西元前", artist = "周杰倫", suffix = "mp3", bitRate = 320)
        val folder2Flac = song("f2", title = "爱在西元前", artist = "周杰伦", suffix = "flac", bitDepth = 24, sampleRate = 96_000)

        val t2s = mapOf('愛' to '爱', '倫' to '伦')
        val grouped = SongQualityRanker.groupAndRank(listOf(folder1Mp3, folder2Flac)) { s ->
            s.map { t2s[it] ?: it }.joinToString("")
        }

        assertEquals(1, grouped.size)
        assertEquals("f2", grouped[0].best.id)
        assertEquals(listOf("f1"), grouped[0].alternates.map { it.id })
    }
}
