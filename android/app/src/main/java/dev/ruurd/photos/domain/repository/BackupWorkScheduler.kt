package dev.ruurd.photos.domain.repository

enum class BackupNetworkType {
    UNMETERED,
    NOT_ROAMING,
    CONNECTED,
}

data class BackupWorkConstraints(
    val networkType: BackupNetworkType,
    val requiresCharging: Boolean,
)

enum class UploadWorkPolicy {
    KEEP,
    REPLACE,
    APPEND_OR_REPLACE,
}

enum class UploadWorkState {
    NONE,
    ENQUEUED,
    RUNNING,
}

interface BackupWorkScheduler {
    suspend fun currentUploadWorkState(): UploadWorkState

    suspend fun hasPendingUploadSuccessor(): Boolean = false

    suspend fun hasPendingAutoUploadSuccessor(): Boolean = false

    suspend fun enqueueUpload(
        policy: UploadWorkPolicy,
        constraints: BackupWorkConstraints,
        foregroundManual: Boolean,
        overrideAutoConstraints: Boolean = false,
    )

    fun ensureLocalScanScheduled()

    fun rescheduleLocalScanTrigger() {}

    suspend fun cancelAllWork()
}
