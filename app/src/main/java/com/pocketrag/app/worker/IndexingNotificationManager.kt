package com.pocketrag.app.worker

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.pocketrag.app.MainActivity
import com.pocketrag.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class NotificationCopy(
    val title: String,
    val text: String,
)

/**
 * Pure, privacy-safe notification text formatter. Never includes filenames, paths,
 * OCR text, or personal content so lock-screen previews never leak private data.
 */
object IndexingNotificationFormatter {

    fun progressCopy(processed: Int, total: Int, stageLabel: String): NotificationCopy {
        val safeProcessed = processed.coerceAtLeast(0)
        val safeTotal = total.coerceAtLeast(0)
        val text = if (safeTotal > 0) {
            val pct = ((safeProcessed.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f) * 100f).toInt()
            "Saved $safeProcessed of $safeTotal items offline ($pct%) • Safe to close app"
        } else {
            stageLabel.ifBlank { "Scanning local photos and documents..." }
        }
        return NotificationCopy(
            title = "PocketRAG indexing in background",
            text = text,
        )
    }

    fun completedCopy(newlyIndexed: Int, totalOffline: Int): NotificationCopy {
        val text = if (newlyIndexed > 0) {
            "Indexed $newlyIndexed new items. %,d items are now searchable offline.".format(totalOffline)
        } else {
            "Your offline index is up to date (%,d items ready).".format(totalOffline)
        }
        return NotificationCopy(
            title = "Offline index ready",
            text = text,
        )
    }

    fun pausedCopy(savedCount: Int, totalCount: Int): NotificationCopy {
        val text = if (totalCount > 0) {
            "Saved $savedCount of $totalCount items. Resume anytime without losing progress."
        } else {
            "Progress saved safely. Tap Resume to continue indexing."
        }
        return NotificationCopy(
            title = "Indexing paused",
            text = text,
        )
    }

    fun errorCopy(savedCount: Int, reason: String?): NotificationCopy {
        val prefix = if (savedCount > 0) {
            "Saved $savedCount items before stopping. "
        } else {
            ""
        }
        val detail = reason?.take(120)?.takeIf { it.isNotBlank() }
            ?: "Tap Retry to resume background indexing."
        return NotificationCopy(
            title = "Background indexing interrupted",
            text = "$prefix$detail",
        )
    }
}

@Singleton
class IndexingNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        const val CHANNEL_PROGRESS_ID = "pocketrag_indexing_progress"
        const val CHANNEL_ALERTS_ID = "pocketrag_indexing_alerts"

        const val NOTIFICATION_ID_PROGRESS = 4101
        const val NOTIFICATION_ID_ALERT = 4102

        private const val REQ_OPEN_APP = 100
        private const val REQ_PAUSE = 101
        private const val REQ_RESUME = 102
        private const val REQ_RETRY = 103
    }

    fun ensureChannels() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS_ID,
            "Background Indexing Progress",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Silent ongoing progress while PocketRAG indexes local files in the background."
            setShowBadge(false)
        }

        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS_ID,
            "Indexing Alerts",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Alerts when offline indexing finishes, pauses, or needs attention."
        }

        manager.createNotificationChannel(progressChannel)
        manager.createNotificationChannel(alertsChannel)
    }

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun createForegroundInfo(
        processed: Int,
        total: Int,
        stageLabel: String,
    ): ForegroundInfo {
        ensureChannels()
        val notification = buildProgressNotification(processed, total, stageLabel)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID_PROGRESS,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID_PROGRESS, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun updateProgressNotification(processed: Int, total: Int, stageLabel: String) {
        if (!hasNotificationPermission()) return
        ensureChannels()
        val notification = buildProgressNotification(processed, total, stageLabel)
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_PROGRESS, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyCompleted(newlyIndexed: Int, totalOffline: Int) {
        if (!hasNotificationPermission()) return
        ensureChannels()
        val copy = IndexingNotificationFormatter.completedCopy(newlyIndexed, totalOffline)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_stat_pocketrag)
            .setContentTitle(copy.title)
            .setContentText(copy.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.text))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_ALERT, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyPaused(savedCount: Int, totalCount: Int) {
        if (!hasNotificationPermission()) return
        ensureChannels()
        val copy = IndexingNotificationFormatter.pausedCopy(savedCount, totalCount)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_stat_pocketrag)
            .setContentTitle(copy.title)
            .setContentText(copy.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.text))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                0,
                "Resume",
                actionPendingIntent(IndexingActionReceiver.ACTION_RESUME, REQ_RESUME),
            )
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_ALERT, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun notifyError(savedCount: Int, reason: String?) {
        if (!hasNotificationPermission()) return
        ensureChannels()
        val copy = IndexingNotificationFormatter.errorCopy(savedCount, reason)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(R.drawable.ic_stat_pocketrag)
            .setContentTitle(copy.title)
            .setContentText(copy.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.text))
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                0,
                "Retry",
                actionPendingIntent(IndexingActionReceiver.ACTION_RETRY, REQ_RETRY),
            )
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_ALERT, notification)
        }
    }

    fun cancelAlertNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_ALERT)
        }
    }

    private fun buildProgressNotification(
        processed: Int,
        total: Int,
        stageLabel: String,
    ): Notification {
        val copy = IndexingNotificationFormatter.progressCopy(processed, total, stageLabel)
        val indeterminate = total <= 0
        return NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_stat_pocketrag)
            .setContentTitle(copy.title)
            .setContentText(copy.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(total.coerceAtLeast(0), processed.coerceAtLeast(0), indeterminate)
            .setContentIntent(openAppPendingIntent())
            .addAction(
                0,
                "Pause",
                actionPendingIntent(IndexingActionReceiver.ACTION_PAUSE, REQ_PAUSE),
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, IndexingActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
