package com.pocketrag.app.ui.search

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelManager
import com.pocketrag.app.ai.ModelNotInstalledException
import com.pocketrag.app.ai.MultimodalEmbedder
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.repository.VectorStoreRepository
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import com.pocketrag.app.worker.IndexingNotificationManager
import com.pocketrag.app.worker.IndexingScheduler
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
    private val modelManager: ModelManager,
    private val extractor: DocumentAndMediaExtractor,
    private val indexingScheduler: IndexingScheduler,
    private val notificationManager: IndexingNotificationManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SearchUiState(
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
        _uiState.update { it.copy(query = newQuery, errorMessage = null) }
        scheduleSearch(debounceMs = 280L)
    }

    fun onSearchSubmit(queryOverride: String? = null) {
        if (queryOverride != null) {
            _uiState.update { it.copy(query = queryOverride, errorMessage = null) }
        }
        scheduleSearch(debounceMs = 0L)
    }

    fun clearQuery() {
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                isSearching = false,
                results = emptyList(),
                errorMessage = null,
            )
        }
    }

    fun onFilterSelected(filter: SearchFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
        if (_uiState.value.query.isNotBlank()) {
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

    fun downloadModel(id: ModelId) {
        viewModelScope.launch {
            val res = modelDownloadManager.downloadModel(id)
            if (res.isSuccess && id == ModelId.EMBEDDING_GEMMA_2) {
                indexingScheduler.enqueueIndexing(forceReindex = false)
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
