package com.pocketrag.app.ai

import java.io.File
import java.util.Locale

enum class ModelId {
    EMBEDDING_GEMMA_2,
    GEMMA_4_E2B,
}

enum class ModelStorageLocation {
    SHARED_DOWNLOADS,
    APP_PRIVATE,
}

object SharedModelFolder {
    const val SUBDIRECTORY = "LiteRT-LM"
    const val DISPLAY_PATH = "Downloads/LiteRT-LM"
}

data class ModelSpec(
    val id: ModelId,
    val displayName: String,
    val shortName: String,
    val description: String,
    val fileName: String,
    val fileNamePrefixes: List<String>,
    val approxSizeBytes: Long,
    val defaultDownloadUrl: String,
    val requiredForSearch: Boolean,
    val mayRequireHfToken: Boolean,
) {
    fun approxSizeLabel(): String {
        val gb = approxSizeBytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) {
            String.format(Locale.US, "%.2f GB", gb)
        } else {
            val mb = approxSizeBytes / (1024.0 * 1024.0)
            String.format(Locale.US, "%.0f MB", mb)
        }
    }
}

object ModelRegistry {
    val embeddingGemma2 = ModelSpec(
        id = ModelId.EMBEDDING_GEMMA_2,
        displayName = "EmbeddingGemma 2 (Text + Vision)",
        shortName = "EmbeddingGemma 2",
        description = "Multimodal 440M embedder projecting photos and documents into a shared 768d Matryoshka vector space.",
        fileName = "embeddinggemma-2-text-vision-440m.litertlm",
        fileNamePrefixes = listOf("embeddinggemma-2", "embeddinggemma2"),
        approxSizeBytes = 387_710_976L,
        defaultDownloadUrl = "https://huggingface.co/litert-community/embeddinggemma-2-text-vision-440m-litert-lm/resolve/main/embeddinggemma-2-text-vision-440m.litertlm",
        requiredForSearch = true,
        mayRequireHfToken = false,
    )

    val gemma4E2b = ModelSpec(
        id = ModelId.GEMMA_4_E2B,
        displayName = "Gemma 4 E2B (Multimodal RAG)",
        shortName = "Gemma 4 E2B",
        description = "Optional on-demand multimodal VLM for answering complex questions and summarizing retrieved photos and PDFs.",
        fileName = "gemma-4-E2B-it.litertlm",
        fileNamePrefixes = listOf("gemma-4-e2b", "gemma4-e2b"),
        approxSizeBytes = 2_588_147_712L,
        defaultDownloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        requiredForSearch = false,
        mayRequireHfToken = false,
    )

    val all: List<ModelSpec> = listOf(embeddingGemma2, gemma4E2b)

    fun specFor(id: ModelId): ModelSpec = when (id) {
        ModelId.EMBEDDING_GEMMA_2 -> embeddingGemma2
        ModelId.GEMMA_4_E2B -> gemma4E2b
    }

    fun modelFile(modelsDir: File, id: ModelId): File = File(modelsDir, specFor(id).fileName)
}

sealed interface ModelFileState {
    data object NotDownloaded : ModelFileState
    data class Queued(val waitingForWifi: Boolean = false) : ModelFileState
    data class Downloading(
        val progress: Float,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : ModelFileState

    data class Importing(val progress: Float) : ModelFileState
    data class Ready(
        val fileSizeBytes: Long,
        val location: ModelStorageLocation = ModelStorageLocation.APP_PRIVATE,
    ) : ModelFileState

    data class Error(val message: String) : ModelFileState
}
