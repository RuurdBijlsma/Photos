package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.dao.FlushablePendingAlbumAddition
import dev.ruurd.photos.core.database.dao.PendingAlbumAdditionDao
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.domain.repository.PendingAlbumStore

class RoomPendingAlbumStore(
    private val dao: PendingAlbumAdditionDao,
) : PendingAlbumStore {

    override suspend fun insertAllIgnore(entries: List<PendingAlbumAdditionEntity>) {
        if (entries.isEmpty()) return
        entries.chunked(BATCH_SIZE).forEach { chunk -> dao.insertAllIgnore(chunk) }
    }

    override suspend fun getByAlbumId(albumId: String): List<PendingAlbumAdditionEntity> =
        dao.getByAlbumId(albumId)

    override suspend fun getFlushable(): List<FlushablePendingAlbumAddition> = dao.getFlushable()

    override suspend fun deleteByAlbumAndMediaIds(albumId: String, mediaIds: List<String>) {
        if (mediaIds.isEmpty()) return
        mediaIds.chunked(BATCH_SIZE).forEach { chunk ->
            dao.deleteByAlbumAndMediaIds(albumId, chunk)
        }
    }

    override suspend fun deleteFlushedByCloudIds(albumId: String, cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        cloudIds.chunked(BATCH_SIZE).forEach { chunk ->
            dao.deleteFlushedByCloudIds(albumId, chunk)
        }
    }

    override suspend fun reassignMediaId(oldMediaId: String, newMediaId: String) =
        dao.reassignMediaId(oldMediaId, newMediaId)

    override suspend fun pruneOrphaned() = dao.pruneOrphaned()

    override suspend fun clearAll() = dao.clearAll()

    private companion object {
        const val BATCH_SIZE = 500
    }
}
