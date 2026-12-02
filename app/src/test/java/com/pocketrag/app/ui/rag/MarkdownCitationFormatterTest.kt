package com.pocketrag.app.ui.rag

import androidx.compose.ui.graphics.Color
import com.pocketrag.app.ai.CitationParser
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownCitationFormatterTest {

    private fun dummyItem(id: Long, type: MediaType, title: String) = IndexedItemEntity(
        id = id,
        sourceUri = "content://media/$id",
        chunkIndex = 0,
        folderBucket = "Camera",
        mediaType = type,
        title = title,
        contentSnippet = "Snippet",
        pageNumber = null,
        timestamp = 1_700_000_000_000L,
        embeddingDim = 4,
        embeddingBlob = ByteArray(16),
    )

    @Test
    fun `parseMarkdown strips markers and converts bullets cleanly`() {
        val md = "## Summary\r\n* **Sunset beach** shown in [Photo 1]\r\n- See *receipt* `INV-42` and ***urgent*** in [Doc 1]"

        val parsed = MarkdownCitationFormatter.parseMarkdown(md)
        assertFalse(parsed.plainText.contains("**"))
        assertFalse(parsed.plainText.contains("##"))
        assertFalse(parsed.plainText.contains('\r'))
        assertTrue(parsed.plainText.contains("• Sunset beach shown in [Photo 1]"))
        assertTrue(parsed.plainText.contains("• See receipt INV-42 and urgent in [Doc 1]"))
        assertTrue(parsed.styles.any { it.kind == StyledRange.Kind.HEADING })
        assertTrue(parsed.styles.any { it.kind == StyledRange.Kind.BOLD })
        assertTrue(parsed.styles.any { it.kind == StyledRange.Kind.ITALIC })
        assertTrue(parsed.styles.any { it.kind == StyledRange.Kind.CODE })
    }

    @Test
    fun `parseMarkdown preserves receipt multiplication asterisks between digits`() {
        val receipt = "Items: Qty 2*10.00 and 3*5.00 = 35.00"
        val parsed = MarkdownCitationFormatter.parseMarkdown(receipt)
        assertEquals(receipt, parsed.plainText)
        assertTrue(parsed.styles.isEmpty())
    }

    @Test
    fun `format preserves clickable citation spans aligned after Markdown stripping`() {
        val sources = CitationParser.assignSources(
            listOf(
                dummyItem(1, MediaType.IMAGE, "beach.jpg"),
                dummyItem(2, MediaType.DOCUMENT_CHUNK, "invoice.pdf"),
            ),
        )
        val md = "* **Beach** scene [Photo 1] and total in [Doc 1]."

        val annotated = MarkdownCitationFormatter.format(
            markdown = md,
            sources = sources,
            primaryColor = Color.Blue,
            citationBgColor = Color.Cyan,
            codeBgColor = Color.LightGray,
            onSourceClick = {},
        )

        assertEquals("• Beach scene [Photo 1] and total in [Doc 1].", annotated.text)
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(2, links.size)
        assertEquals("[Photo 1]", annotated.text.substring(links[0].start, links[0].end))
        assertEquals("[Doc 1]", annotated.text.substring(links[1].start, links[1].end))
    }
}
