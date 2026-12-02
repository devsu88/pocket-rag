package com.pocketrag.app.domain.math

import com.pocketrag.app.data.local.entity.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridScorerTest {

    @Test
    fun `extractQueryTokens splits punctuation while preserving invoice codes`() {
        val tokens = HybridScorer.extractQueryTokens("Invoice INV-2026-042! a")
        assertEquals(listOf("invoice", "inv-2026-042"), tokens)
    }

    @Test
    fun `exact invoice number in OCR snippet yields strong lexical score and admission`() {
        val lexical = HybridScorer.computeLexicalScore(
            rawQuery = "INV-2026-042",
            title = "Screenshot_20261201.png",
            contentSnippet = "ACME Corp Receipt #INV-2026-042 Total EUR 48.00",
            mediaType = MediaType.SCREENSHOT_OCR,
        )
        assertTrue(
            "Expected strong lexical match, got $lexical",
            lexical >= HybridScorer.STRONG_LEXICAL_ADMISSION_THRESHOLD,
        )
        assertTrue(HybridScorer.shouldInclude(semanticScore = 0.20f, lexicalScore = lexical, minScore = 0.35f))
        assertTrue(HybridScorer.combine(0.20f, lexical) > 0.45f)
    }

    @Test
    fun `synthetic Photo in Camera snippet and file extensions never trigger false positives on IMAGE`() {
        val queries = listOf("photo", "camera", "hot", "in", "era", "jpg", "img")
        for (q in queries) {
            val lexical = HybridScorer.computeLexicalScore(
                rawQuery = q,
                title = "PXL_20261130_142211.jpg",
                contentSnippet = "Photo in Camera",
                folderBucket = "Camera",
                mediaType = MediaType.IMAGE,
            )
            assertEquals("Query '$q' should not lexically match plain photo metadata", 0f, lexical, 0.0001f)
            assertFalse(HybridScorer.shouldInclude(semanticScore = 0.20f, lexicalScore = lexical, minScore = 0.35f))
        }
    }

    @Test
    fun `unrelated content yields zero lexical score and stays excluded below semantic threshold`() {
        val lexical = HybridScorer.computeLexicalScore(
            rawQuery = "INV-2026-042",
            title = "IMG_beach.jpg",
            contentSnippet = "Photo in Camera",
            folderBucket = "Camera",
            mediaType = MediaType.IMAGE,
        )
        assertEquals(0f, lexical, 0.0001f)
        assertFalse(HybridScorer.shouldInclude(semanticScore = 0.20f, lexicalScore = lexical, minScore = 0.35f))
    }

    @Test
    fun `combine clamps total score to 1_0`() {
        assertEquals(1.0f, HybridScorer.combine(0.95f, 1.0f), 0.0001f)
    }
}
