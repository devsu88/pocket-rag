package com.pocketrag.app.ingestion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerTest {

    @Test
    fun `chunkPages produces overlapping chunks preserving page numbers`() {
        val page1 = (1..800).joinToString(" ") { "p1word$it" }
        val page2 = (1..420).joinToString(" ") { "p2word$it" }

        val chunks = TextChunker.chunkPages(
            pages = listOf(1 to page1, 2 to page2),
            targetWords = 360,
            overlapWords = 48,
        )

        val page1Chunks = chunks.filter { it.pageNumber == 1 }
        val page2Chunks = chunks.filter { it.pageNumber == 2 }

        assertTrue("Expected >= 3 chunks for 800-word page 1", page1Chunks.size >= 3)
        assertTrue("Expected >= 2 chunks for 420-word page 2", page2Chunks.size >= 2)

        // Verify consecutive chunks overlap by approximately 48 words
        val firstWords = page1Chunks[0].text.split(" ")
        val secondWords = page1Chunks[1].text.split(" ")
        val tailOfFirst = firstWords.takeLast(48)
        val headOfSecond = secondWords.take(48)
        assertEquals(tailOfFirst, headOfSecond)

        // Verify monotonic global chunk indices
        assertEquals(chunks.indices.toList(), chunks.map { it.chunkIndex })
    }

    @Test
    fun `chunkPages skips empty and whitespace-only pages`() {
        val chunks = TextChunker.chunkPages(
            pages = listOf(1 to "   \n\t  ", 2 to "Hello offline world."),
        )
        assertEquals(1, chunks.size)
        assertEquals(2, chunks[0].pageNumber)
        assertEquals("Hello offline world.", chunks[0].text)
    }
}
