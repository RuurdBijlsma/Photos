package dev.ruurd.photos.work

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.ruurd.photos.R
import dev.ruurd.photos.core.network.SessionManager
import dev.ruurd.photos.core.network.tus.TusProgress
import dev.ruurd.photos.domain.model.AuthState

class UploadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val sessionManager: SessionManager,
    private val uploadQueueRunner: UploadQueueRunner,
) : CoroutineWorker(appContext, workerParams) {

    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)

    override suspend fun doWork(): Result {
        if (sessionManager.awaitAuthState() !is AuthState.Authenticated) {
            return Result.success()
        }

        val foregroundManual = inputData.getBoolean(KEY_FOREGROUND_MANUAL, false)
        var foregroundActive = false
        if (foregroundManual) {
            ensureNotificationChannel()
            try {
                setForeground(createForegroundInfo(progress = null))
                foregroundActive = true
            } catch (_: ForegroundServiceStartNotAllowedException) {
                // App moved out of an FGS-eligible state; run as a normal constrained WorkManager job.
            }
        }

        var lastNotifyMs = 0L
        val outcome = uploadQueueRunner.runBatch(
            foregroundManual = foregroundManual,
            onProgress = { progress ->
                if (foregroundActive) {
                    val now = System.currentTimeMillis()
                    if (now - lastNotifyMs >= NOTIFICATION_UPDATE_INTERVAL_MS ||
                        progress.bytesUploaded >= progress.totalBytes
                    ) {
                        lastNotifyMs = now
                        try {
                            notificationManager?.notify(NOTIFICATION_ID, buildNotification(progress))
                        } catch (_: SecurityException) {
                            // POST_NOTIFICATIONS was denied; ForegroundInfo still satisfies FGS contract.
                        }
                    }
                }
            },
        )

        return when (outcome) {
            UploadBatchOutcome.SUCCESS, UploadBatchOutcome.UNAUTHENTICATED -> Result.success()
            UploadBatchOutcome.RETRY -> Result.retry()
        }
    }

    private fun ensureNotificationChannel() {
        val manager = notificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Photo & video backups",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows progress during manual photo and video backups"
        }
        manager.createNotificationChannel(channel)
    }

    private fun createForegroundInfo(progress: TusProgress?): ForegroundInfo = ForegroundInfo(
        NOTIFICATION_ID,
        buildNotification(progress),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    private fun buildNotification(progress: TusProgress?): Notification {
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cloud_upload)
            .setContentTitle("Backing up media")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (progress != null && progress.totalBytes > 0L) {
            val percent = ((progress.bytesUploaded * 100L) / progress.totalBytes).toInt().coerceIn(0, 100)
            builder.setContentText("Uploading ($percent%)")
                .setProgress(100, percent, false)
        } else {
            builder.setContentText("Preparing upload...")
                .setProgress(0, 0, true)
        }
        return builder.build()
    }

    companion object {
        const val KEY_FOREGROUND_MANUAL = "foreground_manual"
        private const val CHANNEL_ID = "ruurd_photos_uploads"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 500L
    }
}
