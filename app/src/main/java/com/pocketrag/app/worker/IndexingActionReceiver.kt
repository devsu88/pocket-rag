package com.pocketrag.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pocketrag.app.ai.ModelId
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles Pause / Resume / Retry indexing actions and Cancel model download actions
 * tapped directly from PocketRAG's background notifications, even when the UI is closed.
 */
@AndroidEntryPoint
class IndexingActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_PAUSE = "com.pocketrag.app.action.PAUSE_INDEXING"
        const val ACTION_RESUME = "com.pocketrag.app.action.RESUME_INDEXING"
        const val ACTION_RETRY = "com.pocketrag.app.action.RETRY_INDEXING"
        const val ACTION_CANCEL_MODEL_DOWNLOAD = "com.pocketrag.app.action.CANCEL_MODEL_DOWNLOAD"
        const val EXTRA_MODEL_ID = "extra_model_id"
    }

    @Inject
    lateinit var indexingScheduler: IndexingScheduler

    @Inject
    lateinit var modelDownloadScheduler: ModelDownloadScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_PAUSE -> indexingScheduler.pauseIndexing()
                    ACTION_RESUME, ACTION_RETRY -> indexingScheduler.resumeIndexing()
                    ACTION_CANCEL_MODEL_DOWNLOAD -> {
                        val rawId = intent.getStringExtra(EXTRA_MODEL_ID)
                        val modelId = rawId?.let { runCatching { ModelId.valueOf(it) }.getOrNull() }
                        if (modelId != null) {
                            modelDownloadScheduler.cancelDownload(modelId)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
