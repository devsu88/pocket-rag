package com.pocketrag.app.ui.rag

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.ai.CitationParser
import com.pocketrag.app.ai.CitationSource
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelFileState
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.RagQaService
import com.pocketrag.app.ai.RagStreamEvent
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RagUiState(
    val candidateItems: List<IndexedItemEntity> = emptyList(),
    val selectedIds: Set<Long> = emptySet(),
    val question: String = "",
    val isGenerating: Boolean = false,
    val statusMessage: String? = null,
    val responseText: String = "",
    val sources: List<CitationSource> = emptyList(),
    val isGemma4Ready: Boolean = false,
    val errorMessage: String? = null,
) {
    val selectedItems: List<IndexedItemEntity>
        get() = candidateItems.filter { it.id in selectedIds }
}

@HiltViewModel
class RagViewModel @Inject constructor(
    private val ragQaService: RagQaService,
    private val modelDownloadManager: ModelDownloadManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(RagUiState())
    val uiState: StateFlow<RagUiState> = _uiState.asStateFlow()

    private var generationJob: Job? = null

    init {
        viewModelScope.launch {
            modelDownloadManager.modelStates.collect { states ->
                val ready = states[ModelId.GEMMA_4_E2B] is ModelFileState.Ready
                _uiState.update { it.copy(isGemma4Ready = ready) }
            }
        }
    }

    fun attachContextItems(items: List<IndexedItemEntity>) {
        generationJob?.cancel()
        val limited = items.take(5)
        _uiState.update {
            it.copy(
                candidateItems = limited,
                selectedIds = limited.map { item -> item.id }.toSet(),
                sources = CitationParser.assignSources(limited),
                responseText = "",
                statusMessage = null,
                errorMessage = null,
                isGenerating = false,
            )
        }
    }

    fun toggleContextItem(itemId: Long) {
        _uiState.update { state ->
            val updatedIds = if (itemId in state.selectedIds) {
                state.selectedIds - itemId
            } else {
                state.selectedIds + itemId
            }
            val selected = state.candidateItems.filter { it.id in updatedIds }
            state.copy(
                selectedIds = updatedIds,
                sources = CitationParser.assignSources(selected),
            )
        }
    }

    fun onQuestionChange(text: String) {
        _uiState.update { it.copy(question = text, errorMessage = null) }
    }

    fun submitQuestion() {
        val snapshot = _uiState.value
        val question = snapshot.question.trim()
        val selected = snapshot.selectedItems
        if (question.isEmpty() || selected.isEmpty()) return

        generationJob?.cancel()
        val assignedSources = CitationParser.assignSources(selected)
        _uiState.update {
            it.copy(
                isGenerating = true,
                responseText = "",
                statusMessage = "Unloading embedder & loading Gemma 4 E2B...",
                errorMessage = null,
                sources = assignedSources,
            )
        }

        generationJob = viewModelScope.launch {
            try {
                ragQaService.askQuestion(question, selected).collect { event ->
                    when (event) {
                        is RagStreamEvent.Preparing -> {
                            _uiState.update { it.copy(statusMessage = event.statusMessage) }
                        }

                        is RagStreamEvent.Token -> {
                            _uiState.update {
                                it.copy(
                                    statusMessage = null,
                                    responseText = it.responseText + event.delta,
                                )
                            }
                        }

                        is RagStreamEvent.Completed -> {
                            _uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    statusMessage = null,
                                    responseText = event.fullText,
                                    sources = event.sources,
                                )
                            }
                        }

                        is RagStreamEvent.Error -> {
                            _uiState.update {
                                it.copy(
                                    isGenerating = false,
                                    statusMessage = null,
                                    errorMessage = event.message,
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isGenerating = false, statusMessage = null) }
                throw ce
            }
        }
    }

    fun stopGeneration() {
        generationJob?.cancel()
        _uiState.update { it.copy(isGenerating = false, statusMessage = null) }
    }

    override fun onCleared() {
        generationJob?.cancel()
        super.onCleared()
    }
}
