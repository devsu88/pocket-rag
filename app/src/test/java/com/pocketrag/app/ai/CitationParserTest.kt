package com.pocketrag.app.ai

import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import org.junit.Assert.assertEquals
import org.junit.Test

class CitationParserTest {

    private fun stubEntity(id: Long, type: MediaType, title: String) = IndexedItemEntity(
        id = id,
        sourceUri = "content://pocketrag/$id",
        chunkIndex = 0,
        folderBucket = "Folder",
        mediaType = type,
        title = title,
        contentSnippet = "Sample snippet",
        pageNumber = if (type == MediaType.DOCUMENT_CHUNK) 2 else null,
        timestamp = 1_700_000_000_000L,
        embeddingDim = 256,
        embeddingBlob = ByteArray(0),
    )

    @Test
    fun `assignSources numbers docs and photos independently and parseCitations extracts clickable spans`() {
        val doc1 = stubEntity(10, MediaType.DOCUMENT_CHUNK, "Contract.pdf")
        val photo1 = stubEntity(20, MediaType.IMAGE, "Beach.jpg")
        val photo2 = stubEntity(30, MediaType.SCREENSHOT_OCR, "Receipt.png")

        val sources = CitationParser.assignSources(listOf(doc1, photo1, photo2))
        assertEquals(listOf("[Doc 1]", "[Photo 1]", "[Photo 2]"), sources.map { it.tag })

        val answer = "The signed total is $42.50 in [Photo 2] and matches [Doc 1]. Unknown [Doc 9] ignored."
        val spans = CitationParser.parseCitations(answer, sources)

        assertEquals(2, spans.size)
        assertEquals("[Photo 2]", spans[0].tag)
        assertEquals(30L, spans[0].source.item.id)
        assertEquals("[Photo 2]", answer.substring(spans[0].start, spans[0].endExclusive))

        assertEquals("[Doc 1]", spans[1].tag)
        assertEquals(10L, spans[1].source.item.id)
        assertEquals("[Doc 1]", answer.substring(spans[1].start, spans[1].endExclusive))
    }

    @Test
    fun `formatDocumentPrompt and formatQueryPrompt follow EmbeddingGemma 2 asymmetric format`() {
        assertEquals(
            "task: search result | title: Invoice | text: Paid in full",
            MultimodalEmbedder.formatDocumentPrompt("  Invoice ", " Paid in full "),
        )
        assertEquals(
            "task: search query | text: coffee receipts",
            MultimodalEmbedder.formatQueryPrompt("  coffee receipts  "),
        )
    }
}
