package com.pocketrag.app.domain.math

import com.pocketrag.app.data.local.entity.MediaType
import java.util.Locale

/**
 * Pure, deterministic lexical + semantic hybrid scorer.
 *
 * Semantic embeddings excel at conceptual queries ("beach photos", "dinner receipt"),
 * while exact identifiers (invoice numbers, IBANs, tax IDs, filenames, dates) benefit
 * from lexical matching over title, OCR text, document chunks, and folder names.
 *
 * Uses token-boundary matching for regular words (avoiding false positives like `"hot"` matching
 * `"photo"` or `"in"` matching synthetic `"Photo in Camera"` placeholders), and allows
 * substring matching for structured identifiers containing digits or `-`/`_` (e.g., `INV-2026-042`).
 */
object HybridScorer {

    const val MAX_LEXICAL_BOOST = 0.35f
    const val STRONG_LEXICAL_ADMISSION_THRESHOLD = 0.70f

    private val tokenSplitRegex = Regex("[^\\p{L}\\p{N}\\-_]+")
    private val fileExtensionRegex = Regex("\\.[a-z0-9]{2,5}$")

    fun extractQueryTokens(rawQuery: String): List<String> =
        rawQuery.trim()
            .lowercase(Locale.ROOT)
            .split(tokenSplitRegex)
            .map { it.trim('-', '_') }
            .filter { it.length >= 2 }
            .distinct()

    private fun extractFieldTokens(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(tokenSplitRegex)
            .map { it.trim('-', '_') }
            .filter { it.length >= 2 }
            .toSet()

    private fun isStructuredIdentifier(token: String): Boolean =
        token.any { it.isDigit() } || token.contains('-') || token.contains('_')

    private fun matchesToken(
        queryToken: String,
        fieldTokens: Set<String>,
        fieldLower: String,
    ): Boolean {
        if (queryToken in fieldTokens) return true
        // Allow prefix/substring matches only for structured codes/IDs (e.g., INV-2026, IBAN)
        // or long stems (>= 6 chars) so short words like "hot" or "in" never falsely match.
        if (isStructuredIdentifier(queryToken) && queryToken.length >= 3) {
            return fieldLower.contains(queryToken)
        }
        if (queryToken.length >= 6) {
            return fieldTokens.any { it.startsWith(queryToken) }
        }
        return false
    }

    private fun containsWholePhrase(textLower: String, phraseLower: String): Boolean {
        var idx = textLower.indexOf(phraseLower)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !textLower[idx - 1].isLetterOrDigit()
            val end = idx + phraseLower.length
            val afterOk = end >= textLower.length || !textLower[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            idx = textLower.indexOf(phraseLower, startIndex = idx + 1)
        }
        return false
    }

    /**
     * Returns a lexical match score in `[0.0, 1.0]` combining whole-phrase hits and
     * token-boundary coverage across title (without file extension), real OCR/document content
     * (excluding synthetic `"Photo in <bucket>"` placeholders on [MediaType.IMAGE]), and folder.
     */
    fun computeLexicalScore(
        rawQuery: String,
        title: String,
        contentSnippet: String,
        folderBucket: String = "",
        mediaType: MediaType = MediaType.DOCUMENT_CHUNK,
    ): Float {
        val normalizedQuery = rawQuery.trim().lowercase(Locale.ROOT)
        if (normalizedQuery.length < 2) return 0f

        val tokens = extractQueryTokens(normalizedQuery)
        if (tokens.isEmpty()) return 0f

        val titleLower = title.lowercase(Locale.ROOT).replace(fileExtensionRegex, "")
        // Never match synthetic "Photo in Camera" placeholder snippets for plain photos.
        val snippetLower = if (mediaType == MediaType.IMAGE) {
            ""
        } else {
            contentSnippet.lowercase(Locale.ROOT)
        }
        val folderLower = if (mediaType == MediaType.IMAGE) {
            ""
        } else {
            folderBucket.lowercase(Locale.ROOT)
        }

        val titleTokens = extractFieldTokens(titleLower)
        val snippetTokens = extractFieldTokens(snippetLower)
        val folderTokens = extractFieldTokens(folderLower)

        val exactPhraseInTitle = containsWholePhrase(titleLower, normalizedQuery)
        val exactPhraseInContent = snippetLower.isNotEmpty() && containsWholePhrase(snippetLower, normalizedQuery)

        var matchedTokens = 0
        var titleMatchedTokens = 0
        for (token in tokens) {
            val inTitle = matchesToken(token, titleTokens, titleLower)
            if (inTitle) titleMatchedTokens++
            val inSnippet = snippetLower.isNotEmpty() && matchesToken(token, snippetTokens, snippetLower)
            val inFolder = folderLower.isNotEmpty() && matchesToken(token, folderTokens, folderLower)
            if (inTitle || inSnippet || inFolder) {
                matchedTokens++
            }
        }
        if (matchedTokens == 0) return 0f

        val coverage = matchedTokens.toFloat() / tokens.size.toFloat()
        val titleCoverage = titleMatchedTokens.toFloat() / tokens.size.toFloat()

        var score = coverage * 0.65f + titleCoverage * 0.20f
        if (exactPhraseInTitle) {
            score += 0.35f
        } else if (exactPhraseInContent) {
            score += 0.25f
        }
        return score.coerceIn(0f, 1f)
    }

    /**
     * Combines cosine/dot-product [semanticScore] with [lexicalScore] using a bounded boost.
     */
    fun combine(semanticScore: Float, lexicalScore: Float): Float {
        val safeSemantic = semanticScore.coerceAtLeast(0f)
        val safeLexical = lexicalScore.coerceIn(0f, 1f)
        return (safeSemantic + safeLexical * MAX_LEXICAL_BOOST).coerceAtMost(1f)
    }

    /**
     * Admits an item when its combined score exceeds [minScore], OR when it has a strong
     * exact lexical match (e.g., exact invoice number or filename) even if semantic score is lower.
     */
    fun shouldInclude(
        semanticScore: Float,
        lexicalScore: Float,
        minScore: Float,
    ): Boolean {
        if (lexicalScore >= STRONG_LEXICAL_ADMISSION_THRESHOLD) return true
        return combine(semanticScore, lexicalScore) > minScore
    }
}
