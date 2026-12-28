package com.colamusic.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.colamusic.core.common.Logx
import com.colamusic.core.common.Outcome
import com.colamusic.core.database.entity.CachedAlbumEntity
import com.colamusic.core.database.search.AlbumSearchIndexer
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.network.MusicServerRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Pages through `getAlbumList2?type=alphabeticalByName` and populates the
 * local cached_albums + album_search (FTS4) tables with normalized fields.
 *
 * Designed for large Navidrome libraries (>24,000 tracks / thousands of albums):
 *   - Streams pages of [PAGE_SIZE] (500) directly into Room transactions so memory stays bounded.
 *   - Guards against pagination drift / duplicate overlaps during live Navidrome scans.
 *   - Prunes deleted/missing albums only after a complete all-folders sync, and never wipes
 *     a non-empty cache on a transient empty page without verifying the server is truly empty.
 */
@HiltWorker
class AlbumSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repo: MusicServerRepository,
    private val indexer: AlbumSearchIndexer,
    private val normalizer: TextNormalizer,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val appContext = applicationContext
        val syncingAllFolders = repo.selectedMusicFolderId.value == null
        var offset = 0
        var pagesFetched = 0
        val syncedIds = LinkedHashSet<String>()

        while (pagesFetched < MAX_PAGES) {
            val page = repo.allAlbumsByName(PAGE_SIZE, offset)
            val items = when (page) {
                is Outcome.Success -> page.value
                is Outcome.Failure -> {
                    Logx.w("sync", "album sync failed at offset=$offset: ${page.message}")
                    return if (runAttemptCount < 3) Result.retry() else Result.success()
                }
            }
            if (items.isEmpty()) break
            pagesFetched += 1

            val validItems = items.filter { it.id.isNotBlank() }
            val beforeCount = syncedIds.size
            val now = System.currentTimeMillis()
            val entities = validItems.map { a ->
                syncedIds += a.id
                CachedAlbumEntity(
                    id = a.id,
                    name = a.name,
                    nameNormalized = normalizer.normalize(a.name, appContext),
                    artist = a.artist,
                    artistId = a.artistId,
                    artistNormalized = normalizer.normalizeArtist(a.artist, appContext),
                    year = a.year,
                    coverArt = a.coverArt,
                    songCount = a.songCount,
                    duration = a.duration,
                    starred = a.starred,
                    updatedAtMs = now,
                )
            }
            if (entities.isNotEmpty()) {
                indexer.upsertBatch(entities)
            }
            // Stop cleanly if server returned only duplicate IDs (e.g. offset clamping on some servers)
            if (syncedIds.size == beforeCount) break
            if (items.size < PAGE_SIZE) break
            offset += items.size
        }

        if (syncingAllFolders) {
            if (syncedIds.isNotEmpty()) {
                indexer.pruneStale(syncedIds)
            } else {
                // Guard against wiping a large local cache if the server returned an empty first page
                // mid-restart/mid-scan: double-check with newest(1) before pruning.
                val existing = runCatching { indexer.countCached() }.getOrDefault(0)
                if (existing > 0) {
                    val verify = repo.newest(size = 1, offset = 0)
                    if (verify is Outcome.Success && verify.value.isEmpty()) {
                        indexer.pruneStale(emptySet())
                    } else {
                        Logx.w("sync", "skipping pruneStale on transient empty album list (cached=$existing)")
                    }
                }
            }
        }
        Logx.i("sync", "album sync complete: ${syncedIds.size} unique albums indexed across $pagesFetched pages")
        return Result.success()
    }

    companion object {
        internal const val PAGE_SIZE = 500
        private const val MAX_PAGES = 500
        const val UNIQUE_NAME = "cola.albumSync"
    }
}
