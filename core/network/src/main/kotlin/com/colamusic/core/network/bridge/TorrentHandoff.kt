package com.colamusic.core.network.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Validated `.torrent` payload staged in memory awaiting explicit user confirmation.
 * Overrides [toString] so raw torrent bytes are never logged.
 */
class StagedTorrentFile(
    val fileName: String,
    val sizeBytes: Long,
    val bytes: ByteArray,
) {
    override fun toString(): String = "StagedTorrentFile(fileName=$fileName, sizeBytes=$sizeBytes)"
}

data class TorrentHandoffBatch(
    val id: Long,
    val files: List<StagedTorrentFile>,
    val errors: List<String>,
)

/**
 * Single-consumer in-memory handoff inbox bridging `MainActivity` Open/Share intents
 * (`ACTION_VIEW` / `ACTION_SEND` / `ACTION_SEND_MULTIPLE`) to `SearchViewModel`.
 * Never triggers network requests on its own; `SearchViewModel` presents the explicit review dialog.
 */
@Singleton
class TorrentHandoffInbox @Inject constructor() {
    private val idGen = AtomicLong(0L)
    private val _pending = MutableStateFlow<TorrentHandoffBatch?>(null)
    val pending: StateFlow<TorrentHandoffBatch?> = _pending.asStateFlow()

    fun publish(files: List<StagedTorrentFile>, errors: List<String>) {
        if (files.isEmpty() && errors.isEmpty()) return
        val id = idGen.incrementAndGet()
        _pending.value = TorrentHandoffBatch(id = id, files = files, errors = errors)
    }

    fun consume(batchId: Long) {
        if (_pending.value?.id == batchId) {
            _pending.value = null
        }
    }
}

data class HandoffExtractionResult(
    val uris: List<Uri>,
    val errors: List<String>,
)

/**
 * Strict validator for Android Open/Share `.torrent` handoff intents.
 *
 * Security boundaries:
 * - Only accepts `ACTION_VIEW`, `ACTION_SEND`, and `ACTION_SEND_MULTIPLE`.
 * - Ignores intents launched from Recents history (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`).
 * - Strictly requires `application/x-bittorrent` MIME type (never broad wildcard or `octet-stream`).
 * - Accepts `content://` URIs only (never `file://`, `http://`, or `https://`).
 * - Rejects self/own FileProvider authorities, path traversal, and sensitive private system providers.
 * - Requires a temporary URI read grant (`FLAG_GRANT_READ_URI_PERMISSION`) with zero storage permissions.
 * - Caps batch count to [MAX_HANDOFF_FILES].
 */
object TorrentIntentValidator {
    const val TORRENT_MIME_TYPE = "application/x-bittorrent"
    const val MAX_HANDOFF_FILES = 5

    private val BLOCKED_AUTHORITIES = setOf(
        "contacts",
        "com.android.contacts",
        "call_log",
        "sms",
        "mms",
        "mms-sms",
        "settings",
        "com.android.providers.settings",
        "com.android.calendar",
        "user_dictionary",
    )

    fun isSupportedAction(action: String?): Boolean =
        action == Intent.ACTION_VIEW ||
            action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE

    fun isSupportedMimeType(rawMime: String?): Boolean {
        val base = rawMime?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return base == TORRENT_MIME_TYPE
    }

