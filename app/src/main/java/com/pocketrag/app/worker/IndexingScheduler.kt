package com.pocketrag.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pocketrag.app.data.preferences.PreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IndexingScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: PreferencesRepository,
    private val progressRepository: IndexingProgressRepository,
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    suspend fun enqueueIndexing(forceReindex: Boolean = false) {
        val prefs = preferencesRepository.getSnapshot()
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(prefs.indexOnlyWhileCharging)
            .build()

        val request = OneTimeWorkRequestBuilder<IndexingWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(IndexingWorker.KEY_FORCE_REINDEX to forceReindex))
            .build()

        val policy = if (forceReindex) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        workManager.enqueueUniqueWork(IndexingWorker.UNIQUE_WORK_NAME, policy, request)
    }

    fun pauseIndexing() {
        progressRepository.markPaused()
        workManager.cancelUniqueWork(IndexingWorker.UNIQUE_WORK_NAME)
    }

    suspend fun resumeIndexing() {
        enqueueIndexing(forceReindex = false)
    }

    fun cancelIndexing() {
        workManager.cancelUniqueWork(IndexingWorker.UNIQUE_WORK_NAME)
        progressRepository.markIdle()
    }
}
