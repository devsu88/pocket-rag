package com.pocketrag.app.ingestion

data class DocumentChunk(
    val text: String,
    val pageNumber: Int?,
    val chunkIndex: Int,
)

/**
 * Splits extracted document text into semantic chunks of approximately 400–500 tokens
 * (~350–400 words) with 10–15% overlap, preferring paragraph and sentence boundaries
 * while preserving 1-indexed page numbers.
 */
object TextChunker {

    const val DEFAULT_TARGET_WORDS = 360 // ~450 tokens at ~1.25 tokens/word
    const val DEFAULT_OVERLAP_WORDS = 48 // ~13.3% overlap

    fun chunkPages(
        pages: List<Pair<Int?, String>>,
        targetWords: Int = DEFAULT_TARGET_WORDS,
        overlapWords: Int = DEFAULT_OVERLAP_WORDS,
    ): List<DocumentChunk> {
        require(targetWords > 0) { "targetWords must be > 0" }
        require(overlapWords in 0 until targetWords) {
            "overlapWords ($overlapWords) must be in 0 until targetWords ($targetWords)"
        }

        val allChunks = mutableListOf<DocumentChunk>()
        var globalIndex = 0

        for ((pageNumber, rawText) in pages) {
            val cleaned = normalizeWhitespace(rawText)
            if (cleaned.isEmpty()) continue

            val pageChunks = chunkSingleText(cleaned, targetWords, overlapWords)
            for (chunkText in pageChunks) {
                allChunks.add(
                    DocumentChunk(
                        text = chunkText,
                        pageNumber = pageNumber,
                        chunkIndex = globalIndex++,
                    ),
                )
            }
        }
        return allChunks
    }

    fun chunkSingleText(
        text: String,
        targetWords: Int = DEFAULT_TARGET_WORDS,
        overlapWords: Int = DEFAULT_OVERLAP_WORDS,
    ): List<String> {
        val cleaned = normalizeWhitespace(text)
        if (cleaned.isEmpty()) return emptyList()

        val words = cleaned.split(' ').filter { it.isNotBlank() }
        if (words.size <= targetWords) {
            return listOf(words.joinToString(" "))
        }

        val chunks = mutableListOf<String>()
        var start = 0
        val minStep = (targetWords - overlapWords).coerceAtLeast(1)

        while (start < words.size) {
            val idealEnd = (start + targetWords).coerceAtMost(words.size)
            val end = if (idealEnd < words.size) {
                findSentenceBoundary(words, start, idealEnd) ?: idealEnd
            } else {
                idealEnd
            }

            val chunk = words.subList(start, end).joinToString(" ").trim()
            if (chunk.isNotEmpty()) {
                chunks.add(chunk)
            }

            if (end >= words.size) break
            val nextStart = (end - overlapWords).coerceAtLeast(start + 1)
            start = if (nextStart > start + minStep) start + minStep else nextStart
        }
        return chunks
    }

    private fun findSentenceBoundary(words: List<String>, start: Int, idealEnd: Int): Int? {
        val searchFloor = (start + ((idealEnd - start) * 0.75f).toInt()).coerceAtLeast(start + 1)
        for (i in idealEnd downTo searchFloor) {
            val w = words[i - 1]
            if (w.endsWith('.') || w.endsWith('!') || w.endsWith('?') || w.endsWith('\n')) {
                return i
            }
        }
        return null
    }

    private fun normalizeWhitespace(raw: String): String =
        raw.replace("\r\n", "\n")
            .replace(Regex("[ \\t\\f]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .replace('\n', ' ')
            .replace(Regex(" {2,}"), " ")
            .trim()
}
