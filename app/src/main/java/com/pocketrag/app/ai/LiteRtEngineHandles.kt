package com.pocketrag.app.ai

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over LiteRT-LM's [EmbeddingEngine] enabling deterministic resource management
 * and unit-testing of [ModelManager]'s RAM mutual exclusion guarantees without native binaries.
 */
interface EmbeddingEngineHandle : AutoCloseable {
    val backendName: String
    fun computeTextEmbedding(formattedPrompt: String): FloatArray
    fun computeImageEmbedding(imageBytes: ByteArray): FloatArray
}

/**
 * Abstraction over LiteRT-LM's generative [Engine] + [Conversation] streaming API.
 */
interface GenerativeEngineHandle : AutoCloseable {
    val backendName: String
    fun streamResponse(
        systemInstruction: String,
        promptText: String,
        imagePayloads: List<ByteArray>,
        maxOutputTokens: Int = 1024,
    ): Flow<String>
}

interface LiteRtEngineFactory {
    fun createEmbeddingEngine(
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
    ): EmbeddingEngineHandle

    fun createGenerativeEngine(
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
    ): GenerativeEngineHandle
}

@Singleton
class DefaultLiteRtEngineFactory @Inject constructor() : LiteRtEngineFactory {

    init {
        runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
    }

    override fun createEmbeddingEngine(
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
    ): EmbeddingEngineHandle {
        val mainBackend: Backend = if (useGpu) Backend.GPU() else Backend.CPU()
        val visionBackend: Backend = if (useGpu) Backend.GPU() else Backend.CPU()
        val config = EmbeddingEngineConfig(
            modelPath = modelPath,
            backend = mainBackend,
            visionBackend = visionBackend,
            cacheDir = cacheDir,
        )
        val engine = EmbeddingEngine(config)
        try {
            engine.initialize()
        } catch (t: Throwable) {
            runCatching { engine.close() }
            throw t
        }
        return LiteRtEmbeddingEngineHandle(
            engine = engine,
            backendName = if (useGpu) "GPU" else "CPU",
        )
    }

    override fun createGenerativeEngine(
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
    ): GenerativeEngineHandle {
        val mainBackend: Backend = if (useGpu) Backend.GPU() else Backend.CPU()
        val visionBackend: Backend = if (useGpu) Backend.GPU() else Backend.CPU()
        val config = EngineConfig(
            modelPath = modelPath,
            backend = mainBackend,
            visionBackend = visionBackend,
            maxNumTokens = 4096,
            maxNumImages = 5,
            cacheDir = cacheDir,
        )
        val engine = Engine(config)
        try {
            engine.initialize()
        } catch (t: Throwable) {
            runCatching { engine.close() }
            throw t
        }
        return LiteRtGenerativeEngineHandle(
            engine = engine,
            backendName = if (useGpu) "GPU" else "CPU",
        )
    }
}

private class LiteRtEmbeddingEngineHandle(
    private val engine: EmbeddingEngine,
    override val backendName: String,
) : EmbeddingEngineHandle {

    private val rawOptions = EmbeddingOptions(normalize = false)

    override fun computeTextEmbedding(formattedPrompt: String): FloatArray {
        val response = engine.computeEmbedding(
            listOf(InputData.Text(formattedPrompt)),
            rawOptions,
        )
        return response.embedding
    }

    override fun computeImageEmbedding(imageBytes: ByteArray): FloatArray {
        val response = engine.computeEmbedding(
            listOf(InputData.Image(imageBytes)),
            rawOptions,
        )
        return response.embedding
    }

    override fun close() {
        engine.close()
    }
}

private class LiteRtGenerativeEngineHandle(
    private val engine: Engine,
    override val backendName: String,
) : GenerativeEngineHandle {

    override fun streamResponse(
        systemInstruction: String,
        promptText: String,
        imagePayloads: List<ByteArray>,
        maxOutputTokens: Int,
    ): Flow<String> {
        val conversationConfig = ConversationConfig(
            systemInstruction = Contents.of(systemInstruction),
            samplerConfig = SamplerConfig(
                topK = 40,
                topP = 0.95,
                temperature = 0.3,
            ),
            maxOutputToken = maxOutputTokens,
        )
        val contentParts = buildList {
            for (imgBytes in imagePayloads) {
                add(Content.ImageBytes(imgBytes))
            }
            add(Content.Text(promptText))
        }
        return kotlinx.coroutines.flow.flow {
            val conversation: Conversation = engine.createConversation(conversationConfig)
            try {
                conversation.sendMessageAsync(Contents.of(contentParts))
                    .map { message ->
                        message.contents.contents
                            .filterIsInstance<Content.Text>()
                            .joinToString(separator = "") { it.text }
                    }
                    .collect { delta ->
                        if (delta.isNotEmpty()) {
                            emit(delta)
                        }
                    }
            } finally {
                runCatching { conversation.cancelProcess() }
                runCatching { conversation.close() }
            }
        }
    }

    override fun close() {
        engine.close()
    }
}
