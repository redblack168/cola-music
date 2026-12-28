package com.colamusic.sync

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.colamusic.core.common.Outcome
import com.colamusic.core.database.entity.CachedAlbumEntity
import com.colamusic.core.database.search.AlbumSearchIndexer
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.model.Album
import com.colamusic.core.network.MusicServerRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumSyncScaleTest {

    @Test
    fun syncs2600AlbumsRepresentingOver24000TracksAcrossPagesAndPrunesDeletedEntries() = runTest {
        val totalAlbums = 2_600 // ~26,000 tracks at 10 tracks/album
        val allAlbums = (1..totalAlbums).map { i ->
            Album(
                id = "alb-$i",
                name = if (i % 2 == 0) "华语专辑 $i" else "Album $i",
                artist = if (i % 2 == 0) "周杰伦" else "Artist $i",
                artistId = "art-${i % 100}",
                songCount = 10,
                duration = 2400,
            )
        }

        val ctx = mockk<Context>(relaxed = true)
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.runAttemptCount } returns 0

        val repo = mockk<MusicServerRepository>()
        every { repo.selectedMusicFolderId } returns MutableStateFlow(null)
        coEvery { repo.allAlbumsByName(any(), any()) } answers {
            val size = firstArg<Int>()
            val offset = secondArg<Int>()
            if (offset >= allAlbums.size) {
                Outcome.Success(emptyList())
            } else {
                Outcome.Success(allAlbums.subList(offset, minOf(offset + size, allAlbums.size)))
            }
        }

        val indexed = mutableListOf<CachedAlbumEntity>()
        var prunedValidIds: Set<String>? = null
        val indexer = mockk<AlbumSearchIndexer>()
        coEvery { indexer.upsertBatch(any()) } answers {
            indexed += firstArg<List<CachedAlbumEntity>>()
        }
        coEvery { indexer.pruneStale(any()) } answers {
            prunedValidIds = firstArg()
        }

        val worker = AlbumSyncWorker(ctx, params, repo, indexer, TextNormalizer())
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(totalAlbums, indexed.size)
        assertEquals(totalAlbums, prunedValidIds?.size)
        assertTrue(prunedValidIds!!.contains("alb-1"))
        assertTrue(prunedValidIds!!.contains("alb-2600"))
        // 2600 / 500 = 5 full pages + 1 trailing page of 100 = 6 pages total
        coVerify(exactly = 6) { repo.allAlbumsByName(500, any()) }
    }

    @Test
    fun transientEmptyResponseDoesNotWipeExistingLargeCache() = runTest {
        val ctx = mockk<Context>(relaxed = true)
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.runAttemptCount } returns 0

        val repo = mockk<MusicServerRepository>()
        every { repo.selectedMusicFolderId } returns MutableStateFlow(null)
        coEvery { repo.allAlbumsByName(any(), 0) } returns Outcome.Success(emptyList())
        // Server still actually has albums when double-checked via newest(1)
        coEvery { repo.newest(1, 0) } returns Outcome.Success(
            listOf(Album("alb-1", "叶惠美", "周杰伦", "art-1"))
        )

        val indexer = mockk<AlbumSearchIndexer>(relaxed = true)
        coEvery { indexer.countCached() } returns 2_600

        val worker = AlbumSyncWorker(ctx, params, repo, indexer, TextNormalizer())
        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { indexer.pruneStale(any()) }
    }
}
