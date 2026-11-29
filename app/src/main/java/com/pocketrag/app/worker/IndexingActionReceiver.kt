package com.pocketrag.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles Pause / Resume / Retry actions tapped directly from PocketRAG's background
 * indexing notifications, even when the main UI activity is closed.
 */
@AndroidEntryPoint
class IndexingActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_PAUSE = "com.pocketrag.app.action.PAUSE_INDEXING"
        const val ACTION_RESUME = "com.pocketrag.app.action.RESUME_INDEXING"
        const val ACTION_RETRY = "com.pocketrag.app.action.RETRY_INDEXING"
    }

    @Inject
    lateinit var indexingScheduler: IndexingScheduler

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_PAUSE -> indexingScheduler.pauseIndexing()
                    ACTION_RESUME, ACTION_RETRY -> indexingScheduler.resumeIndexing()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
