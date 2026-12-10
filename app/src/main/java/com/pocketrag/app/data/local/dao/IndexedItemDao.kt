package com.pocketrag.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import kotlinx.coroutines.flow.Flow

data class SourceTimestampRow(
    val sourceUri: String,
    val latestTimestamp: Long,
)

@Dao
interface IndexedItemDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: IndexedItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<IndexedItemEntity>)

    @Query("SELECT * FROM indexed_items WHERE embeddingDim = :embeddingDim")
    suspend fun getAllByDimension(embeddingDim: Int): List<IndexedItemEntity>

    @Query("SELECT * FROM indexed_items WHERE embeddingDim = :embeddingDim AND mediaType IN (:mediaTypes)")
    suspend fun getByDimensionAndTypes(
        embeddingDim: Int,
        mediaTypes: List<MediaType>,
    ): List<IndexedItemEntity>

    @Query(
        """
        SELECT i.* FROM indexed_items i
        INNER JOIN (
            SELECT sourceUri, MIN(chunkIndex) AS minChunkIndex, MAX(timestamp) AS latestTimestamp
            FROM indexed_items
            GROUP BY sourceUri
        ) grouped
        ON i.sourceUri = grouped.sourceUri AND i.chunkIndex = grouped.minChunkIndex
        ORDER BY grouped.latestTimestamp DESC, i.id DESC
        LIMIT :limit
        """,
    )
    fun observeRecent(limit: Int): Flow<List<IndexedItemEntity>>

    @Query("SELECT DISTINCT sourceUri FROM indexed_items")
    suspend fun getAllSourceUris(): List<String>

    @Query("SELECT sourceUri, MAX(timestamp) AS latestTimestamp FROM indexed_items WHERE embeddingDim = :embeddingDim GROUP BY sourceUri")
    suspend fun getSourceTimestampsByDimension(embeddingDim: Int): List<SourceTimestampRow>

    @Query("SELECT MAX(timestamp) FROM indexed_items WHERE sourceUri = :sourceUri AND embeddingDim = :embeddingDim")
    suspend fun getLatestTimestampForUri(sourceUri: String, embeddingDim: Int): Long?

    @Query("DELETE FROM indexed_items WHERE sourceUri = :sourceUri")
    suspend fun deleteBySourceUri(sourceUri: String)

    @Query("DELETE FROM indexed_items WHERE sourceUri IN (:sourceUris)")
    suspend fun deleteBySourceUris(sourceUris: List<String>)

    @Query("DELETE FROM indexed_items")
    suspend fun deleteAll()

    @Query("SELECT COUNT(DISTINCT sourceUri) FROM indexed_items")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT sourceUri) FROM indexed_items WHERE mediaType = :mediaType")
    fun observeCountByType(mediaType: MediaType): Flow<Int>

    @Query("SELECT COUNT(DISTINCT sourceUri) FROM indexed_items")
    suspend fun getTotalCount(): Int
}
