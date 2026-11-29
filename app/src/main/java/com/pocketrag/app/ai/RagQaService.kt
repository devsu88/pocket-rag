package com.pocketrag.app.ai

import android.net.Uri
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RagStreamEvent {
    data class Preparing(val statusMessage: String) : RagStreamEvent
    data class Token(val delta: String) : RagStreamEvent
    data class Completed(
        val fullText: String,
        val sources: List<CitationSource>,
    ) : RagStreamEvent

    data class Error(val message: String) : RagStreamEvent
}

/**
 * Local multimodal RAG Q&A orchestrator powered by Gemma 4 E2B.
 *
 * Acquires the generative engine exclusively through [ModelManager.withGenerativeEngine],
 * which deterministically unloads EmbeddingGemma 2 before initializing Gemma 4 E2B so the
 * two models never coexist in RAM on 8 GB devices.
 */
@Singleton
class RagQaService @Inject constructor(
    private val modelManager: ModelManager,
    private val extractor: DocumentAndMediaExtractor,
    private val embedder: MultimodalEmbedder,
) {
    companion object {
        private const val MAX_CONTEXT_IMAGES = 5
        private const val MAX_IMAGE_EDGE_PX = 512

        private const val SYSTEM_INSTRUCTION =
            "You are PocketRAG, a private offline assistant answering questions strictly from " +
                "the user's local photos, screenshots, and documents provided in this prompt. " +
                "Cite every fact inline using the exact source tags provided (for example [Doc 1] " +
                "or [Photo 2]). If the provided local items do not contain enough information, " +
                "state that clearly without inventing details. Keep answers concise and helpful."
    }

    fun askQuestion(
        question: String,
        contextItems: List<IndexedItemEntity>,
    ): Flow<RagStreamEvent> = flow {
        val trimmedQuestion = question.trim()
        if (trimmedQuestion.isEmpty()) {
            emit(RagStreamEvent.Error("Enter a question to ask PocketRAG."))
            return@flow
        }
        if (contextItems.isEmpty()) {
            emit(RagStreamEvent.Error("Select at least one photo or document as context."))
            return@flow
        }

        val sources = CitationParser.assignSources(contextItems)

        try {
            emit(RagStreamEvent.Preparing("Preparing local context & thumbnails..."))
            val thumbnails = loadImageThumbnails(sources)
            val promptText = buildGroundedPrompt(trimmedQuestion, sources, thumbnails.ordinalByItemId)

            emit(RagStreamEvent.Preparing("Unloading embedder & loading Gemma 4 E2B..."))
            val fullTextBuilder = StringBuilder()

            modelManager.withGenerativeEngine { engine ->
                engine.streamResponse(
                    systemInstruction = SYSTEM_INSTRUCTION,
                    promptText = promptText,
                    imagePayloads = thumbnails.payloads,
                ).collect { delta ->
                    fullTextBuilder.append(delta)
                    emit(RagStreamEvent.Token(delta))
                }
            }

            emit(RagStreamEvent.Completed(fullTextBuilder.toString(), sources))
        } catch (ce: CancellationException) {
            throw ce
        } catch (notInstalled: ModelNotInstalledException) {
            emit(RagStreamEvent.Error(notInstalled.message ?: "Gemma 4 E2B model is not installed."))
        } catch (t: Throwable) {
            emit(RagStreamEvent.Error(t.message ?: "Failed to generate an answer with Gemma 4 E2B."))
        }
    }.flowOn(Dispatchers.Default)

    private data class LoadedThumbnails(
        val payloads: List<ByteArray>,
        val ordinalByItemId: Map<Long, Int>,
    )

    private suspend fun loadImageThumbnails(sources: List<CitationSource>): LoadedThumbnails {
        val payloads = mutableListOf<ByteArray>()
        val ordinalByItemId = linkedMapOf<Long, Int>()
        for (source in sources) {
            if (payloads.size >= MAX_CONTEXT_IMAGES) break
            if (source.item.mediaType == MediaType.DOCUMENT_CHUNK) continue
            val uri = runCatching { Uri.parse(source.item.sourceUri) }.getOrNull() ?: continue
            val bitmap = extractor.loadDownscaledBitmap(uri, MAX_IMAGE_EDGE_PX) ?: continue
            try {
                payloads.add(embedder.encodeDownscaledJpeg(bitmap, MAX_IMAGE_EDGE_PX))
                ordinalByItemId[source.item.id] = payloads.size
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
        return LoadedThumbnails(payloads = payloads, ordinalByItemId = ordinalByItemId)
    }

    internal fun buildGroundedPrompt(
        question: String,
        sources: List<CitationSource>,
        imageOrdinalByItemId: Map<Long, Int> = emptyMap(),
    ): String = buildString {
        appendLine("Local context sources:")
        for (source in sources) {
            val item = source.item
            val imageTag = imageOrdinalByItemId[item.id]?.let { " (Image #$it)" } ?: ""
            when (item.mediaType) {
                MediaType.DOCUMENT_CHUNK -> {
                    val pageNote = item.pageNumber?.let { " (Page $it)" } ?: ""
                    appendLine("${source.tag} Document: \"${item.title}\"$pageNote")
                    appendLine("Excerpt: ${item.contentSnippet}")
                }

                MediaType.SCREENSHOT_OCR -> {
                    appendLine("${source.tag} Screenshot/Receipt$imageTag: \"${item.title}\"")
                    appendLine("Detected OCR text: ${item.contentSnippet}")
                }

                MediaType.IMAGE -> {
                    appendLine("${source.tag} Photo$imageTag: \"${item.title}\" in folder \"${item.folderBucket}\"")
                }
            }
            appendLine()
        }
        appendLine("User question: $question")
        append("Answer clearly and cite the matching [Doc N] / [Photo N] tags:")
    }
}
