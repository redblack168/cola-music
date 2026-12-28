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
    fun prefersCompatiblePlayableFlacOverUnsupportedFormatsWithoutDownrankingFlac() {
        val dsd = song("1", suffix = "dsf", bitRate = 5644, sampleRate = 2_822_400, bitDepth = 1)
        val ape = song("2", suffix = "ape", bitRate = 1000, sampleRate = 44_100, bitDepth = 16)
        val alac = song("3", suffix = "alac", bitRate = 1100, sampleRate = 44_100, bitDepth = 16)
        val hiResFlac = song("4", suffix = "flac", bitRate = 3200, bitDepth = 24, sampleRate = 96_000)
        val cdFlac = song("5", suffix = "flac", bitRate = 1000, bitDepth = 16, sampleRate = 44_100)
        val mp3High = song("6", suffix = "mp3", bitRate = 320)
        val mp3Low = song("7", suffix = "mp3", bitRate = 128)

        assertEquals(AudioQualityTier.DSD, SongQualityRanker.tierOf(dsd))
        assertEquals(AudioQualityTier.HI_RES, SongQualityRanker.tierOf(hiResFlac))
        assertEquals(AudioQualityTier.LOSSLESS, SongQualityRanker.tierOf(cdFlac))
        assertEquals(AudioQualityTier.HIGH_LOSSY, SongQualityRanker.tierOf(mp3High))
        assertEquals(AudioQualityTier.STANDARD, SongQualityRanker.tierOf(mp3Low))

        // Playable FLAC is never downranked and beats unsupported native formats when duplicates exist.
        assertTrue(SongQualityRanker.score(hiResFlac) > SongQualityRanker.score(cdFlac))
        assertTrue(SongQualityRanker.score(cdFlac) > SongQualityRanker.score(dsd))
        assertTrue(SongQualityRanker.score(cdFlac) > SongQualityRanker.score(alac))
        assertTrue(SongQualityRanker.score(cdFlac) > SongQualityRanker.score(ape))
        assertTrue(SongQualityRanker.score(dsd) > SongQualityRanker.score(mp3High))
        assertTrue(SongQualityRanker.score(mp3High) > SongQualityRanker.score(mp3Low))

        val grouped = SongQualityRanker.groupAndRank(listOf(dsd, ape, alac, mp3High, cdFlac))
        assertEquals(1, grouped.size)
        assertEquals("5", grouped[0].best.id)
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
    fun preservesDistinctStudioLiveInstrumentalAndAcousticVersionsEvenWithAggressiveNormalizer() {
        val studioMp3 = song("st-mp3", title = "晴天", artist = "周杰伦", suffix = "mp3", bitRate = 320)
        val studioFlac = song("st-flac", title = "晴天", artist = "周杰伦", suffix = "flac", bitDepth = 24, sampleRate = 96_000)
        val liveMp3 = song("lv-mp3", title = "晴天 (Live)", artist = "周杰伦", suffix = "mp3", bitRate = 320)
        val liveFlac = song("lv-flac", title = "晴天 现场版", artist = "周杰伦", suffix = "flac", bitDepth = 16, sampleRate = 44_100)
        val instFlac = song("in-flac", title = "晴天 (伴奏)", artist = "周杰伦", suffix = "flac", bitDepth = 16, sampleRate = 44_100)
        val acousticFlac = song("ac-flac", title = "晴天 (Acoustic)", artist = "周杰伦", suffix = "flac", bitDepth = 16, sampleRate = 44_100)

        // Simulate TextNormalizer stripping live/acoustic/伴奏 noise tokens.
        val strippingNormalizer: (String) -> String = { s ->
            s.replace(Regex("(?i)(live|acoustic|现场版?|伴奏|[()])"), "").trim()
        }

        val grouped = SongQualityRanker.groupAndRank(
            listOf(studioMp3, liveMp3, studioFlac, instFlac, acousticFlac, liveFlac),
            normalizePart = strippingNormalizer,
        )

        assertEquals(4, grouped.size)
        assertEquals(listOf("st-flac", "lv-flac", "in-flac", "ac-flac"), grouped.map { it.best.id })
        assertEquals(listOf("st-mp3"), grouped[0].alternates.map { it.id })
        assertEquals(listOf("lv-mp3"), grouped[1].alternates.map { it.id })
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

    @Test
    fun syntheticLibraryScale36296Tracks29665FlacRanksDeterministically() {
        // Mirrors real catalog composition: 36,296 total tracks (29,665 FLAC + 6,631 other/lossy/DSD).
        val totalTracks = 36_296
        val flacCount = 29_665
        val catalog = ArrayList<Song>(totalTracks)
        for (i in 0 until totalTracks) {
            val isFlac = i < flacCount
            val songIdx = i % 24_000
            val suffix = when {
                isFlac -> "flac"
                i % 19 == 0 -> "dsf"
                else -> "mp3"
            }
            catalog.add(
                song(
                    id = "trk-$i",
                    title = if (i % 97 == 0) "曲目 $songIdx (Live)" else "曲目 $songIdx",
                    artist = "歌手 ${songIdx % 600}",
                    suffix = suffix,
                    bitRate = if (isFlac) 1100 else 320,
                    bitDepth = if (isFlac) (if (i % 5 == 0) 24 else 16) else null,
                    sampleRate = if (isFlac) (if (i % 5 == 0) 96_000 else 44_100) else null,
                )
            )
        }
        assertEquals(totalTracks, catalog.size)
        assertEquals(flacCount, catalog.count { it.suffix == "flac" })

        val ranked = SongQualityRanker.groupAndRank(catalog)
        assertTrue(ranked.isNotEmpty())
        // Every grouped duplicate that contains a FLAC must select FLAC over MP3/DSF.
        val multiCopyWithFlac = ranked.filter { g ->
            g.totalVersions > 1 && (g.best.suffix == "flac" || g.alternates.any { it.suffix == "flac" })
        }
        assertTrue(multiCopyWithFlac.isNotEmpty())
        assertTrue(multiCopyWithFlac.all { it.best.suffix == "flac" })
    }
}
