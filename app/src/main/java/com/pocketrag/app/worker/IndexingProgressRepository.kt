package com.pocketrag.app.worker

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class IndexingProgress(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val processedItems: Int = 0,
    val totalItems: Int = 0,
    val currentStage: String = "",
    val lastError: String? = null,
) {
    val fraction: Float
        get() = if (totalItems > 0) {
            (processedItems.toFloat() / totalItems.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    val percentage: Int
        get() = (fraction * 100f).toInt()
}

@Singleton
class IndexingProgressRepository @Inject constructor() {
    private val _progress = MutableStateFlow(IndexingProgress())
    val progress: StateFlow<IndexingProgress> = _progress.asStateFlow()

    fun update(progress: IndexingProgress) {
        _progress.value = progress
    }

    fun markPaused() {
        _progress.value = _progress.value.copy(
            isRunning = false,
            isPaused = true,
            currentStage = "Indexing paused",
        )
    }

    fun markIdle(error: String? = null) {
        _progress.value = IndexingProgress(
            isRunning = false,
            isPaused = false,
            processedItems = 0,
            totalItems = 0,
            currentStage = "",
            lastError = error,
        )
    }
}
