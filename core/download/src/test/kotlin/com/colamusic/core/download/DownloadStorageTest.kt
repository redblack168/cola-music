package com.colamusic.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStorageTest {

    @Test
    fun `sanitizeId keeps clean alphanumeric IDs and hashes traversal attempts`() {
        assertEquals("song_123-abc", DownloadStorage.sanitizeId("song_123-abc"))

        val traversal = DownloadStorage.sanitizeId("../../etc/passwd")
        assertTrue(traversal.startsWith("h_"))
        assertFalse(traversal.contains("/"))
        assertFalse(traversal.contains(".."))

        val slashId = DownloadStorage.sanitizeId("library/parts/99/file.flac")
        assertTrue(slashId.startsWith("h_"))
        assertFalse(slashId.contains("/"))
    }

    @Test
    fun `sanitizeExt strips path separators and defaults to bin`() {
        assertEquals("flac", DownloadStorage.sanitizeExt("FLAC"))
        assertEquals("m4a", DownloadStorage.sanitizeExt(".m4a"))
        assertEquals("sh", DownloadStorage.sanitizeExt("../sh"))
        assertEquals("bin", DownloadStorage.sanitizeExt(null))
        assertEquals("bin", DownloadStorage.sanitizeExt("   "))
    }
}
