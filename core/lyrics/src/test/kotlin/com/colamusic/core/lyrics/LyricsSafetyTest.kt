package com.colamusic.core.lyrics

import com.colamusic.core.lyrics.normalize.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LyricsSafetyTest {

    @Test
    fun `LRC timestamp formatting uses dot separator regardless of system locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val formatted = LyricsRepository.fmt(83_450L)
            assertEquals("01:23.45", formatted)
            assertFalse(formatted.contains(","))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `safeFileStem blocks path traversal in cached lyric filenames`() {
        assertEquals("track-42_ok", LyricsRepository.safeFileStem("track-42_ok"))
        val malicious = LyricsRepository.safeFileStem("../shared_prefs/cola_session")
        assertTrue(malicious.startsWith("h_"))
        assertFalse(malicious.contains("/"))
        assertFalse(malicious.contains(".."))
    }

    @Test
    fun `TextNormalizer preserves accented Latin and CJK letters`() {
        val n = TextNormalizer()
        assertEquals("café", n.normalize("Café!"))
        assertEquals("晴天", n.normalize("晴天 (Live)"))
    }
}
