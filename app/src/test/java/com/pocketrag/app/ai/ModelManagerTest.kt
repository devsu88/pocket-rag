package com.pocketrag.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelManagerTest {

    @Test
    fun `switching from embedder to generator strictly closes embedder before initializing generator`() = runTest {
        val events = mutableListOf<String>()
        var embedderAlive = false
        var generatorAlive = false

        val fakeFactory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): EmbeddingEngineHandle {
                assertTrue("Generator must NOT be alive when creating Embedder", !generatorAlive)
                events.add("init_embedder_${if (useGpu) "gpu" else "cpu"}")
                embedderAlive = true
                return object : EmbeddingEngineHandle {
                    override val backendName: String = if (useGpu) "GPU" else "CPU"
                    override fun computeTextEmbedding(formattedPrompt: String): FloatArray = FloatArray(768) { 1f }
                    override fun computeImageEmbedding(imageBytes: ByteArray): FloatArray = FloatArray(768) { 1f }
                    override fun close() {
                        events.add("close_embedder")
                        embedderAlive = false
                    }
                }
            }

            override fun createGenerativeEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): GenerativeEngineHandle {
                assertTrue("Embedder must be CLOSED before initializing Generator", !embedderAlive)
                events.add("init_generator_${if (useGpu) "gpu" else "cpu"}")
                generatorAlive = true
                return object : GenerativeEngineHandle {
                    override val backendName: String = if (useGpu) "GPU" else "CPU"
                    override fun streamResponse(
                        systemInstruction: String,
                        promptText: String,
                        imagePayloads: List<ByteArray>,
                        maxOutputTokens: Int,
                    ): Flow<String> = flowOf("Answer [Doc 1]")

                    override fun close() {
                        events.add("close_generator")
                        generatorAlive = false
                    }
                }
            }
        }

        val manager = ModelManager(
            engineFactory = fakeFactory,
            modelPathResolver = { "/models/${it.name}.litertlm" },
            cacheDirProvider = { "/tmp" },
        )

        manager.withEmbeddingEngine { engine ->
            engine.computeTextEmbedding("task: search query | text: receipt")
        }
        assertEquals(ModelId.EMBEDDING_GEMMA_2, manager.activeStatus.value.activeModel)

        val streamed = manager.withGenerativeEngine { engine ->
            engine.streamResponse("sys", "prompt", emptyList()).toList()
        }
        assertEquals(listOf("Answer [Doc 1]"), streamed)
        assertEquals(ModelId.GEMMA_4_E2B, manager.activeStatus.value.activeModel)

        // Switch back to embedder — generator must be closed first
        manager.withEmbeddingEngine { engine ->
            engine.computeTextEmbedding("task: search query | text: beach")
        }
        manager.unloadAll()

        assertNull(manager.activeStatus.value.activeModel)
        assertEquals(
            listOf(
                "init_embedder_gpu",
                "close_embedder",
                "init_generator_gpu",
                "close_generator",
                "init_embedder_gpu",
                "close_embedder",
            ),
            events,
        )
    }

    @Test
    fun `automatically falls back from GPU to CPU when GPU initialization fails`() = runTest {
        val attempts = mutableListOf<Boolean>()
        val fallbackFactory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): EmbeddingEngineHandle {
                attempts.add(useGpu)
                if (useGpu) throw IllegalStateException("GPU OpenCL unavailable")
                return object : EmbeddingEngineHandle {
                    override val backendName: String = "CPU"
                    override fun computeTextEmbedding(formattedPrompt: String): FloatArray = FloatArray(256) { 1f }
                    override fun computeImageEmbedding(imageBytes: ByteArray): FloatArray = FloatArray(256) { 1f }
                    override fun close() {}
                }
            }

            override fun createGenerativeEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): GenerativeEngineHandle = error("Not used")
        }

        val manager = ModelManager(
            engineFactory = fallbackFactory,
            modelPathResolver = { "/models/embedder.litertlm" },
            cacheDirProvider = { "/tmp" },
        )

        val backendUsed = manager.withEmbeddingEngine { it.backendName }
        assertEquals("CPU", backendUsed)
        assertEquals(listOf(true, false), attempts)
        assertEquals("CPU", manager.activeStatus.value.backend)
    }

    @Test
    fun `clears transitioning state if both GPU and CPU engine initializations fail`() = runTest {
        val failingFactory = object : LiteRtEngineFactory {
            override fun createEmbeddingEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): EmbeddingEngineHandle = throw IllegalStateException("Corrupt model")

            override fun createGenerativeEngine(
                modelPath: String,
                cacheDir: String,
                useGpu: Boolean,
            ): GenerativeEngineHandle = throw IllegalStateException("Corrupt model")
        }

        val manager = ModelManager(
            engineFactory = failingFactory,
            modelPathResolver = { "/models/corrupt.litertlm" },
            cacheDirProvider = { "/tmp" },
        )

        val failure = runCatching {
            manager.withEmbeddingEngine { it.backendName }
        }
        assertTrue(failure.isFailure)
        assertEquals(false, manager.activeStatus.value.isTransitioning)
        assertNull(manager.activeStatus.value.activeModel)
        assertNull(manager.activeStatus.value.statusMessage)
    }
}
