package com.pocketrag.app.ui.rag

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.pocketrag.app.ai.CitationParser
import com.pocketrag.app.ai.CitationSource

internal data class StyledRange(
    val start: Int,
    val end: Int,
    val kind: Kind,
) {
    enum class Kind {
        HEADING,
        BOLD,
        ITALIC,
        CODE,
    }
}

internal data class ParsedMarkdownResult(
    val plainText: String,
    val styles: List<StyledRange>,
)

/**
 * Lightweight, zero-dependency Markdown formatter tailored for on-device Gemma 4 E2B responses.
 *
 * Normalizes line endings, strips Markdown syntax markers (`#`, `***`, `**`, `*`, `` ` ``,
 * bullet prefixes) into clean plain text with exact character offsets so clickable `[Photo N]` /
 * `[Doc N]` citations stay aligned, while preserving literal asterisks inside math/receipts
 * such as `2*10.00 and 3*5.00`.
 */
object MarkdownCitationFormatter {

    private val headingRegex = Regex("^#{1,3}\\s+(.*)$")
    private val bulletRegex = Regex("^(\\s*)[*\\-]\\s+(.*)$")

    internal fun parseMarkdown(markdown: String): ParsedMarkdownResult {
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n")
        val out = StringBuilder(normalized.length)
        val styles = mutableListOf<StyledRange>()
        val lines = normalized.split("\n")

        lines.forEachIndexed { lineIndex, rawLine ->
            if (lineIndex > 0) out.append('\n')

            val headingMatch = headingRegex.matchEntire(rawLine)
            if (headingMatch != null) {
                val start = out.length
                appendInline(headingMatch.groupValues[1], out, styles)
                val end = out.length
                if (end > start) {
                    styles.add(StyledRange(start, end, StyledRange.Kind.HEADING))
                }
                return@forEachIndexed
            }

            val bulletMatch = bulletRegex.matchEntire(rawLine)
            if (bulletMatch != null) {
                val indent = bulletMatch.groupValues[1]
                out.append(indent).append("• ")
                appendInline(bulletMatch.groupValues[2], out, styles)
                return@forEachIndexed
            }

            appendInline(rawLine, out, styles)
        }

        return ParsedMarkdownResult(plainText = out.toString(), styles = styles)
    }

    private fun appendInline(
        text: String,
        out: StringBuilder,
        styles: MutableList<StyledRange>,
    ) {
        var i = 0
        val n = text.length
        while (i < n) {
            // Bold + Italic: ***text***
            if (i + 2 < n && text[i] == '*' && text[i + 1] == '*' && text[i + 2] == '*') {
                val close = text.indexOf("***", startIndex = i + 3)
                if (close > i + 3) {
                    val start = out.length
                    appendInline(text.substring(i + 3, close), out, styles)
                    val end = out.length
                    if (end > start) {
                        styles.add(StyledRange(start, end, StyledRange.Kind.BOLD))
                        styles.add(StyledRange(start, end, StyledRange.Kind.ITALIC))
                    }
                    i = close + 3
                    continue
                }
            }

            // Bold: **text**
            if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
                val close = text.indexOf("**", startIndex = i + 2)
                if (close > i + 2) {
                    val start = out.length
                    appendInline(text.substring(i + 2, close), out, styles)
                    val end = out.length
                    if (end > start) styles.add(StyledRange(start, end, StyledRange.Kind.BOLD))
                    i = close + 2
                    continue
                }
            }

            // Inline code: `code`
            if (text[i] == '`') {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1) {
                    val start = out.length
                    out.append(text, i + 1, close)
                    val end = out.length
                    if (end > start) styles.add(StyledRange(start, end, StyledRange.Kind.CODE))
                    i = close + 1
                    continue
                }
            }

            // Italic: *text* (require non-alphanumeric outer boundaries so receipt math like
            // "2*10.00 and 3*5.00" is never corrupted)
            val beforeNotWord = (i == 0 || !text[i - 1].isLetterOrDigit())
            if (text[i] == '*' && beforeNotWord && i + 1 < n && !text[i + 1].isWhitespace() && text[i + 1] != '*') {
                val close = text.indexOf('*', startIndex = i + 1)
                val afterNotWord = close > 0 && (close + 1 == n || !text[close + 1].isLetterOrDigit())
                if (close > i + 1 && !text[close - 1].isWhitespace() && afterNotWord) {
                    val start = out.length
                    appendInline(text.substring(i + 1, close), out, styles)
                    val end = out.length
                    if (end > start) styles.add(StyledRange(start, end, StyledRange.Kind.ITALIC))
                    i = close + 1
                    continue
                }
            }

            out.append(text[i])
            i++
        }
    }

    fun format(
        markdown: String,
        sources: List<CitationSource>,
        primaryColor: Color,
        citationBgColor: Color,
        codeBgColor: Color,
        onSourceClick: (CitationSource) -> Unit,
    ): AnnotatedString {
        val parsed = parseMarkdown(markdown)
        val citations = CitationParser.parseCitations(parsed.plainText, sources)

        return buildAnnotatedString {
            append(parsed.plainText)

            for (range in parsed.styles) {
                val spanStyle = when (range.kind) {
                    StyledRange.Kind.HEADING -> SpanStyle(
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    StyledRange.Kind.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
                    StyledRange.Kind.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
                    StyledRange.Kind.CODE -> SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBgColor,
                    )
                }
                addStyle(spanStyle, range.start, range.end)
            }

            for (span in citations) {
                addLink(
                    clickable = LinkAnnotation.Clickable(
                        tag = span.tag,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = primaryColor,
                                background = citationBgColor,
                                fontWeight = FontWeight.SemiBold,
                                textDecoration = TextDecoration.Underline,
                            ),
                        ),
                        linkInteractionListener = { onSourceClick(span.source) },
                    ),
                    start = span.start,
                    end = span.endExclusive,
                )
            }
        }
    }
}
