package com.colamusic.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.colamusic.core.database.entity.CachedAlbumEntity

@Dao
interface CachedAlbumDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedAlbumEntity>)

    @Query("SELECT * FROM cached_albums ORDER BY updatedAtMs DESC")
    fun pagedAll(): PagingSource<Int, CachedAlbumEntity>

    @Query("""
        SELECT * FROM cached_albums
        WHERE nameNormalized LIKE '%' || :escapedQuery || '%' ESCAPE '\'
           OR artistNormalized LIKE '%' || :escapedQuery || '%' ESCAPE '\'
        ORDER BY updatedAtMs DESC LIMIT 50
    """)
    suspend fun searchNormalized(escapedQuery: String): List<CachedAlbumEntity>

    @Query("SELECT COUNT(*) FROM cached_albums")
    suspend fun count(): Int

    @Query("SELECT id FROM cached_albums")
    suspend fun allIds(): List<String>

    @Query("DELETE FROM cached_albums WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM cached_albums") suspend fun clear()
}
