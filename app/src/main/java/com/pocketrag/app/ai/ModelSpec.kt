package com.pocketrag.app.ai

import java.io.File

enum class ModelId {
    EMBEDDING_GEMMA_2,
    GEMMA_4_E2B,
}

data class ModelSpec(
    val id: ModelId,
    val displayName: String,
    val shortName: String,
    val description: String,
    val fileName: String,
    val approxSizeBytes: Long,
    val defaultDownloadUrl: String,
    val requiredForSearch: Boolean,
    val mayRequireHfToken: Boolean,
) {
    fun approxSizeLabel(): String {
        val gb = approxSizeBytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) {
            "%.2f GB".format(gb)
        } else {
            val mb = approxSizeBytes / (1024.0 * 1024.0)
            "%.0f MB".format(mb)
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
        approxSizeBytes = 300L * 1024L * 1024L,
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
        approxSizeBytes = 2_770_253_906L,
        defaultDownloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        requiredForSearch = false,
        mayRequireHfToken = true,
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
    data class Downloading(
        val progress: Float,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : ModelFileState

    data class Importing(val progress: Float) : ModelFileState
    data class Ready(val fileSizeBytes: Long) : ModelFileState
    data class Error(val message: String) : ModelFileState
}
