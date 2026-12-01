package dev.ruurd.photos.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dev.ruurd.photos.domain.repository.BackupNetworkType
import dev.ruurd.photos.domain.repository.BackupWorkConstraints
import dev.ruurd.photos.domain.repository.BackupWorkScheduler
import dev.ruurd.photos.domain.repository.UploadWorkPolicy
import dev.ruurd.photos.domain.repository.UploadWorkState
import java.util.concurrent.TimeUnit

class WorkManagerBackupScheduler(context: Context) : BackupWorkScheduler {

    private val appContext = context.applicationContext

    // Resolved lazily so cold start and container construction never initialize WorkManager.
    private val workManager: WorkManager
        get() = WorkManager.getInstance(appContext)

    override suspend fun currentUploadWorkState(): UploadWorkState {
        val infos = workManager.getWorkInfosForUniqueWork(UPLOAD_WORK_NAME).await()
        return when {
            infos.any { it.state == WorkInfo.State.RUNNING } -> UploadWorkState.RUNNING

            infos.any {
                it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
            } -> UploadWorkState.ENQUEUED

            else -> UploadWorkState.NONE
        }
    }

    override suspend fun hasPendingUploadSuccessor(): Boolean {
        val infos = workManager.getWorkInfosForUniqueWork(UPLOAD_WORK_NAME).await()
        return infos.any {
            it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
        }
    }

    override suspend fun enqueueUpload(
        policy: UploadWorkPolicy,
        constraints: BackupWorkConstraints,
        foregroundManual: Boolean,
    ) {
        val wmNetworkType = when (constraints.networkType) {
            BackupNetworkType.UNMETERED -> NetworkType.UNMETERED
            BackupNetworkType.NOT_ROAMING -> NetworkType.NOT_ROAMING
            BackupNetworkType.CONNECTED -> NetworkType.CONNECTED
        }
        val wmConstraints = Constraints.Builder()
            .setRequiredNetworkType(wmNetworkType)
            .setRequiresCharging(constraints.requiresCharging)
            .build()

        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(wmConstraints)
            .setInputData(workDataOf(UploadWorker.KEY_FOREGROUND_MANUAL to foregroundManual))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_DELAY_SECONDS, TimeUnit.SECONDS)
            .build()

        val existingPolicy = when (policy) {
            UploadWorkPolicy.KEEP -> ExistingWorkPolicy.KEEP

            UploadWorkPolicy.REPLACE -> ExistingWorkPolicy.REPLACE

            UploadWorkPolicy.APPEND_OR_REPLACE -> {
                if (hasPendingUploadSuccessor()) {
                    ExistingWorkPolicy.KEEP
                } else {
                    ExistingWorkPolicy.APPEND_OR_REPLACE
                }
            }
        }

        workManager.enqueueUniqueWork(UPLOAD_WORK_NAME, existingPolicy, request)
    }

    override fun ensureLocalScanScheduled() {
        workManager.enqueueUniqueWork(
            LOCAL_SCAN_TRIGGER_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            LocalScanWorker.buildTriggerRequest(),
        )
        workManager.enqueueUniquePeriodicWork(
            LOCAL_SCAN_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            LocalScanWorker.buildPeriodicRequest(),
        )
    }

    override suspend fun cancelAllWork() {
        workManager.cancelAllWork().result.await()
        workManager.pruneWork().result.await()
    }

    companion object {
        const val UPLOAD_WORK_NAME = "ruurd_photos_upload_queue"
        const val LOCAL_SCAN_TRIGGER_WORK_NAME = "ruurd_photos_local_scan_trigger"
        const val LOCAL_SCAN_PERIODIC_WORK_NAME = "ruurd_photos_local_scan_periodic"
        private const val BACKOFF_DELAY_SECONDS = 30L
    }
}
