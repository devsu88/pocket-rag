package com.pocketrag.app.data.repository

import com.pocketrag.app.data.local.converter.VectorConverters
import com.pocketrag.app.data.local.dao.IndexedItemDao
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.domain.math.VectorMath
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorStoreRepositoryTest {

    private fun entity(
        id: Long,
        mediaType: MediaType,
        vector: FloatArray,
        title: String = "Item $id",
    ): IndexedItemEntity {
        val norm = VectorMath.l2Normalize(vector)
        return IndexedItemEntity(
            id = id,
            sourceUri = "content://media/$id",
            chunkIndex = 0,
            folderBucket = "Camera",
            mediaType = mediaType,
            title = title,
            contentSnippet = "Snippet $id",
            pageNumber = if (mediaType == MediaType.DOCUMENT_CHUNK) 1 else null,
            timestamp = 1_700_000_000_000L + id,
            embeddingDim = norm.size,
            embeddingBlob = VectorConverters.floatArrayToByteArray(norm),
        )
    }

    @Test
    fun `searchTopK ranks descending by dot product and filters below threshold 0_35`() = runTest {
        val dao = mockk<IndexedItemDao>()
        val items = listOf(
            entity(1, MediaType.IMAGE, floatArrayOf(1f, 0f, 0f, 0f), "Exact match"),
            entity(2, MediaType.DOCUMENT_CHUNK, floatArrayOf(0.8f, 0.6f, 0f, 0f), "Strong match"),
            entity(3, MediaType.SCREENSHOT_OCR, floatArrayOf(0.2f, 0.98f, 0f, 0f), "Below threshold"),
        )
        coEvery { dao.getAllByDimension(4) } returns items

        val repo = VectorStoreRepository(dao, DatabaseSizeProvider { 4096L })
        val query = VectorMath.l2Normalize(floatArrayOf(1f, 0f, 0f, 0f))

        val results = repo.searchTopK(queryVector = query, embeddingDim = 4, topK = 5, minScore = 0.35f)

        assertEquals(2, results.size)
        assertEquals(1L, results[0].item.id)
        assertEquals(2L, results[1].item.id)
        assertTrue(results[0].score > results[1].score)
        assertTrue(results.all { it.score > 0.35f })
    }

    @Test
    fun `searchTopK filters by mediaType and isolates mismatched embedding blob dimensions`() = runTest {
        val dao = mockk<IndexedItemDao>()
        val matchingDoc = entity(10, MediaType.DOCUMENT_CHUNK, floatArrayOf(1f, 0f, 0f, 0f), "Contract")
        // Simulate a corrupted/mismatched blob length (2 floats instead of 4)
        val mismatchedDimEntity = matchingDoc.copy(
            id = 11,
            embeddingBlob = VectorConverters.floatArrayToByteArray(floatArrayOf(1f, 0f)),
        )
        coEvery {
            dao.getByDimensionAndTypes(4, listOf(MediaType.DOCUMENT_CHUNK))
        } returns listOf(matchingDoc, mismatchedDimEntity)

        val repo = VectorStoreRepository(dao, DatabaseSizeProvider { 2048L })
        val query = VectorMath.l2Normalize(floatArrayOf(1f, 0f, 0f, 0f))

        val results = repo.searchTopK(
            queryVector = query,
            embeddingDim = 4,
            mediaTypes = setOf(MediaType.DOCUMENT_CHUNK),
            topK = 5,
            minScore = 0.35f,
        )

        assertEquals(1, results.size)
        assertEquals(10L, results[0].item.id)
        assertEquals(MediaType.DOCUMENT_CHUNK, results[0].item.mediaType)
    }
}
