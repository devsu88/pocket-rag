package com.pocketrag.app.worker

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelId
import com.pocketrag.app.ai.ModelRegistry
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.ingestion.DocumentAndMediaExtractor
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Resilient background foreground worker (`dataSync`) that downloads `.litertlm` model weights
 * with HTTP Range continuation so large transfers (~370 MB – 2.41 GB) survive back-navigation,
 * screen lock, and app closure.
 */
@HiltWorker
class ModelDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val modelDownloadManager: ModelDownloadManager,
    private val notificationManager: IndexingNotificationManager,
    private val indexingScheduler: IndexingScheduler,
    private val extractor: DocumentAndMediaExtractor,
    private val preferencesRepository: PreferencesRepository,
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "ModelDownloadWorker"
        const val KEY_MODEL_ID = "model_id"
        private const val NOTIFICATION_THROTTLE_MS = 1_000L
        private const val MAX_AUTO_RETRIES = 3

        fun uniqueWorkName(id: ModelId): String = "pocketrag_model_download_${id.name}"
    }

    private fun parseModelId(): ModelId? {
        val raw = inputData.getString(KEY_MODEL_ID) ?: return null
        return runCatching { ModelId.valueOf(raw) }.getOrNull()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val id = parseModelId() ?: ModelId.EMBEDDING_GEMMA_2
        val spec = ModelRegistry.specFor(id)
        return notificationManager.createModelDownloadForegroundInfo(
            modelId = id,
            modelName = spec.shortName,
            progressPercent = 0,
            downloadedBytes = 0L,
            totalBytes = spec.approxSizeBytes,
        )
    }

    override suspend fun doWork(): Result {
        val id = parseModelId() ?: return Result.failure()
        val spec = ModelRegistry.specFor(id)

        promoteToForegroundSafely(id, spec.shortName, 0, 0L, spec.approxSizeBytes)

        var lastNotifyMs = 0L
        return try {
            val downloadResult = modelDownloadManager.downloadModel(
                id = id,
                onProgressUpdate = { progress, downloaded, total ->
                    val now = SystemClock.elapsedRealtime()
                    val pct = (progress * 100f).toInt().coerceIn(0, 100)
                    if (now - lastNotifyMs >= NOTIFICATION_THROTTLE_MS || pct == 100) {
                        lastNotifyMs = now
                        notificationManager.updateModelDownloadProgress(
                            modelId = id,
                            modelName = spec.shortName,
                            progressPercent = pct,
                            downloadedBytes = downloaded,
                            totalBytes = total,
                        )
                    }
                },
            )

            if (downloadResult.isSuccess) {
                notificationManager.notifyModelDownloadCompleted(id, spec.shortName)
                if (id == ModelId.EMBEDDING_GEMMA_2) {
                    val hasSources = extractor.hasPhotoPermission() ||
                        preferencesRepository.getSnapshot().safFolderUris.isNotEmpty()
                    if (hasSources) {
                        indexingScheduler.enqueueIndexing(forceReindex = false)
                    }
                }
                Result.success()
            } else {
                val err = downloadResult.exceptionOrNull()
                val message = err?.message ?: "Model download failed."
                val isNonRetryable = message.contains("HTTP 401") ||
                    message.contains("HTTP 403") ||
                    message.contains("HTTP 404") ||
                    message.contains("Not enough free storage") ||
                    message.contains("integrity check")

                if (!isNonRetryable && err is IOException && runAttemptCount < MAX_AUTO_RETRIES) {
                    notificationManager.cancelModelDownloadNotification(id)
                    Result.retry()
                } else {
                    notificationManager.notifyModelDownloadFailed(
                        modelId = id,
                        modelName = spec.shortName,
                        reason = sanitizeNotificationReason(message),
                    )
                    Result.failure()
                }
            }
        } catch (ce: CancellationException) {
            notificationManager.cancelModelDownloadNotification(id)
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Model download worker failed for $id: ${t.javaClass.simpleName}")
            notificationManager.notifyModelDownloadFailed(
                modelId = id,
                modelName = spec.shortName,
                reason = "Open PocketRAG to resume the download where it left off.",
            )
            Result.failure()
        }
    }

    private fun sanitizeNotificationReason(rawMessage: String): String = when {
        rawMessage.contains("Not enough free storage") -> "Not enough free storage space to save model."
        rawMessage.contains("HTTP 401") || rawMessage.contains("HTTP 403") ->
            "Access denied. Open Settings to configure download access or import locally."
        rawMessage.contains("integrity check") -> "Downloaded file failed integrity check. Tap to retry."
        else -> "Download paused due to a network or storage interruption. Open PocketRAG to resume."
    }

    private suspend fun promoteToForegroundSafely(
        id: ModelId,
        modelName: String,
        progressPercent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
    ) {
        runCatching {
            setForeground(
                notificationManager.createModelDownloadForegroundInfo(
                    modelId = id,
                    modelName = modelName,
                    progressPercent = progressPercent,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes,
                ),
            )
        }.onFailure { err ->
            Log.w(TAG, "Model download foreground promotion skipped: ${err.javaClass.simpleName}")
        }
    }
}
