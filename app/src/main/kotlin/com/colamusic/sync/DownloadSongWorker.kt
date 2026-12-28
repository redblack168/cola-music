package com.colamusic.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.colamusic.core.common.Logx
import com.colamusic.core.download.DownloadRepository
import com.colamusic.core.download.DownloadStorage
import com.colamusic.core.player.StreamPolicy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.buffer
import okio.sink
import okio.source
import java.io.File
import java.io.IOException
import javax.inject.Named

@HiltWorker
class DownloadSongWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repo: DownloadRepository,
    private val storage: DownloadStorage,
    private val streamPolicy: StreamPolicy,
    @Named("streaming") private val okHttp: OkHttpClient,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Recover rows left in Downloading if a prior worker process was killed.
        repo.resetStuckDownloads()
        var processed = 0
        var hadTransientFailure = false
        while (true) {
            val next = repo.nextQueued(limit = 1).firstOrNull() ?: break
            val songId = next.songId
            val url = streamPolicy.downloadUrl(songId)
            if (url.isNullOrBlank()) {
                Logx.w("download", "No download URL for $songId (not logged in or unsupported path)")
                return@withContext if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
            repo.markDownloading(songId)
            val suffix = next.suffix
            val rel = storage.relativePathFor(songId, suffix)
            val final = storage.fileFor(rel)
            val tmp = File(final.parentFile, "${final.name}.part")
            tmp.parentFile?.mkdirs()

            val bytes = try {
                okHttp.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IOException("empty body")
                    val total = body.contentLength()
                    var downloaded = 0L
                    var lastReport = 0
                    body.source().use { source ->
                        tmp.sink().buffer().use { sink ->
                            val buf = okio.Buffer()
                            while (true) {
                                val read = source.read(buf, 64 * 1024L)
                                if (read == -1L) break
                                sink.write(buf, read)
                                downloaded += read
                                val pct = if (total > 0) ((downloaded * 100L) / total).toInt() else 0
                                if (pct - lastReport >= 5 || (total <= 0 && downloaded % (512 * 1024L) == 0L)) {
                                    repo.markProgress(songId, pct, downloaded)
                                    lastReport = pct
                                }
                            }
                            sink.flush()
                        }
                    }
                    downloaded
                }
            } catch (e: CancellationException) {
                runCatching { tmp.delete() }
                repo.requeue(songId)
                throw e
            } catch (e: IOException) {
                Logx.w("download", "transient failure for $songId: ${e.message}")
                runCatching { tmp.delete() }
                if (runAttemptCount < 3) {
                    repo.requeue(songId)
                    hadTransientFailure = true
                    break
                } else {
                    repo.markFailed(songId, e.message)
                    continue
                }
            } catch (e: Exception) {
                Logx.w("download", "song $songId failed: ${e.message}")
                repo.markFailed(songId, e.message)
                runCatching { tmp.delete() }
                continue
            }

            // Atomic move
            if (final.exists()) final.delete()
            if (!tmp.renameTo(final)) {
                Logx.w("download", "rename failed for $songId; copying")
                tmp.source().use { src -> final.sink().buffer().use { sink -> sink.writeAll(src); sink.flush() } }
                tmp.delete()
            }
            repo.markCompleted(songId, rel, bytes)
            processed++
        }
        runCatching { repo.enforceStorageCap() }
        Logx.i("download", "download worker done; processed=$processed retry=$hadTransientFailure")
        if (hadTransientFailure) Result.retry() else Result.success()
    }

    companion object { const val UNIQUE_NAME = "cola.downloadSongs" }
}
