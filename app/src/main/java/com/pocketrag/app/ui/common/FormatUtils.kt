package com.pocketrag.app.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.documentfile.provider.DocumentFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {

    private val shortDateFormatter = ThreadLocal.withInitial {
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.getDefault(), "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.getDefault(), "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.getDefault(), "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    fun formatShortDate(timestampMillis: Long): String {
        if (timestampMillis <= 0L) return ""
        return shortDateFormatter.get()?.format(Date(timestampMillis)).orEmpty()
    }

    fun formatScorePercent(score: Float): String {
        val pct = (score.coerceIn(0f, 1f) * 100f).toInt()
        return "$pct%"
    }

    fun resolveSafFolderName(context: Context, uriString: String): String {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return uriString
        val docName = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull()
        if (!docName.isNullOrBlank()) return docName
        return uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: uriString
    }

    fun highlightSnippet(
        snippet: String,
        query: String,
        highlightBg: Color,
        highlightFg: Color,
    ): AnnotatedString {
        val tokens = query.trim()
            .split(Regex("\\s+"))
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .distinct()

        if (tokens.isEmpty()) return AnnotatedString(snippet)

        val lower = snippet.lowercase()
        return buildAnnotatedString {
            append(snippet)
            for (token in tokens) {
                var idx = lower.indexOf(token)
                while (idx >= 0) {
                    addStyle(
                        style = SpanStyle(
                            background = highlightBg,
                            color = highlightFg,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        start = idx,
                        end = idx + token.length,
                    )
                    idx = lower.indexOf(token, startIndex = idx + token.length)
                }
            }
        }
    }

    fun openUriExternally(context: Context, uriString: String, mimeType: String? = null) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
        val resolvedMime = mimeType ?: context.contentResolver.getType(uri) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Open with")) }
    }

    fun shareUri(context: Context, uriString: String, title: String, mimeType: String? = null) {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
        val resolvedMime = mimeType ?: context.contentResolver.getType(uri) ?: "image/*"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share $title")) }
    }
}
