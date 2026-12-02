package com.pocketrag.app.ui.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.ai.DeviceCapabilityChecker
import com.pocketrag.app.ai.DownloadPreconditionResult
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelManager
import com.pocketrag.app.ai.ModelNotInstalledException
import com.pocketrag.app.ai.MultimodalEmbedder
import com.pocketrag.app.data.local.entity.IndexedItemEntity
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.repository.VectorStoreRepository
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import com.pocketrag.app.ui.common.ModelDownloadPrompt
import com.pocketrag.app.worker.IndexingNotificationManager
import com.pocketrag.app.worker.IndexingScheduler
import com.pocketrag.app.worker.ModelDownloadScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val embedder: MultimodalEmbedder,
    private val vectorStore: VectorStoreRepository,
    private val preferencesRepository: PreferencesRepository,
    private val modelDownloadManager: ModelDownloadManager,
    private val modelDownloadScheduler: ModelDownloadScheduler,
    private val modelManager: ModelManager,
    private val extractor: DocumentAndMediaExtractor,
    private val indexingScheduler: IndexingScheduler,
    private val notificationManager: IndexingNotificationManager,
    deviceCapabilityChecker: DeviceCapabilityChecker,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SearchUiState(
            deviceRamInfo = deviceCapabilityChecker.getDeviceRamInfo(),
            hasPhotoPermission = extractor.hasPhotoPermission(),
            hasNotificationPermission = notificationManager.hasNotificationPermission(),
        ),
    )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    init {
        observeAppState()
    }

    private fun observeAppState() {
        viewModelScope.launch {
            combine(
                vectorStore.observeTotalCount(),
                vectorStore.observeRecent(limit = 10),
                indexingScheduler.observeProgress(),
                modelDownloadManager.modelStates,
                preferencesRepository.preferencesFlow,
            ) { totalCount, recent, progress, modelStates, prefs ->
                _uiState.update { current ->
                    current.copy(
                        totalIndexedCount = totalCount,
                        recentItems = recent,
                        indexingProgress = progress,
                        modelStates = modelStates,
                        hasPhotoPermission = extractor.hasPhotoPermission(),
                        hasNotificationPermission = notificationManager.hasNotificationPermission(),
                        hasSafFolders = prefs.safFolderUris.isNotEmpty(),
                        gemmaTermsAccepted = prefs.gemmaTermsAccepted,
                    )
                }
            }.collect {}
        }

        viewModelScope.launch {
            modelManager.activeStatus.collect { activeStatus ->
                _uiState.update { it.copy(activeModelStatus = activeStatus) }
            }
        }
    }

    fun refreshPermissionsAndTriggerSyncIfReady() {
        val hasPerm = extractor.hasPhotoPermission()
        val hasNotifPerm = notificationManager.hasNotificationPermission()
        _uiState.update {
            it.copy(
                hasPhotoPermission = hasPerm,
                hasNotificationPermission = hasNotifPerm,
            )
        }
        modelDownloadManager.refreshStates()
        viewModelScope.launch {
            if (modelDownloadManager.isModelReady(ModelId.EMBEDDING_GEMMA_2) &&
                (hasPerm || preferencesRepository.getSnapshot().safFolderUris.isNotEmpty())
            ) {
                indexingScheduler.enqueueIndexing(forceReindex = false)
            }
        }
    }

    fun onQueryChange(newQuery: String) {
        _uiState.update { it.copy(query = newQuery, similarToItem = null, errorMessage = null) }
        scheduleSearch(debounceMs = 280L)
    }

    fun onSearchSubmit(queryOverride: String? = null) {
        if (queryOverride != null) {
            _uiState.update { it.copy(query = queryOverride, similarToItem = null, errorMessage = null) }
        }
        scheduleSearch(debounceMs = 0L)
    }

    fun clearQuery() {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                similarToItem = null,
                isSearching = false,
                results = emptyList(),
                errorMessage = null,
            )
        }
    }

    fun findSimilarTo(seedItem: IndexedItemEntity) {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                similarToItem = seedItem,
                isSearching = true,
                errorMessage = null,
            )
        }
        searchJob = viewModelScope.launch {
            try {
                val filterTypes = _uiState.value.activeFilter.toMediaTypes()
                val hits = vectorStore.searchSimilar(
                    seedItem = seedItem,
                    mediaTypes = filterTypes,
                )
                _uiState.update { it.copy(isSearching = false, results = hits) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        errorMessage = t.message ?: "Similarity search failed.",
                    )
                }
            }
        }
    }

    fun clearSimilarSearch() {
        clearQuery()
    }

    fun onFilterSelected(filter: SearchFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
        val seed = _uiState.value.similarToItem
        if (seed != null) {
            findSimilarTo(seed)
        } else if (_uiState.value.query.isNotBlank()) {
            scheduleSearch(debounceMs = 0L)
        }
    }

    fun pauseIndexing() {
        indexingScheduler.pauseIndexing()
    }

    fun resumeIndexing() {
        viewModelScope.launch {
            indexingScheduler.resumeIndexing()
        }
    }

    fun triggerIndexing() {
        viewModelScope.launch {
            indexingScheduler.enqueueIndexing(forceReindex = false)
        }
    }

    fun onSafFolderPicked(treeUri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        viewModelScope.launch {
            preferencesRepository.addSafFolderUri(treeUri.toString())
            if (modelDownloadManager.isModelReady(ModelId.EMBEDDING_GEMMA_2)) {
                indexingScheduler.enqueueIndexing(forceReindex = false)
            }
        }
    }

    fun requestModelDownload(id: ModelId) {
        val state = _uiState.value
        if (!state.gemmaTermsAccepted) {
            _uiState.update { it.copy(pendingDownloadPrompt = ModelDownloadPrompt.GemmaTermsRequired(id)) }
            return
        }
        if (id == ModelId.GEMMA_4_E2B && !state.deviceRamInfo.isRecommendedForRag) {
            _uiState.update {
                it.copy(pendingDownloadPrompt = ModelDownloadPrompt.LowRamAdvisory(id, state.deviceRamInfo))
            }
            return
        }
        checkPreconditionsAndStartDownload(id)
    }

    fun acceptGemmaTermsAndDownload(id: ModelId) {
        _uiState.update { it.copy(pendingDownloadPrompt = null, gemmaTermsAccepted = true) }
        viewModelScope.launch {
            preferencesRepository.setGemmaTermsAccepted(true)
            val ramInfo = _uiState.value.deviceRamInfo
            if (id == ModelId.GEMMA_4_E2B && !ramInfo.isRecommendedForRag) {
                _uiState.update {
                    it.copy(pendingDownloadPrompt = ModelDownloadPrompt.LowRamAdvisory(id, ramInfo))
                }
            } else {
                checkPreconditionsAndStartDownload(id)
            }
        }
    }

    fun proceedAfterLowRamAdvisory(id: ModelId) {
        _uiState.update { it.copy(pendingDownloadPrompt = null) }
        checkPreconditionsAndStartDownload(id)
    }

    fun confirmDownloadNetwork(id: ModelId, requireUnmetered: Boolean) {
        _uiState.update { it.copy(pendingDownloadPrompt = null) }
        modelDownloadScheduler.enqueueDownload(id = id, requireUnmetered = requireUnmetered)
    }

    fun dismissDownloadPrompt() {
        _uiState.update { it.copy(pendingDownloadPrompt = null) }
    }

    fun cancelModelDownload(id: ModelId) {
        modelDownloadScheduler.cancelDownload(id)
    }

    private fun checkPreconditionsAndStartDownload(id: ModelId) {
        when (val check = modelDownloadManager.checkDownloadPreconditions(id)) {
            DownloadPreconditionResult.Ready -> {
                modelDownloadScheduler.enqueueDownload(id = id, requireUnmetered = false)
            }

            DownloadPreconditionResult.MeteredNetwork -> {
                _uiState.update {
                    it.copy(pendingDownloadPrompt = ModelDownloadPrompt.MeteredNetworkConfirm(id))
                }
            }

            is DownloadPreconditionResult.InsufficientStorage -> {
                _uiState.update {
                    it.copy(
                        pendingDownloadPrompt = ModelDownloadPrompt.InsufficientStorage(
                            modelId = id,
                            requiredBytes = check.requiredBytes,
                            availableBytes = check.availableBytes,
                        ),
                    )
                }
            }
        }
    }

    fun importModel(id: ModelId, uri: Uri) {
        viewModelScope.launch {
            val res = modelDownloadManager.importModelFromUri(id, uri)
            if (res.isSuccess && id == ModelId.EMBEDDING_GEMMA_2) {
                indexingScheduler.enqueueIndexing(forceReindex = false)
            }
        }
    }

    private fun scheduleSearch(debounceMs: Long) {
        searchJob?.cancel()
        val rawQuery = _uiState.value.query.trim()
        if (rawQuery.isEmpty()) {
            _uiState.update { it.copy(isSearching = false, results = emptyList(), errorMessage = null) }
            return
        }

        searchJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _uiState.update { it.copy(isSearching = true, errorMessage = null) }
            try {
                val prefs = preferencesRepository.getSnapshot()
                val targetDim = prefs.embeddingDimension.dims
                val queryVector = embedder.embedQuery(rawQuery, targetDim)
                val filterTypes = _uiState.value.activeFilter.toMediaTypes()
                val hits = vectorStore.searchTopK(
                    queryVector = queryVector,
                    embeddingDim = targetDim,
                    mediaTypes = filterTypes,
                    rawQuery = rawQuery,
                )
                _uiState.update { it.copy(isSearching = false, results = hits) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (notInstalled: ModelNotInstalledException) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        results = emptyList(),
                        errorMessage = notInstalled.message,
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        errorMessage = t.message ?: "Search failed.",
                    )
                }
            }
        }
    }
}
