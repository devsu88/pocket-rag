package com.pocketrag.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelFileState
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelManager
import com.pocketrag.app.ai.SharedModelFolder
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.preferences.UserPreferences
import com.pocketrag.app.data.repository.IndexStats
import com.pocketrag.app.data.repository.VectorStoreRepository
import com.pocketrag.app.domain.model.EmbeddingDimension
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import com.pocketrag.app.ingestion.MediaBucketInfo
import com.pocketrag.app.worker.IndexingNotificationManager
import com.pocketrag.app.worker.IndexingProgress
import com.pocketrag.app.worker.IndexingScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val preferences: UserPreferences = UserPreferences(),
    val stats: IndexStats = IndexStats(),
    val modelStates: Map<ModelId, ModelFileState> = emptyMap(),
    val availableBuckets: List<MediaBucketInfo> = emptyList(),
    val indexingProgress: IndexingProgress = IndexingProgress(),
    val hasPhotoPermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val hasSharedFolderDirectAccess: Boolean = false,
    val sharedFolderDisplayPath: String = SharedModelFolder.DISPLAY_PATH,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val preferencesRepository: PreferencesRepository,
    private val vectorStore: VectorStoreRepository,
    private val modelDownloadManager: ModelDownloadManager,
    private val modelManager: ModelManager,
    private val extractor: DocumentAndMediaExtractor,
    private val indexingScheduler: IndexingScheduler,
    private val notificationManager: IndexingNotificationManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                preferencesRepository.preferencesFlow,
                vectorStore.observeStats(),
                modelDownloadManager.modelStates,
                indexingScheduler.observeProgress(),
            ) { prefs, stats, models, progress ->
                _uiState.update { current ->
                    current.copy(
                        preferences = prefs,
                        stats = stats,
                        modelStates = models,
                        indexingProgress = progress,
                        hasPhotoPermission = extractor.hasPhotoPermission(),
                        hasNotificationPermission = notificationManager.hasNotificationPermission(),
                        hasSharedFolderDirectAccess = modelDownloadManager.hasSharedFolderDirectAccess(),
                    )
                }
            }.collect {}
        }
        refreshBuckets()
    }

    fun refreshNotificationPermission() {
        _uiState.update {
            it.copy(hasNotificationPermission = notificationManager.hasNotificationPermission())
        }
    }

    fun refreshSharedFolderState() {
        val wasEmbedderReady = _uiState.value.modelStates[ModelId.EMBEDDING_GEMMA_2] is ModelFileState.Ready
        modelDownloadManager.refreshStates()
        val isEmbedderNowReady = modelDownloadManager.isModelReady(ModelId.EMBEDDING_GEMMA_2)
        _uiState.update {
            it.copy(
                hasPhotoPermission = extractor.hasPhotoPermission(),
                hasNotificationPermission = notificationManager.hasNotificationPermission(),
                hasSharedFolderDirectAccess = modelDownloadManager.hasSharedFolderDirectAccess(),
            )
        }
        if (!wasEmbedderReady && isEmbedderNowReady) {
            viewModelScope.launch {
                val hasMediaOrDocs = extractor.hasPhotoPermission() ||
                    preferencesRepository.getSnapshot().safFolderUris.isNotEmpty()
                if (hasMediaOrDocs) {
                    indexingScheduler.enqueueIndexing(forceReindex = false)
                }
            }
        }
    }

    fun moveModelToSharedFolder(id: ModelId) {
        viewModelScope.launch {
            modelManager.unloadModel(id)
            modelDownloadManager.moveModelToSharedFolder(id)
        }
    }

    fun refreshBuckets() {
        viewModelScope.launch {
            val buckets = extractor.discoverPhotoBuckets()
            _uiState.update {
                it.copy(
                    availableBuckets = buckets,
                    hasPhotoPermission = extractor.hasPhotoPermission(),
                )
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

    fun cancelDownload(id: ModelId) {
        modelDownloadManager.cancelTransfer(id)
    }

    fun importModel(id: ModelId, uri: Uri) {
        viewModelScope.launch {
            modelManager.unloadModel(id)
            val res = modelDownloadManager.importModelFromUri(id, uri)
            if (res.isSuccess && id == ModelId.EMBEDDING_GEMMA_2) {
                indexingScheduler.enqueueIndexing(forceReindex = false)
            }
        }
    }

    fun deleteModel(id: ModelId) {
        viewModelScope.launch {
            modelManager.unloadModel(id)
            modelDownloadManager.deleteModel(id)
        }
    }

    fun saveHuggingFaceToken(token: String) {
        viewModelScope.launch {
            preferencesRepository.setHuggingFaceToken(token)
        }
    }

    fun reindexAll() {
        viewModelScope.launch {
            indexingScheduler.enqueueIndexing(forceReindex = true)
        }
    }

    fun clearIndex() {
        viewModelScope.launch {
            indexingScheduler.cancelIndexing()
            vectorStore.clearAll()
        }
    }

    fun setPhotoAutoIndex(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setPhotoAutoIndexEnabled(enabled)
            if (enabled) indexingScheduler.enqueueIndexing(forceReindex = false)
        }
    }

    fun toggleMediaBucket(bucketName: String) {
        viewModelScope.launch {
            val current = _uiState.value.preferences.selectedMediaBuckets
            val allNames = _uiState.value.availableBuckets.map { it.bucketName }.toSet()
            val effective = current.ifEmpty { allNames }
            val updated = if (bucketName in effective) {
                effective - bucketName
            } else {
                effective + bucketName
            }
            if (updated.isEmpty()) return@launch
            val toPersist = if (updated.size >= allNames.size) emptySet() else updated
            preferencesRepository.setSelectedMediaBuckets(toPersist)
        }
    }

    fun addSafFolder(treeUri: Uri) {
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

    fun removeSafFolder(uriString: String) {
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        viewModelScope.launch {
            preferencesRepository.removeSafFolderUri(uriString)
            indexingScheduler.enqueueIndexing(forceReindex = false)
        }
    }

    fun confirmDimensionChange(newDimension: EmbeddingDimension) {
        viewModelScope.launch {
            preferencesRepository.setEmbeddingDimension(newDimension)
            indexingScheduler.enqueueIndexing(forceReindex = true)
        }
    }

    fun setIndexOnlyWhileCharging(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setIndexOnlyWhileCharging(enabled)
        }
    }

    fun setAutoOcrScreenshots(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutoOcrScreenshots(enabled)
        }
    }
}
