package dev.ruurd.photos.work

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import dev.ruurd.photos.di.AppContainer

class PhotosWorkerFactory(
    private val container: AppContainer,
) : WorkerFactory() {

    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? = when (workerClassName) {
        UploadWorker::class.java.name -> UploadWorker(
            appContext = appContext,
            workerParams = workerParameters,
            sessionManager = container.sessionManager,
            uploadQueueRunner = container.uploadQueueRunner,
            backupPreferencesSource = container.backupPreferencesStore,
            backupWorkScheduler = container.backupWorkScheduler,
        )

        LocalScanWorker::class.java.name -> LocalScanWorker(
            appContext = appContext,
            workerParams = workerParameters,
            sessionManager = container.sessionManager,
            scanLocalMediaUseCase = container.scanLocalMediaUseCase,
            enqueueBackupUseCase = container.enqueueBackupUseCase,
            backupWorkScheduler = container.backupWorkScheduler,
        )

        else -> null
    }
}
