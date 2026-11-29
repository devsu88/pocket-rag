package com.pocketrag.app.ai

import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType

data class CitationSource(
    val tag: String,
    val item: IndexedItemEntity,
)

data class CitationSpan(
    val start: Int,
    val endExclusive: Int,
    val tag: String,
    val source: CitationSource,
)

object CitationParser {

    private val CITATION_REGEX = Regex("""\[(Doc|Photo)\s+(\d+)]""", RegexOption.IGNORE_CASE)

    /**
     * Assigns stable citation tags (`[Doc 1]`, `[Photo 2]`, ...) matching the order of
     * selected context items.
     */
    fun assignSources(items: List<IndexedItemEntity>): List<CitationSource> {
        var docIdx = 1
        var photoIdx = 1
        return items.map { item ->
            val tag = when (item.mediaType) {
                MediaType.DOCUMENT_CHUNK -> "[Doc ${docIdx++}]"
                MediaType.IMAGE, MediaType.SCREENSHOT_OCR -> "[Photo ${photoIdx++}]"
            }
            CitationSource(tag = tag, item = item)
        }
    }

    /**
     * Finds all clickable citation spans in [text] that match an assigned [CitationSource].
     */
    fun parseCitations(text: String, sources: List<CitationSource>): List<CitationSpan> {
        if (text.isEmpty() || sources.isEmpty()) return emptyList()
        val lookup = sources.associateBy { it.tag.lowercase() }
        val spans = mutableListOf<CitationSpan>()
        for (match in CITATION_REGEX.findAll(text)) {
            val kind = match.groupValues[1].replaceFirstChar { it.uppercase() }
            val number = match.groupValues[2]
            val normalizedKey = "[$kind $number]".lowercase()
            val source = lookup[normalizedKey] ?: continue
            spans.add(
                CitationSpan(
                    start = match.range.first,
                    endExclusive = match.range.last + 1,
                    tag = source.tag,
                    source = source,
                ),
            )
        }
        return spans
    }
}
