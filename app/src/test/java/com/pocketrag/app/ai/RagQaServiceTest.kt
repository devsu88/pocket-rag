package com.pocketrag.app.ai

import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RagQaServiceTest {

    private fun sampleItem(
        id: Long,
        mediaType: MediaType,
        title: String,
        snippet: String = "",
        pageNumber: Int? = null,
    ) = IndexedItemEntity(
        id = id,
        sourceUri = "content://media/external/images/media/$id",
        chunkIndex = 0,
        folderBucket = "Camera",
        mediaType = mediaType,
        title = title,
        contentSnippet = snippet,
        pageNumber = pageNumber,
        timestamp = 1_700_000_000L,
        embeddingDim = 256,
        embeddingBlob = ByteArray(16),
    )

    @Test
    fun askQuestion_streamsTokensAcrossModelManagerContextWithoutFlowInvariantViolation() = runBlocking {
        val lifecycleEvents = mutableListOf<String>()
        var capturedPrompt = ""
        var capturedImageCount = -1

        val factory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(modelPath: String, cacheDir: String, useGpu: Boolean): EmbeddingEngineHandle {
                lifecycleEvents += "embed_open"
                return object : EmbeddingEngineHandle {
                    override val backendName = "GPU"
                    override fun computeTextEmbedding(formattedPrompt: String) = FloatArray(768)
                    override fun computeImageEmbedding(imageBytes: ByteArray) = FloatArray(768)
                    override fun close() {
                        lifecycleEvents += "embed_close"
                    }
                }
            }

            override fun createGenerativeEngine(modelPath: String, cacheDir: String, useGpu: Boolean): GenerativeEngineHandle {
                lifecycleEvents += "gen_open"
                return object : GenerativeEngineHandle {
                    override val backendName = "GPU"
                    override fun streamResponse(
                        systemInstruction: String,
                        promptText: String,
                        imagePayloads: List<ByteArray>,
                        maxOutputTokens: Int,
                    ): Flow<String> = flow {
                        capturedPrompt = promptText
                        capturedImageCount = imagePayloads.size
                        emit("Based on ")
                        emit("[Photo 1] and ")
                        emit("[Doc 1], the total is $42.")
                    }

                    override fun close() {
                        lifecycleEvents += "gen_close"
                    }
                }
            }
        }

        val modelManager = ModelManager(
            engineFactory = factory,
            modelPathResolver = ModelPathResolver { "/models/${it.name}.litertlm" },
            cacheDirProvider = CacheDirProvider { "/cache" },
        )

        // Preload embedder to verify strict mutual exclusion handoff during RAG Q&A.
        modelManager.withEmbeddingEngine { it.computeTextEmbedding("query") }

        val service = RagQaService(
            modelManager = modelManager,
            thumbnailLoader = ImageThumbnailLoader { _, _ -> byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01) },
        )

        val items = listOf(
            sampleItem(id = 1L, mediaType = MediaType.IMAGE, title = "IMG_beach.jpg"),
            sampleItem(id = 2L, mediaType = MediaType.DOCUMENT_CHUNK, title = "invoice.pdf", snippet = "Total due: $42", pageNumber = 1),
        )

        val events = service.askQuestion("What is the total?", items).toList()

        // Verify strict RAM mutual exclusion: embedder closed BEFORE generator opened.
        assertEquals(listOf("embed_open", "embed_close", "gen_open"), lifecycleEvents)

        // Verify streamed tokens and completion without crashing.
        val tokens = events.filterIsInstance<RagStreamEvent.Token>().map { it.delta }
        assertEquals(listOf("Based on ", "[Photo 1] and ", "[Doc 1], the total is $42."), tokens)

        val completed = events.filterIsInstance<RagStreamEvent.Completed>().single()
        assertEquals("Based on [Photo 1] and [Doc 1], the total is $42.", completed.fullText)
        assertEquals(2, completed.sources.size)
        assertEquals(1, capturedImageCount)
        assertTrue(capturedPrompt.contains("[Photo 1] Photo (Image #1)"))
        assertTrue(capturedPrompt.contains("[Doc 1] Document: \"invoice.pdf\" (Page 1)"))
    }

    @Test
    fun askQuestion_emitsErrorCleanlyWhenModelNotInstalled() = runBlocking {
        val factory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(modelPath: String, cacheDir: String, useGpu: Boolean) =
                error("should not be called")

            override fun createGenerativeEngine(modelPath: String, cacheDir: String, useGpu: Boolean) =
                error("should not be called")
        }
        val modelManager = ModelManager(
            engineFactory = factory,
            modelPathResolver = ModelPathResolver { null },
            cacheDirProvider = CacheDirProvider { "/cache" },
        )
        val service = RagQaService(
            modelManager = modelManager,
            thumbnailLoader = ImageThumbnailLoader { _, _ -> null },
        )

        val items = listOf(sampleItem(1L, MediaType.DOCUMENT_CHUNK, "notes.txt", "Meeting notes"))
        val events = service.askQuestion("Summarize notes", items).toList()

        val errorEvent = events.filterIsInstance<RagStreamEvent.Error>().single()
        assertTrue(errorEvent.message.contains("Gemma 4 E2B"))
    }

    @Test
    fun askQuestion_emitsErrorCleanlyWhenStreamFailsMidGeneration() = runBlocking {
        val factory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(modelPath: String, cacheDir: String, useGpu: Boolean) =
                error("unused")

            override fun createGenerativeEngine(modelPath: String, cacheDir: String, useGpu: Boolean): GenerativeEngineHandle {
                return object : GenerativeEngineHandle {
                    override val backendName = "CPU"
                    override fun streamResponse(
                        systemInstruction: String,
                        promptText: String,
                        imagePayloads: List<ByteArray>,
                        maxOutputTokens: Int,
                    ): Flow<String> = flow {
                        emit("Partial answer ")
                        throw IllegalStateException("Simulated native inference error")
                    }

                    override fun close() = Unit
                }
            }
        }
        val modelManager = ModelManager(
            engineFactory = factory,
            modelPathResolver = ModelPathResolver { "/models/${it.name}.litertlm" },
            cacheDirProvider = CacheDirProvider { "/cache" },
        )
        val service = RagQaService(
            modelManager = modelManager,
            thumbnailLoader = ImageThumbnailLoader { _, _ -> null },
        )

        val items = listOf(sampleItem(1L, MediaType.DOCUMENT_CHUNK, "notes.txt", "Meeting notes"))
        val events = service.askQuestion("Summarize notes", items).toList()

        assertEquals(listOf("Partial answer "), events.filterIsInstance<RagStreamEvent.Token>().map { it.delta })
        val errorEvent = events.filterIsInstance<RagStreamEvent.Error>().single()
        assertTrue(errorEvent.message.contains("Simulated native inference error"))
    }

    @Test
    fun askQuestion_rejectsBlankQuestionAndEmptyContext() = runBlocking {
        val factory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(modelPath: String, cacheDir: String, useGpu: Boolean) =
                error("unused")
            override fun createGenerativeEngine(modelPath: String, cacheDir: String, useGpu: Boolean) =
                error("unused")
        }
        val modelManager = ModelManager(
            engineFactory = factory,
            modelPathResolver = ModelPathResolver { null },
            cacheDirProvider = CacheDirProvider { "/cache" },
        )
        val service = RagQaService(
            modelManager = modelManager,
            thumbnailLoader = ImageThumbnailLoader { _, _ -> null },
        )

        val blankEvents = service.askQuestion("   ", listOf(sampleItem(1L, MediaType.IMAGE, "a.jpg"))).toList()
        assertTrue(blankEvents.single() is RagStreamEvent.Error)

        val emptyCtxEvents = service.askQuestion("What is this?", emptyList()).toList()
        assertTrue(emptyCtxEvents.single() is RagStreamEvent.Error)
    }
}
