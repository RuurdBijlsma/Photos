package dev.ruurd.photos.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.ruurd.photos.core.network.SessionManager
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.AuthState
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.ScanLocalMediaUseCase
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class LocalScanWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    private val sessionManager: SessionManager,
    private val scanLocalMediaUseCase: ScanLocalMediaUseCase,
    private val enqueueBackupUseCase: EnqueueBackupUseCase,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (sessionManager.awaitAuthState() !is AuthState.Authenticated ||
            !sessionManager.isSessionActive
        ) {
            return Result.success()
        }
        val access = MediaPermissions.read(applicationContext)
        if (!access.hasAnyAccess) {
            return Result.success()
        }

        try {
            val scanResult = scanLocalMediaUseCase(access)
            if (scanResult.isSuccess &&
                !isStopped &&
                sessionManager.isSessionActive
            ) {
                enqueueBackupUseCase.enqueueAutoBackup()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep trigger armed even if a transient scan error occurred.
        }

        if (inputData.getBoolean(KEY_RESCHEDULE_TRIGGER, false) &&
            !isStopped &&
            sessionManager.isSessionActive &&
            MediaPermissions.read(applicationContext).hasAnyAccess
        ) {
            // This worker is still RUNNING, so KEEP would drop the next TriggerContentUri request.
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(
                WorkManagerBackupScheduler.LOCAL_SCAN_TRIGGER_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                buildTriggerRequest(),
            )
        }

        return Result.success()
    }

    companion object {
        const val KEY_RESCHEDULE_TRIGGER = "reschedule_trigger"
        private const val TRIGGER_UPDATE_DELAY_SECONDS = 3L
        private const val TRIGGER_MAX_DELAY_SECONDS = 10L
        private const val PERIODIC_INTERVAL_HOURS = 6L

        fun buildTriggerRequest(): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .setTriggerContentUpdateDelay(TRIGGER_UPDATE_DELAY_SECONDS, TimeUnit.SECONDS)
                .setTriggerContentMaxDelay(TRIGGER_MAX_DELAY_SECONDS, TimeUnit.SECONDS)
                .build()
            return OneTimeWorkRequestBuilder<LocalScanWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_RESCHEDULE_TRIGGER to true))
                .build()
        }

        fun buildPeriodicRequest(): PeriodicWorkRequest = PeriodicWorkRequestBuilder<LocalScanWorker>(
            PERIODIC_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setInputData(workDataOf(KEY_RESCHEDULE_TRIGGER to false))
            .build()
    }
}
