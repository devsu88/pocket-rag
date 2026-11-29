package com.pocketrag.app.data.repository

import com.pocketrag.app.data.local.converter.VectorConverters
import com.pocketrag.app.data.local.dao.IndexedItemDao
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.domain.math.VectorMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class SearchResult(
    val item: IndexedItemEntity,
    val score: Float,
)

data class IndexStats(
    val totalCount: Int = 0,
    val imageCount: Int = 0,
    val screenshotOcrCount: Int = 0,
    val documentChunkCount: Int = 0,
    val dbSizeBytes: Long = 0L,
)

fun interface DatabaseSizeProvider {
    fun getDatabaseSizeBytes(): Long
}

@Singleton
class VectorStoreRepository @Inject constructor(
    private val dao: IndexedItemDao,
    private val dbSizeProvider: DatabaseSizeProvider,
) {
    companion object {
        const val DEFAULT_MIN_SCORE = 0.35f
        const val DEFAULT_TOP_K = 24
    }

    suspend fun upsertItems(items: List<IndexedItemEntity>) {
        if (items.isNotEmpty()) {
            dao.upsertAll(items)
        }
    }

    suspend fun isUpToDate(sourceUri: String, timestamp: Long, embeddingDim: Int): Boolean {
        val existingTimestamp = dao.getLatestTimestampForUri(sourceUri, embeddingDim)
        return existingTimestamp != null && existingTimestamp >= timestamp
    }

    /**
     * Loads all indexed URI -> latestTimestamp entries for [embeddingDim] in a single SQL query
     * so delta discovery over thousands of photos completes in milliseconds.
     */
    suspend fun getIndexedTimestampsMap(embeddingDim: Int): Map<String, Long> =
        withContext(Dispatchers.IO) {
            dao.getSourceTimestampsByDimension(embeddingDim)
                .associate { it.sourceUri to it.latestTimestamp }
        }

    suspend fun deleteBySourceUri(sourceUri: String) {
        dao.deleteBySourceUri(sourceUri)
    }

    /**
     * Checks every stored source URI against [existsCheck] and removes stale DB records
     * for files that were deleted or revoked on disk.
     */
    suspend fun pruneMissingUris(existsCheck: (String) -> Boolean): Int = withContext(Dispatchers.IO) {
        val storedUris = dao.getAllSourceUris()
        val staleUris = storedUris.filterNot(existsCheck)
        if (staleUris.isNotEmpty()) {
            staleUris.chunked(200).forEach { batch ->
                dao.deleteBySourceUris(batch)
            }
        }
        staleUris.size
    }

    suspend fun clearAll() {
        dao.deleteAll()
    }

    fun observeRecent(limit: Int = 12): Flow<List<IndexedItemEntity>> = dao.observeRecent(limit)

    fun observeTotalCount(): Flow<Int> = dao.observeTotalCount()

    suspend fun getTotalCount(): Int = dao.getTotalCount()

    fun observeStats(): Flow<IndexStats> = combine(
        dao.observeTotalCount(),
        dao.observeCountByType(MediaType.IMAGE),
        dao.observeCountByType(MediaType.SCREENSHOT_OCR),
        dao.observeCountByType(MediaType.DOCUMENT_CHUNK),
    ) { total, images, screenshots, docs ->
        IndexStats(
            totalCount = total,
            imageCount = images,
            screenshotOcrCount = screenshots,
            documentChunkCount = docs,
            dbSizeBytes = dbSizeProvider.getDatabaseSizeBytes(),
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Performs fast in-memory dot-product search over L2-normalized stored vectors matching
     * [embeddingDim], filtering by optional [mediaTypes] and minimum similarity [minScore].
     */
    suspend fun searchTopK(
        queryVector: FloatArray,
        embeddingDim: Int = queryVector.size,
        mediaTypes: Set<MediaType>? = null,
        topK: Int = DEFAULT_TOP_K,
        minScore: Float = DEFAULT_MIN_SCORE,
    ): List<SearchResult> = withContext(Dispatchers.Default) {
        require(queryVector.size == embeddingDim) {
            "Query vector size (${queryVector.size}) must match embeddingDim ($embeddingDim)"
        }
        val candidates = if (mediaTypes.isNullOrEmpty()) {
            dao.getAllByDimension(embeddingDim)
        } else {
            dao.getByDimensionAndTypes(embeddingDim, mediaTypes.toList())
        }

        val scored = ArrayList<SearchResult>(candidates.size)
        for (entity in candidates) {
            val expectedBytes = embeddingDim * 4
            if (entity.embeddingBlob.size != expectedBytes) continue
            val itemVector = VectorConverters.byteArrayToFloatArray(entity.embeddingBlob)
            val score = VectorMath.dotProduct(queryVector, itemVector)
            if (score > minScore) {
                scored.add(SearchResult(item = entity, score = score))
            }
        }
        scored.sortByDescending { it.score }
        scored.take(topK)
    }
}
