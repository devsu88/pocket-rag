package com.pocketrag.app.ui.search

import com.pocketrag.app.ai.ActiveModelStatus
import com.pocketrag.app.ai.DeviceRamInfo
import com.pocketrag.app.ai.ModelFileState
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.local.entity.MediaType
import com.pocketrag.app.data.repository.SearchResult
import com.pocketrag.app.ui.common.ModelDownloadPrompt
import com.pocketrag.app.worker.IndexingProgress

enum class SearchFilter(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    DOCUMENTS("Documents"),
    SCREENSHOTS_RECEIPTS("Screenshots & Receipts");

    fun toMediaTypes(): Set<MediaType>? = when (this) {
        ALL -> null
        PHOTOS -> setOf(MediaType.IMAGE)
        DOCUMENTS -> setOf(MediaType.DOCUMENT_CHUNK)
        SCREENSHOTS_RECEIPTS -> setOf(MediaType.SCREENSHOT_OCR)
    }
}

data class SearchUiState(
    val query: String = "",
    val similarToItem: IndexedItemEntity? = null,
    val activeFilter: SearchFilter = SearchFilter.ALL,
    val isSearching: Boolean = false,
    val results: List<SearchResult> = emptyList(),
    val recentItems: List<IndexedItemEntity> = emptyList(),
    val totalIndexedCount: Int = 0,
    val indexingProgress: IndexingProgress = IndexingProgress(),
    val modelStates: Map<ModelId, ModelFileState> = emptyMap(),
    val activeModelStatus: ActiveModelStatus = ActiveModelStatus(),
    val deviceRamInfo: DeviceRamInfo = DeviceRamInfo(),
    val hasPhotoPermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val hasSafFolders: Boolean = false,
    val gemmaTermsAccepted: Boolean = false,
    val pendingDownloadPrompt: ModelDownloadPrompt? = null,
    val errorMessage: String? = null,
) {
    val isEmbedderReady: Boolean
        get() = modelStates[ModelId.EMBEDDING_GEMMA_2] is ModelFileState.Ready

    val isRagModelReady: Boolean
        get() = modelStates[ModelId.GEMMA_4_E2B] is ModelFileState.Ready

    val needsOnboarding: Boolean
        get() = !isEmbedderReady || (!hasPhotoPermission && !hasSafFolders)

    val hasActiveSearch: Boolean
        get() = query.isNotBlank() || similarToItem != null

    val photoResults: List<SearchResult>
        get() = results.filter {
            it.item.mediaType == MediaType.IMAGE || it.item.mediaType == MediaType.SCREENSHOT_OCR
        }

    val documentResults: List<SearchResult>
        get() = results.filter { it.item.mediaType == MediaType.DOCUMENT_CHUNK }

    companion object {
        val defaultSuggestions: List<String> = listOf(
            "Receipts & invoices",
            "Beach photos",
            "Signed documents",
            "Meeting notes",
            "Travel tickets",
            "Whiteboard diagrams",
        )
    }
}
