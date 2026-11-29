package com.pocketrag.app.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.pocketrag.app.data.preferences.PreferencesRepository
import com.pocketrag.app.data.repository.VectorStoreRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IndexingScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val vectorStore: VectorStoreRepository,
    private val progressRepository: IndexingProgressRepository,
    private val notificationManager: IndexingNotificationManager,
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    /**
     * Observes background indexing progress seamlessly across app restarts by combining
     * live in-process progress with persistent WorkManager [WorkInfo] progress data.
     */
    fun observeProgress(): Flow<IndexingProgress> = combine(
        progressRepository.progress,
        workManager.getWorkInfosForUniqueWorkFlow(IndexingWorker.UNIQUE_WORK_NAME),
    ) { inMemory, workInfos ->
        val activeInfo = workInfos.firstOrNull {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }
        when {
            inMemory.isRunning -> inMemory
            activeInfo != null -> {
                val processed = activeInfo.progress.getInt(IndexingWorker.KEY_PROCESSED, 0)
                val total = activeInfo.progress.getInt(IndexingWorker.KEY_TOTAL, 0)
                val stage = activeInfo.progress.getString(IndexingWorker.KEY_STAGE).orEmpty()
                    .ifBlank {
                        if (activeInfo.state == WorkInfo.State.ENQUEUED) {
                            "Waiting for charging / battery constraints..."
                        } else {
                            "Indexing in background..."
                        }
                    }
                IndexingProgress(
                    isRunning = true,
                    isPaused = false,
                    processedItems = processed,
                    totalItems = total,
                    currentStage = stage,
                )
            }

            else -> inMemory
        }
    }

    /**
     * Enqueues background foreground indexing. When [forceReindex] is true, cancels any
     * existing worker and clears the vector store ONCE before enqueueing an incremental run,
     * so closing the app or retrying never wipes newly indexed items.
     */
    suspend fun enqueueIndexing(forceReindex: Boolean = false) {
        notificationManager.ensureChannels()
        notificationManager.cancelAlertNotification()

        if (forceReindex) {
            workManager.cancelUniqueWork(IndexingWorker.UNIQUE_WORK_NAME)
            vectorStore.clearAll()
        }

        val prefs = preferencesRepository.getSnapshot()
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(prefs.indexOnlyWhileCharging)
            .build()

        val requestBuilder = OneTimeWorkRequestBuilder<IndexingWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)

        val policy = if (forceReindex) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        workManager.enqueueUniqueWork(
            IndexingWorker.UNIQUE_WORK_NAME,
            policy,
            requestBuilder.build(),
        )
    }

    fun pauseIndexing() {
        val current = progressRepository.progress.value
        progressRepository.markPaused()
        workManager.cancelUniqueWork(IndexingWorker.UNIQUE_WORK_NAME)
        notificationManager.notifyPaused(
            savedCount = current.processedItems,
            totalCount = current.totalItems,
        )
    }

    suspend fun resumeIndexing() {
        enqueueIndexing(forceReindex = false)
    }

    fun cancelIndexing() {
        workManager.cancelUniqueWork(IndexingWorker.UNIQUE_WORK_NAME)
        notificationManager.cancelAlertNotification()
        progressRepository.markIdle()
    }
}