    fun isLaunchedFromHistory(flags: Int): Boolean =
        (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0

    /**
     * Pure JVM-testable validator for incoming URI components.
     * Returns `null` when allowed, or a concise Chinese rejection reason when blocked.
     */
    fun validateUriParts(
        scheme: String?,
        authority: String?,
        path: String?,
        ownPackageName: String,
        hasReadGrant: Boolean,
    ): String? {
        if (!scheme.equals("content", ignoreCase = true)) {
            return "仅支持系统内容提供方 (content://) 分享的种子文件"
        }
        val auth = authority?.trim()?.lowercase().orEmpty()
        if (auth.isEmpty()) {
            return "文件来源无效，已拒绝导入"
        }
        val ownPkg = ownPackageName.trim().lowercase()
        if (auth == ownPkg ||
            (ownPkg.isNotEmpty() && auth.startsWith("$ownPkg.")) ||
            auth.startsWith("com.colamusic") ||
            auth in BLOCKED_AUTHORITIES
        ) {
            return "不支持从此私有来源导入文件"
        }
        if (path != null && (path.contains("..") || path.contains('\u0000'))) {
            return "文件路径异常，已拒绝导入"
        }
        if (!hasReadGrant) {
            return "缺少临时文件读取授权，请改用「选择文件」导入"
        }
        return null
    }

    /**
     * Extracts and validates incoming `.torrent` `content://` URIs from an Activity [Intent].
     * Returns `null` if [intent] is NOT a torrent handoff intent (e.g. launcher or notification tap).
     */
    fun extractValidatedUris(intent: Intent?, context: Context): HandoffExtractionResult? {
        if (intent == null) return null
        if (isLaunchedFromHistory(intent.flags)) return null
        val action = intent.action ?: return null
        if (!isSupportedAction(action)) return null

        val mime = intent.type
        if (!isSupportedMimeType(mime)) {
            // For ACTION_VIEW without explicit type, check ContentResolver MIME strictly for content:// only
            val resolvedMime = if (action == Intent.ACTION_VIEW && intent.data?.scheme.equals("content", true)) {
                runCatching { context.contentResolver.getType(intent.data!!) }.getOrNull()
            } else {
                null
            }
            if (!isSupportedMimeType(resolvedMime)) return null
        }

        val rawUris = mutableListOf<Uri>()
        when (action) {
            Intent.ACTION_VIEW -> intent.data?.let { rawUris.add(it) }
            Intent.ACTION_SEND -> {
                val stream = getStreamUriExtra(intent)
                if (stream != null) {
                    rawUris.add(stream)
                } else {
                    val clip = intent.clipData
                    if (clip != null && clip.itemCount > 0) {
                        clip.getItemAt(0)?.uri?.let { rawUris.add(it) }
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = getStreamUriListExtra(intent)
                if (!list.isNullOrEmpty()) {
                    rawUris.addAll(list)
                } else {
                    val clip = intent.clipData
                    if (clip != null) {
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i)?.uri?.let { rawUris.add(it) }
                        }
                    }
                }
            }
        }

        if (rawUris.isEmpty()) {
            return HandoffExtractionResult(emptyList(), listOf("未检测到可导入的种子文件"))
        }

        val deduped = rawUris.distinct()
        val capped = deduped.take(MAX_HANDOFF_FILES)
        val errors = mutableListOf<String>()
        if (deduped.size > MAX_HANDOFF_FILES) {
            errors.add("单次分享最多处理 $MAX_HANDOFF_FILES 个种子文件，已忽略多余文件")
        }

        val flagGrant = (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
        val ownPkg = context.packageName
        val accepted = mutableListOf<Uri>()

        for (uri in capped) {
            val permGrant = flagGrant || runCatching {
                context.checkUriPermission(
                    uri,
                    Process.myPid(),
                    Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)

            val err = validateUriParts(
                scheme = uri.scheme,
                authority = uri.authority,
                path = uri.path,
                ownPackageName = ownPkg,
                hasReadGrant = permGrant,
            )
            if (err != null) {
                if (err !in errors) errors.add(err)
            } else {
                accepted.add(uri)
            }
        }
        return HandoffExtractionResult(uris = accepted, errors = errors)
    }

    /** Neutralizes a consumed handoff intent so Activity recreation cannot re-process it. */
    fun clearConsumedIntent(intent: Intent?) {
        if (intent == null) return
        intent.action = null
        intent.data = null
        intent.clipData = null
        intent.removeExtra(Intent.EXTRA_STREAM)
    }

    @Suppress("DEPRECATION")
    private fun getStreamUriExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    @Suppress("DEPRECATION")
    private fun getStreamUriListExtra(intent: Intent): ArrayList<Uri>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        }
}
