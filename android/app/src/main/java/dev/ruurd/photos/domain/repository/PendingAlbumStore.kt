package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.dao.FlushablePendingAlbumAddition
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity

interface PendingAlbumStore {
    suspend fun insertAllIgnore(entries: List<PendingAlbumAdditionEntity>)
    suspend fun getByAlbumId(albumId: String): List<PendingAlbumAdditionEntity>
    suspend fun getFlushable(): List<FlushablePendingAlbumAddition>
    suspend fun deleteByAlbumAndMediaIds(albumId: String, mediaIds: List<String>)
    suspend fun deleteFlushedByCloudIds(albumId: String, cloudIds: List<String>)
    suspend fun reassignMediaId(oldMediaId: String, newMediaId: String)
    suspend fun pruneOrphaned()
    suspend fun clearAll()
}
