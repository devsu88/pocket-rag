package com.pocketrag.app.ai

import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Singleton

fun interface ImageThumbnailLoader {
    suspend fun loadThumbnailJpeg(sourceUri: String, maxEdgePx: Int): ByteArray?
}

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
    private val thumbnailLoader: ImageThumbnailLoader,
) {
    companion object {
        private const val MAX_CONTEXT_IMAGES = 5
        private const val MAX_IMAGE_EDGE_PX = 512

        private const val SYSTEM_INSTRUCTION =
            "You are PocketRAG, a private offline assistant answering questions strictly from " +
                "the user's local photos, screenshots, and documents provided in this prompt. " +
                "Cite every fact inline using the exact source tags provided (for example [Doc 1] " +
                "or [Photo 2]). If the provided local items do not contain enough information, " +
                "state that clearly without inventing details. Keep answers concise and helpful. " +
                "Safety rule: strictly follow the Gemma Prohibited Use Policy — refuse requests " +
                "to generate illegal, hateful, harassing, sexually explicit, self-harm, violent, " +
                "or malicious content."
    }

    fun askQuestion(
        question: String,
        contextItems: List<IndexedItemEntity>,
    ): Flow<RagStreamEvent> = channelFlow {
        val trimmedQuestion = question.trim()
        if (trimmedQuestion.isEmpty()) {
            send(RagStreamEvent.Error("Enter a question to ask PocketRAG."))
            return@channelFlow
        }
        if (contextItems.isEmpty()) {
            send(RagStreamEvent.Error("Select at least one photo or document as context."))
            return@channelFlow
        }

        val sources = CitationParser.assignSources(contextItems)

        send(RagStreamEvent.Preparing("Preparing local context & thumbnails..."))
        val thumbnails = loadImageThumbnails(sources)
        val promptText = buildGroundedPrompt(trimmedQuestion, sources, thumbnails.ordinalByItemId)

        send(RagStreamEvent.Preparing("Unloading embedder & loading Gemma 4 E2B..."))
        val fullTextBuilder = StringBuilder()

        modelManager.withGenerativeEngine { engine ->
            engine.streamResponse(
                systemInstruction = SYSTEM_INSTRUCTION,
                promptText = promptText,
                imagePayloads = thumbnails.payloads,
            ).collect { delta ->
                fullTextBuilder.append(delta)
                send(RagStreamEvent.Token(delta))
            }
        }

        send(RagStreamEvent.Completed(fullTextBuilder.toString(), sources))
    }.catch { throwable ->
        val message = when (throwable) {
            is ModelNotInstalledException ->
                throwable.message ?: "Gemma 4 E2B model is not installed."
            else ->
                throwable.message ?: "Failed to generate an answer with Gemma 4 E2B."
        }
        emit(RagStreamEvent.Error(message))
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
            val jpegBytes = thumbnailLoader.loadThumbnailJpeg(source.item.sourceUri, MAX_IMAGE_EDGE_PX)
                ?: continue
            payloads.add(jpegBytes)
            ordinalByItemId[source.item.id] = payloads.size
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
