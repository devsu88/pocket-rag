package com.pocketrag.app.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelId
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules and cancels background [ModelDownloadWorker] jobs so `.litertlm` transfers
 * continue reliably across screen navigation and app closure.
 */
@Singleton
class ModelDownloadScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val modelDownloadManager: ModelDownloadManager,
    private val notificationManager: IndexingNotificationManager,
) {
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    fun enqueueDownload(
        id: ModelId,
        requireUnmetered: Boolean = false,
    ) {
        modelDownloadManager.markQueued(id, waitingForWifi = requireUnmetered)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to id.name))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniqueWork(
            ModelDownloadWorker.uniqueWorkName(id),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun cancelDownload(id: ModelId) {
        workManager.cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(id))
        modelDownloadManager.cancelTransfer(id)
        notificationManager.cancelModelDownloadNotification(id)
    }
}
