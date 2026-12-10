package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import kotlinx.coroutines.flow.Flow

interface UploadHistoryStore {
    fun observeRecent(limit: Int = DEFAULT_HISTORY_LIMIT): Flow<List<UploadHistoryEntity>>

    fun observeCount(): Flow<Int>

    suspend fun record(entry: UploadHistoryEntity)

    suspend fun recordAll(entries: List<UploadHistoryEntity>)

    suspend fun deleteById(id: Long)

    suspend fun clearAll()

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 500
    }
}
