package dev.ruurd.photos.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.DeviceFolderDao
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.dao.FolderCoverItem
import dev.ruurd.photos.core.database.dao.UploadQueueDao
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class DeviceFolderRepositoryImpl(
    private val database: AppDatabase,
    private val deviceFolderDao: DeviceFolderDao,
    private val uploadQueueDao: UploadQueueDao,
) : DeviceFolderRepository {

    override fun observeAllFolders(): Flow<List<DeviceFolderEntity>> = deviceFolderDao.observeAllFolders()

    override fun observeFolderSummaries(): Flow<List<DeviceFolderSummary>> = deviceFolderDao.observeFolderSummaries()

    override fun observeFolderCoverItems(): Flow<Map<String, List<FolderCoverItem>>> = deviceFolderDao.observeFolderCoverItems()
        .map { items -> items.groupBy { it.bucketId } }

    override suspend fun getFolder(bucketId: String): DeviceFolderEntity? = deviceFolderDao.getFolder(bucketId)

    override suspend fun upsertAll(folders: List<DeviceFolderEntity>) = deviceFolderDao.upsertAll(folders)

    override suspend fun setBackupEnabled(bucketId: String, enabled: Boolean) = database.useWriterConnection { transactor ->
        transactor.immediateTransaction {
            applyBackupEnabled(bucketId, enabled)
        }
    }

    override suspend fun updateFolderBackups(updates: Map<String, Boolean>) {
        if (updates.isEmpty()) return
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                for ((bucketId, enabled) in updates) {
                    applyBackupEnabled(bucketId, enabled)
                }
            }
        }
    }

    private suspend fun applyBackupEnabled(bucketId: String, enabled: Boolean) {
        deviceFolderDao.updateBackupEnabled(bucketId, enabled)
        if (!enabled) {
            uploadQueueDao.deleteQueuedAutoByBucket(bucketId)
        }
    }
}
