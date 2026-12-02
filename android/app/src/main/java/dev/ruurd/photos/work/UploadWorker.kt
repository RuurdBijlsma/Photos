package dev.ruurd.photos.work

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
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.SessionManager
import dev.ruurd.photos.core.network.tus.TusProgress
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.usecase.toBackupWorkConstraints
import kotlinx.coroutines.CancellationException

class UploadWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val sessionManager: SessionManager,
    private val uploadQueueRunner: UploadQueueRunner,
    private val backupPreferencesSource: BackupPreferencesSource,
    private val backupWorkScheduler: BackupWorkScheduler,
) : CoroutineWorker(appContext, workerParams) {

    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)

    override suspend fun doWork(): Result {
        if (sessionManager.awaitAuthState() !is AuthState.Authenticated ||
            !sessionManager.isSessionActive
        ) {
            return Result.success()
        }

        val foregroundManual = inputData.getBoolean(KEY_FOREGROUND_MANUAL, false)
        val overrideAutoConstraints = inputData.getBoolean(KEY_OVERRIDE_AUTO_CONSTRAINTS, false)
        var foregroundActive = false
        if (foregroundManual) {
            ensureNotificationChannel()
            try {
                setForeground(createForegroundInfo(progress = null))
                foregroundActive = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                // Covers ForegroundServiceStartNotAllowedException and targetSdk 37 FGS type
                // restrictions; fall back to normal constrained WorkManager execution.
            }
        }

        var currentUploadUrl: String? = null
        var lastNotifyMs = 0L
        val outcome = uploadQueueRunner.runBatch(
            foregroundManual = foregroundManual,
            overrideAutoConstraints = overrideAutoConstraints,
            onProgress = { progress ->
                if (foregroundActive) {
                    val isNewFile = progress.tusUploadUrl != currentUploadUrl
                    currentUploadUrl = progress.tusUploadUrl
                    val now = System.currentTimeMillis()
                    if (isNewFile ||
                        now - lastNotifyMs >= NOTIFICATION_UPDATE_INTERVAL_MS ||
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

            UploadBatchOutcome.CONSTRAINTS_UNMET -> {
                if (!isStopped && sessionManager.isSessionActive) {
                    val prefs = backupPreferencesSource.current()
                    if (prefs.isAutoBackupEnabled) {
                        // Append a successor rather than REPLACE so this RUNNING worker finishes
                        // cleanly instead of cancelling itself right before returning success.
                        val policy = if (backupWorkScheduler.hasPendingUploadSuccessor()) {
                            UploadWorkPolicy.KEEP
                        } else {
                            UploadWorkPolicy.APPEND_OR_REPLACE
                        }
                        backupWorkScheduler.enqueueUpload(
                            policy = policy,
                            constraints = prefs.toBackupWorkConstraints(),
                            foregroundManual = false,
                        )
                    }
                }
                Result.success()
            }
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
        const val KEY_OVERRIDE_AUTO_CONSTRAINTS = "override_auto_constraints"
        private const val CHANNEL_ID = "ruurd_photos_uploads"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 500L
    }
}
