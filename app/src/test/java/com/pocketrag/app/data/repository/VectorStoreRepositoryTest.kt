package com.pocketrag.app.data.repository

import com.pocketrag.app.data.local.converter.VectorConverters
import com.pocketrag.app.data.local.dao.IndexedItemDao
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.domain.math.VectorMath
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
        snippet: String = "Snippet $id",
        sourceUri: String = "content://media/$id",
    ): IndexedItemEntity {
        val norm = VectorMath.l2Normalize(vector)
        return IndexedItemEntity(
            id = id,
            sourceUri = sourceUri,
            chunkIndex = 0,
            folderBucket = "Camera",
            mediaType = mediaType,
            title = title,
            contentSnippet = snippet,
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

    @Test
    fun `hybrid searchTopK admits exact lexical invoice match even with low semantic score`() = runTest {
        val dao = mockk<IndexedItemDao>()
        val invoiceReceipt = entity(
            id = 20,
            mediaType = MediaType.SCREENSHOT_OCR,
            vector = floatArrayOf(0.25f, 0.968f, 0f, 0f),
            title = "Receipt_Dec.png",
            snippet = "Invoice INV-2026-991 Total 120 EUR",
        )
        val unrelated = entity(
            id = 21,
            mediaType = MediaType.IMAGE,
            vector = floatArrayOf(0.25f, 0.968f, 0f, 0f),
            title = "Beach.jpg",
            snippet = "Photo in Camera",
        )
        coEvery { dao.getAllByDimension(4) } returns listOf(invoiceReceipt, unrelated)

        val repo = VectorStoreRepository(dao, DatabaseSizeProvider { 1024L })
        val query = VectorMath.l2Normalize(floatArrayOf(1f, 0f, 0f, 0f))

        val results = repo.searchTopK(
            queryVector = query,
            embeddingDim = 4,
            rawQuery = "INV-2026-991",
            minScore = 0.35f,
        )

        assertEquals(1, results.size)
        assertEquals(20L, results[0].item.id)
    }

    @Test
    fun `searchSimilar excludes seed item and duplicate sourceUri while ranking similar photos`() = runTest {
        val dao = mockk<IndexedItemDao>()
        val seed = entity(1, MediaType.IMAGE, floatArrayOf(1f, 0f, 0f, 0f), "Sunset 1", sourceUri = "content://media/1")
        val duplicateChunk = entity(2, MediaType.IMAGE, floatArrayOf(1f, 0f, 0f, 0f), "Sunset dup", sourceUri = "content://media/1")
        val verySimilar = entity(3, MediaType.IMAGE, floatArrayOf(0.95f, 0.31f, 0f, 0f), "Sunset 2")
        val moderatelySimilar = entity(4, MediaType.IMAGE, floatArrayOf(0.6f, 0.8f, 0f, 0f), "Beach")
        val unrelated = entity(5, MediaType.IMAGE, floatArrayOf(0f, 1f, 0f, 0f), "Whiteboard")
        coEvery { dao.getAllByDimension(4) } returns listOf(seed, duplicateChunk, verySimilar, moderatelySimilar, unrelated)

        val repo = VectorStoreRepository(dao, DatabaseSizeProvider { 1024L })
        val results = repo.searchSimilar(seedItem = seed, topK = 5, minScore = 0.35f)

        assertEquals(listOf(3L, 4L), results.map { it.item.id })
        assertTrue(results[0].score > results[1].score)
    }

    @Test
    fun `observeRecent deduplicates multiple chunks from the same document sourceUri`() = runTest {
        val dao = mockk<IndexedItemDao>()
        val docChunk0 = entity(1, MediaType.DOCUMENT_CHUNK, floatArrayOf(1f, 0f, 0f, 0f), "Report.pdf", sourceUri = "content://docs/report.pdf")
            .copy(chunkIndex = 0, pageNumber = 1)
        val docChunk1 = entity(2, MediaType.DOCUMENT_CHUNK, floatArrayOf(1f, 0f, 0f, 0f), "Report.pdf", sourceUri = "content://docs/report.pdf")
            .copy(chunkIndex = 1, pageNumber = 2)
        val docChunk2 = entity(3, MediaType.DOCUMENT_CHUNK, floatArrayOf(1f, 0f, 0f, 0f), "Report.pdf", sourceUri = "content://docs/report.pdf")
            .copy(chunkIndex = 2, pageNumber = 3)
        val photo = entity(4, MediaType.IMAGE, floatArrayOf(0f, 1f, 0f, 0f), "Beach.jpg", sourceUri = "content://media/4")

        every { dao.observeRecent(10) } returns flowOf(listOf(docChunk0, docChunk1, docChunk2, photo))

        val repo = VectorStoreRepository(dao, DatabaseSizeProvider { 1024L })
        val recent = repo.observeRecent(limit = 10).first()

        assertEquals(2, recent.size)
        assertEquals(listOf("content://docs/report.pdf", "content://media/4"), recent.map { it.sourceUri })
        assertEquals(0, recent[0].chunkIndex)
    }
}
