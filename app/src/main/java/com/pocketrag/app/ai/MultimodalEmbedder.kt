package com.pocketrag.app.ai

import android.graphics.Bitmap
import com.pocketrag.app.domain.math.VectorMath
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Generates Matryoshka-truncated, L2-normalized multimodal embeddings via EmbeddingGemma 2,
 * using asymmetric task prefixes for text indexing vs. user search queries and resized
 * bitmaps for visual inputs.
 */
@Singleton
class MultimodalEmbedder @Inject constructor(
    private val modelManager: ModelManager,
) {
    companion object {
        const val DEFAULT_MAX_IMAGE_EDGE_PX = 512
        private const val JPEG_QUALITY = 85

        /**
         * Official EmbeddingGemma 2 document indexing prefix with title & text context.
         */
        fun formatDocumentPrompt(title: String, content: String): String {
            val cleanTitle = title.trim().ifEmpty { "Untitled" }
            val cleanContent = content.trim()
            return "task: search result | title: $cleanTitle | text: $cleanContent"
        }

        /**
         * Official EmbeddingGemma 2 user search query prefix.
         */
        fun formatQueryPrompt(query: String): String =
            "task: search query | text: ${query.trim()}"
    }

    suspend fun embedQuery(query: String, targetDim: Int): FloatArray {
        val formatted = formatQueryPrompt(query)
        val raw = modelManager.withEmbeddingEngine { engine ->
            engine.computeTextEmbedding(formatted)
        }
        return VectorMath.truncateAndNormalize(raw, targetDim)
    }

    suspend fun embedDocument(title: String, content: String, targetDim: Int): FloatArray {
        val formatted = formatDocumentPrompt(title, content)
        val raw = modelManager.withEmbeddingEngine { engine ->
            engine.computeTextEmbedding(formatted)
        }
        return VectorMath.truncateAndNormalize(raw, targetDim)
    }

    suspend fun embedImageBytes(imageBytes: ByteArray, targetDim: Int): FloatArray {
        val raw = modelManager.withEmbeddingEngine { engine ->
            engine.computeImageEmbedding(imageBytes)
        }
        return VectorMath.truncateAndNormalize(raw, targetDim)
    }

    /**
     * Downscales [bitmap] so its longest edge does not exceed [maxEdgePx], compresses to
     * JPEG bytes in memory, recycles any intermediate scaled bitmap, and computes an
     * L2-normalized Matryoshka vector. Does not recycle the caller's [bitmap].
     */
    suspend fun embedBitmap(
        bitmap: Bitmap,
        targetDim: Int,
        maxEdgePx: Int = DEFAULT_MAX_IMAGE_EDGE_PX,
    ): FloatArray {
        val jpegBytes = encodeDownscaledJpeg(bitmap, maxEdgePx)
        return embedImageBytes(jpegBytes, targetDim)
    }

    fun encodeDownscaledJpeg(
        bitmap: Bitmap,
        maxEdgePx: Int = DEFAULT_MAX_IMAGE_EDGE_PX,
    ): ByteArray {
        val longestEdge = max(bitmap.width, bitmap.height)
        val scaledBitmap = if (longestEdge > maxEdgePx && longestEdge > 0) {
            val scale = maxEdgePx.toFloat() / longestEdge.toFloat()
            val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        } else {
            bitmap
        }
        return try {
            ByteArrayOutputStream().use { baos ->
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                baos.toByteArray()
            }
        } finally {
            if (scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                scaledBitmap.recycle()
            }
        }
    }
}
