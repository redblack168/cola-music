package com.colamusic.core.database.search

import androidx.room.withTransaction
import com.colamusic.core.database.ColaDatabase
import com.colamusic.core.database.dao.AlbumSearchDao
import com.colamusic.core.database.dao.CachedAlbumDao
import com.colamusic.core.database.entity.AlbumSearchEntity
import com.colamusic.core.database.entity.CachedAlbumEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Adapts CachedAlbumEntity → AlbumSearchEntity rows and persists both tables
 * atomically in lock-step without duplicating FTS4 rows.
 */
@Singleton
class AlbumSearchIndexer @Inject constructor(
    private val db: ColaDatabase,
    private val cachedAlbumDao: CachedAlbumDao,
    private val searchDao: AlbumSearchDao,
) {
    suspend fun upsertBatch(entities: List<CachedAlbumEntity>) {
        if (entities.isEmpty()) return
        db.withTransaction {
            cachedAlbumDao.upsertAll(entities)
            // FTS4 uses auto-generated rowid; remove prior index rows for these albumIds first
            // so periodic syncs don't duplicate entries and bloat the FTS table.
            entities.map { it.id }.chunked(500).forEach { chunk ->
                searchDao.deleteByAlbumIds(chunk)
            }
            searchDao.upsertAll(entities.map { it.toSearchRow() })
        }
    }

    private fun CachedAlbumEntity.toSearchRow() = AlbumSearchEntity(
        rowid = 0,
        albumId = id,
        nameNormalized = nameNormalized,
        artistNormalized = artistNormalized,
        pinyin = PinyinIndexer.initials(name) +
            (if (PinyinIndexer.initials(artist).isNotEmpty()) " " +
                PinyinIndexer.initials(artist) else ""),
    )

    suspend fun countCached(): Int = cachedAlbumDao.count()

    suspend fun deleteByIds(ids: List<String>) {
        if (ids.isEmpty()) return
        db.withTransaction {
            ids.chunked(500).forEach { chunk ->
                cachedAlbumDao.deleteByIds(chunk)
                searchDao.deleteByAlbumIds(chunk)
            }
        }
    }

    suspend fun pruneStale(validIds: Set<String>) {
        db.withTransaction {
            val stale = cachedAlbumDao.allIds().filterNot { it in validIds }
            if (stale.isEmpty()) return@withTransaction
            stale.chunked(500).forEach { chunk ->
                cachedAlbumDao.deleteByIds(chunk)
                searchDao.deleteByAlbumIds(chunk)
            }
        }
    }

    suspend fun clear() {
        db.withTransaction {
            cachedAlbumDao.clear()
            searchDao.clear()
        }
    }
}
