package dev.ruurd.photos.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.UploadHistoryDao
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import dev.ruurd.photos.domain.repository.UploadHistoryStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

class UploadHistoryRepositoryImpl(
    private val database: AppDatabase,
    private val uploadHistoryDao: UploadHistoryDao,
    private val dispatchers: AppDispatchers,
) : UploadHistoryStore {

    override fun observeRecent(limit: Int): Flow<List<UploadHistoryEntity>> = uploadHistoryDao.observeRecent(limit)
        .distinctUntilChanged()
        .flowOn(dispatchers.io)

    override fun observeCount(): Flow<Int> = uploadHistoryDao.observeCount()
        .distinctUntilChanged()
        .flowOn(dispatchers.io)

    override suspend fun record(entry: UploadHistoryEntity) {
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                uploadHistoryDao.insert(entry)
                uploadHistoryDao.trimToLatest(UploadHistoryStore.DEFAULT_HISTORY_LIMIT)
            }
        }
    }

    override suspend fun recordAll(entries: List<UploadHistoryEntity>) {
        if (entries.isEmpty()) return
        database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                uploadHistoryDao.insertAll(entries)
                uploadHistoryDao.trimToLatest(UploadHistoryStore.DEFAULT_HISTORY_LIMIT)
            }
        }
    }

    override suspend fun deleteById(id: Long) = uploadHistoryDao.deleteById(id)

    override suspend fun clearAll() = uploadHistoryDao.clearAll()
}
