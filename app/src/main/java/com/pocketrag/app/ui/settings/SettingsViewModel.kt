package com.pocketrag.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketrag.app.BuildConfig
import com.pocketrag.app.ai.DeviceCapabilityChecker
import com.pocketrag.app.ai.DeviceRamInfo
import com.pocketrag.app.ai.DownloadPreconditionResult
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
import com.pocketrag.app.ui.common.ModelDownloadPrompt
import com.pocketrag.app.worker.IndexingNotificationManager
import com.pocketrag.app.worker.IndexingProgress
import com.pocketrag.app.worker.IndexingScheduler
import com.pocketrag.app.worker.ModelDownloadScheduler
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
    val deviceRamInfo: DeviceRamInfo = DeviceRamInfo(),
    val hasPhotoPermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val supportsAllFilesAccess: Boolean = BuildConfig.SUPPORTS_ALL_FILES_ACCESS,
    val hasSharedFolderDirectAccess: Boolean = false,
    val sharedFolderDisplayPath: String = SharedModelFolder.DISPLAY_PATH,
    val pendingDownloadPrompt: ModelDownloadPrompt? = null,
    val modelActionNotice: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val preferencesRepository: PreferencesRepository,
    private val vectorStore: VectorStoreRepository,
    private val modelDownloadManager: ModelDownloadManager,
    private val modelDownloadScheduler: ModelDownloadScheduler,
    private val modelManager: ModelManager,
    private val extractor: DocumentAndMediaExtractor,
    private val indexingScheduler: IndexingScheduler,
    private val notificationManager: IndexingNotificationManager,
    deviceCapabilityChecker: DeviceCapabilityChecker,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(deviceRamInfo = deviceCapabilityChecker.getDeviceRamInfo()),
    )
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
            _uiState.update { it.copy(modelActionNotice = null) }
            modelManager.unloadModel(id)
            val res = modelDownloadManager.moveModelToSharedFolder(id)
            res.exceptionOrNull()?.message?.let { message ->
                _uiState.update { it.copy(modelActionNotice = message) }
            }
        }
    }

    fun dismissModelActionNotice() {
        _uiState.update { it.copy(modelActionNotice = null) }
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

    fun requestModelDownload(id: ModelId) {
        val state = _uiState.value
        if (!state.preferences.gemmaTermsAccepted) {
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
        _uiState.update { it.copy(pendingDownloadPrompt = null) }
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

    fun cancelDownload(id: ModelId) {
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

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setUseDynamicColor(enabled)
        }
    }
}
