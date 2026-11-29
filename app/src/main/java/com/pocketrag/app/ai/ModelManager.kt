package com.pocketrag.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ActiveModelStatus(
    val activeModel: ModelId? = null,
    val backend: String? = null,
    val isTransitioning: Boolean = false,
    val statusMessage: String? = null,
)

fun interface ModelPathResolver {
    fun resolveModelPath(id: ModelId): String?
}

fun interface CacheDirProvider {
    fun getCacheDirPath(): String
}

class ModelNotInstalledException(val modelId: ModelId) : IllegalStateException(
    "${ModelRegistry.specFor(modelId).shortName} is not downloaded. Download or import it in Settings.",
)

/**
 * Centralized RAM orchestrator for LiteRT-LM engines targeting 8 GB Android devices.
 *
 * Guarantees strict mutual exclusion via a [Mutex]: [EmbeddingEngineHandle] (EmbeddingGemma 2)
 * and [GenerativeEngineHandle] (Gemma 4 E2B) are NEVER resident in RAM simultaneously.
 * Switching models always closes and releases the previous native engine before initializing
 * the next, and automatically falls back from GPU to CPU if GPU initialization fails.
 */
@Singleton
class ModelManager @Inject constructor(
    private val engineFactory: LiteRtEngineFactory,
    private val modelPathResolver: ModelPathResolver,
    private val cacheDirProvider: CacheDirProvider,
) {
    private val mutex = Mutex()

    private var embeddingEngine: EmbeddingEngineHandle? = null
    private var generativeEngine: GenerativeEngineHandle? = null

    private val _activeStatus = MutableStateFlow(ActiveModelStatus())
    val activeStatus: StateFlow<ActiveModelStatus> = _activeStatus.asStateFlow()

    /**
     * Exclusively acquires the loaded EmbeddingGemma 2 engine, unloading Gemma 4 E2B first
     * if it is currently resident in RAM.
     */
    suspend fun <T> withEmbeddingEngine(
        block: suspend (EmbeddingEngineHandle) -> T,
    ): T = mutex.withLock {
        val engine = ensureEmbeddingEngineLocked()
        withContext(Dispatchers.Default) {
            block(engine)
        }
    }

    /**
     * Exclusively acquires the loaded Gemma 4 E2B engine, unloading EmbeddingGemma 2 first
     * if it is currently resident in RAM.
     */
    suspend fun <T> withGenerativeEngine(
        block: suspend (GenerativeEngineHandle) -> T,
    ): T = mutex.withLock {
        val engine = ensureGenerativeEngineLocked()
        withContext(Dispatchers.Default) {
            block(engine)
        }
    }

    /**
     * Deterministically closes any active native engine to reclaim RAM (e.g. onTrimMemory).
     */
    suspend fun unloadAll() = mutex.withLock {
        unloadEmbeddingLocked()
        unloadGenerativeLocked()
        _activeStatus.value = ActiveModelStatus()
    }

    suspend fun unloadModel(id: ModelId) = mutex.withLock {
        when (id) {
            ModelId.EMBEDDING_GEMMA_2 -> unloadEmbeddingLocked()
            ModelId.GEMMA_4_E2B -> unloadGenerativeLocked()
        }
        if (embeddingEngine == null && generativeEngine == null) {
            _activeStatus.value = ActiveModelStatus()
        }
    }

    private suspend fun ensureEmbeddingEngineLocked(): EmbeddingEngineHandle {
        embeddingEngine?.let { return it }

        val modelPath = modelPathResolver.resolveModelPath(ModelId.EMBEDDING_GEMMA_2)
            ?: throw ModelNotInstalledException(ModelId.EMBEDDING_GEMMA_2)

        _activeStatus.value = ActiveModelStatus(
            activeModel = _activeStatus.value.activeModel,
            backend = _activeStatus.value.backend,
            isTransitioning = true,
            statusMessage = "Switching to EmbeddingGemma 2...",
        )

        // CRITICAL: Always unload Gemma 4 E2B BEFORE initializing EmbeddingGemma 2.
        unloadGenerativeLocked()

        val initialized = try {
            withContext(Dispatchers.IO) {
                val cacheDir = cacheDirProvider.getCacheDirPath()
                try {
                    engineFactory.createEmbeddingEngine(modelPath, cacheDir, useGpu = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    engineFactory.createEmbeddingEngine(modelPath, cacheDir, useGpu = false)
                }
            }
        } catch (t: Throwable) {
            _activeStatus.value = ActiveModelStatus()
            throw t
        }
        embeddingEngine = initialized
        _activeStatus.value = ActiveModelStatus(
            activeModel = ModelId.EMBEDDING_GEMMA_2,
            backend = initialized.backendName,
            isTransitioning = false,
            statusMessage = null,
        )
        return initialized
    }

    private suspend fun ensureGenerativeEngineLocked(): GenerativeEngineHandle {
        generativeEngine?.let { return it }

        val modelPath = modelPathResolver.resolveModelPath(ModelId.GEMMA_4_E2B)
            ?: throw ModelNotInstalledException(ModelId.GEMMA_4_E2B)

        _activeStatus.value = ActiveModelStatus(
            activeModel = _activeStatus.value.activeModel,
            backend = _activeStatus.value.backend,
            isTransitioning = true,
            statusMessage = "Unloading embedder & loading Gemma 4 E2B...",
        )

        // CRITICAL: Always unload EmbeddingGemma 2 BEFORE initializing Gemma 4 E2B.
        unloadEmbeddingLocked()

        val initialized = try {
            withContext(Dispatchers.IO) {
                val cacheDir = cacheDirProvider.getCacheDirPath()
                try {
                    engineFactory.createGenerativeEngine(modelPath, cacheDir, useGpu = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    engineFactory.createGenerativeEngine(modelPath, cacheDir, useGpu = false)
                }
            }
        } catch (t: Throwable) {
            _activeStatus.value = ActiveModelStatus()
            throw t
        }
        generativeEngine = initialized
        _activeStatus.value = ActiveModelStatus(
            activeModel = ModelId.GEMMA_4_E2B,
            backend = initialized.backendName,
            isTransitioning = false,
            statusMessage = null,
        )
        return initialized
    }

    private suspend fun unloadEmbeddingLocked() {
        val current = embeddingEngine ?: return
        embeddingEngine = null
        withContext(Dispatchers.IO) {
            runCatching { current.close() }
        }
    }

    private suspend fun unloadGenerativeLocked() {
        val current = generativeEngine ?: return
        generativeEngine = null
        withContext(Dispatchers.IO) {
            runCatching { current.close() }
        }
    }
}
