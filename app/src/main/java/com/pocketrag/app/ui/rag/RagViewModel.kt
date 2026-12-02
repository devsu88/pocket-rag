package com.pocketrag.app.ui.rag

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.ai.AiContentReportStore
import com.pocketrag.app.ai.AiReportReason
import com.pocketrag.app.ai.CitationParser
import com.pocketrag.app.ai.CitationSource
import com.pocketrag.app.ai.DeviceCapabilityChecker
import com.pocketrag.app.ai.DeviceRamInfo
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
    /** Tags shown on editable context chips for the next question. */
    val selectedSources: List<CitationSource> = emptyList(),
    /** Immutable citation mapping bound to the currently displayed [responseText]. */
    val responseSources: List<CitationSource> = emptyList(),
    val isGemma4Ready: Boolean = false,
    val deviceRamInfo: DeviceRamInfo = DeviceRamInfo(),
    val errorMessage: String? = null,
    val reportConfirmationMessage: String? = null,
) {
    val selectedItems: List<IndexedItemEntity>
        get() = candidateItems.filter { it.id in selectedIds }
}

@HiltViewModel
class RagViewModel @Inject constructor(
    private val ragQaService: RagQaService,
    private val modelDownloadManager: ModelDownloadManager,
    private val reportStore: AiContentReportStore,
    deviceCapabilityChecker: DeviceCapabilityChecker,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        RagUiState(deviceRamInfo = deviceCapabilityChecker.getDeviceRamInfo()),
    )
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
        val assigned = CitationParser.assignSources(limited)
        _uiState.update {
            it.copy(
                candidateItems = limited,
                selectedIds = limited.map { item -> item.id }.toSet(),
                selectedSources = assigned,
                responseSources = emptyList(),
                responseText = "",
                statusMessage = null,
                errorMessage = null,
                reportConfirmationMessage = null,
                isGenerating = false,
            )
        }
    }

    fun toggleContextItem(itemId: Long) {
        _uiState.update { state ->
            if (state.isGenerating) return@update state
            val updatedIds = if (itemId in state.selectedIds) {
                state.selectedIds - itemId
            } else {
                state.selectedIds + itemId
            }
            val selected = state.candidateItems.filter { it.id in updatedIds }
            state.copy(
                selectedIds = updatedIds,
                selectedSources = CitationParser.assignSources(selected),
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
                reportConfirmationMessage = null,
                selectedSources = assignedSources,
                responseSources = assignedSources,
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
                                    responseSources = event.sources,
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

    fun reportResponse(reason: AiReportReason, hideResponse: Boolean) {
        viewModelScope.launch {
            reportStore.recordReport(reason)
            _uiState.update { current ->
                current.copy(
                    responseText = if (hideResponse) "" else current.responseText,
                    reportConfirmationMessage = if (hideResponse) {
                        "Report saved locally and response hidden. No private files were shared."
                    } else {
                        "Report saved locally (${reason.label}). No private files were shared."
                    },
                )
            }
        }
    }

    fun dismissReportConfirmation() {
        _uiState.update { it.copy(reportConfirmationMessage = null) }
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
