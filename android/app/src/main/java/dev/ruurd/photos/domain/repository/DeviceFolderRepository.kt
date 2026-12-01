package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.dao.FolderCoverItem
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface DeviceFolderRepository {
    fun observeAllFolders(): Flow<List<DeviceFolderEntity>>
    fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>>
    fun observeFolderCoverItems(): Flow<Map<String, List<FolderCoverItem>>> = flowOf(emptyMap())

    suspend fun getFolder(bucketId: String): DeviceFolderEntity?

    suspend fun upsertAll(folders: List<DeviceFolderEntity>)

    /** Enabling also shows the folder; disabling drops the auto uploads it queued. */
    suspend fun setBackupEnabled(bucketId: String, enabled: Boolean)

    /** Applies multiple backup toggles inside a single Room transaction. */
    suspend fun updateFolderBackups(updates: Map<String, Boolean>) {
        updates.forEach { (bucketId, enabled) -> setBackupEnabled(bucketId, enabled) }
    }

    suspend fun setShowInTimeline(bucketId: String, show: Boolean)
}
