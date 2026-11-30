package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import kotlinx.coroutines.flow.Flow

interface DeviceFolderRepository {
    fun observeAllFolders(): Flow<List<DeviceFolderEntity>>
    fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>>

    suspend fun getFolder(bucketId: String): DeviceFolderEntity?

    suspend fun upsertAll(folders: List<DeviceFolderEntity>)

    /** Enabling also shows the folder; disabling drops the auto uploads it queued. */
    suspend fun setBackupEnabled(bucketId: String, enabled: Boolean)

    suspend fun setShowInTimeline(bucketId: String, show: Boolean)
}
