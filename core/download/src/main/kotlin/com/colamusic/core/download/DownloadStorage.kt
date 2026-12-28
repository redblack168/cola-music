package com.colamusic.core.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

import java.security.MessageDigest

/** Single source of truth for the music download directory layout. */
@Singleton
class DownloadStorage @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val root: File = File(context.filesDir, "music").apply { mkdirs() }

    /** Relative path (under root) we persist in the DB. Safe against path traversal. */
    fun relativePathFor(songId: String, suffix: String?): String {
        val safeId = sanitizeId(songId)
        val ext = sanitizeExt(suffix)
        return "$safeId.$ext"
    }

    fun fileFor(relativePath: String): File {
        val file = File(root, relativePath)
        val rootCanonical = root.canonicalPath
        val fileCanonical = file.canonicalPath
        require(fileCanonical.startsWith(rootCanonical + File.separator)) {
            "Path escapes download root: $relativePath"
        }
        return file
    }

    fun resolveOrNull(relativePath: String?): File? =
        relativePath?.takeIf { it.isNotBlank() }
            ?.let { runCatching { fileFor(it) }.getOrNull() }
            ?.takeIf { it.exists() && it.length() > 0 }

    fun usedBytes(): Long = root.walkTopDown().filter { it.isFile }.map { it.length() }.sum()

    fun deleteFile(relativePath: String?) {
        if (relativePath.isNullOrBlank()) return
        val f = runCatching { fileFor(relativePath) }.getOrNull() ?: return
        if (f.exists()) runCatching { f.delete() }
    }

    companion object {
        private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,80}$")
        private val SAFE_EXT_REGEX = Regex("[^a-z0-9]")

        internal fun sanitizeId(songId: String): String {
            if (SAFE_ID_REGEX.matches(songId)) return songId
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(songId.toByteArray(Charsets.UTF_8))
            return "h_" + digest.joinToString("") { "%02x".format(it) }
        }

        internal fun sanitizeExt(suffix: String?): String {
            val cleaned = suffix?.lowercase()?.replace(SAFE_EXT_REGEX, "")?.take(8)
            return if (cleaned.isNullOrBlank()) "bin" else cleaned
        }
    }
}
