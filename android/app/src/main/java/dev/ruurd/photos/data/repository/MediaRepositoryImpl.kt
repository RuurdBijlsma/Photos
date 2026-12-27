package dev.ruurd.photos.data.repository

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.AppDatabase
import dev.ruurd.photos.core.database.dao.HashedLocalRowRef
import dev.ruurd.photos.core.database.dao.LocalRowRef
import dev.ruurd.photos.core.database.dao.MediaDao
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.YearMonth

class MediaRepositoryImpl(
    private val database: AppDatabase,
    private val mediaDao: MediaDao,
    private val dispatchers: AppDispatchers,
) : MediaRepository {

    override fun getTimelineStage1(limitMonths: Int): Flow<List<TimelineMediaProjection>> = mediaDao.getTimelineStage1(limitMonths).flowOn(dispatchers.io)

    override fun getTimelineStage2(): Flow<List<TimelineMediaProjection>> = mediaDao.getTimelineStage2().flowOn(dispatchers.io)

    override fun getTimelineMonthCounts(): Flow<Map<YearMonth, Int>> = mediaDao.getTimelineMonthCounts()
        .map { rows ->
            buildMap(rows.size) {
                for (row in rows) {
                    val month = row.yearMonth % 100
                    if (month in 1..12) {
                        put(YearMonth.of(row.yearMonth / 100, month), row.count)
                    }
                }
            }
        }
        .flowOn(dispatchers.io)

    override fun getTimelineByBucket(bucketId: String): Flow<List<TimelineMediaProjection>> = mediaDao.getTimelineByBucket(bucketId).flowOn(dispatchers.io)

    override suspend fun getAutoBackupCandidates(): List<MediaEntity> = mediaDao.getAutoBackupCandidates()

    override suspend fun getSyncedWithLocalUri(): List<MediaEntity> = mediaDao.getSyncedWithLocalUri()

    override suspend fun getHashedLocalOnlyRows(): List<HashedLocalRowRef> = mediaDao.getHashedLocalOnlyRows()

    override suspend fun updateBlake3Hash(id: String, hash: String?) = mediaDao.updateBlake3Hash(id, hash)

    override suspend fun clearAutoBackupSuppressed(ids: List<String>) {
        if (ids.isEmpty()) return
        ids.chunked(BATCH_SIZE).forEach { chunk -> mediaDao.clearAutoBackupSuppressed(chunk) }
    }

    override suspend fun suppressAutoBackup(ids: List<String>) {
        if (ids.isEmpty()) return
        ids.chunked(BATCH_SIZE).forEach { chunk -> mediaDao.setAutoBackupSuppressed(chunk) }
    }

    override suspend fun getById(id: String): MediaEntity? = mediaDao.getById(id)

    override suspend fun getByIds(ids: List<String>): List<MediaEntity> {
        if (ids.isEmpty()) return emptyList()
        return ids.chunked(BATCH_SIZE).flatMap { chunk -> mediaDao.getByIds(chunk) }
    }

    override suspend fun getByLocalContentUris(uris: List<String>): List<MediaEntity> {
        if (uris.isEmpty()) return emptyList()
        return uris.chunked(BATCH_SIZE).flatMap { chunk -> mediaDao.getByLocalContentUris(chunk) }
    }

    override suspend fun getAllByCloudId(cloudId: String): List<MediaEntity> = mediaDao.getAllByCloudId(cloudId)

    override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> = if (cloudIds.isEmpty()) {
        emptyList()
    } else {
        cloudIds.chunked(BATCH_SIZE).flatMap { chunk -> mediaDao.getAllByCloudIds(chunk) }
    }

    override suspend fun getAllCloudIds(): List<String> = mediaDao.getAllCloudIds()

    override suspend fun getLocalRows(isVideo: Boolean): List<MediaEntity> = mediaDao.getLocalRows(isVideo)

    override suspend fun getLocalRowRefs(isVideo: Boolean): List<LocalRowRef> = mediaDao.getLocalRowRefs(isVideo)

    override suspend fun findBySizesAndStatus(
        sizeBytes: List<Long>,
        syncStatus: SyncStatus,
    ): List<MediaEntity> {
        if (sizeBytes.isEmpty()) return emptyList()
        val distinctSizes = sizeBytes.distinct()
        if (distinctSizes.size <= BATCH_SIZE) {
            return mediaDao.findBySizesAndStatus(distinctSizes, syncStatus)
        }
        return distinctSizes
            .chunked(BATCH_SIZE)
            .flatMap { chunk -> mediaDao.findBySizesAndStatus(chunk, syncStatus) }
            .sortedBy { it.id }
    }

    override suspend fun upsert(media: MediaEntity) = mediaDao.upsert(media)

    override suspend fun upsertAll(mediaList: List<MediaEntity>) {
        if (mediaList.isEmpty()) return
        mediaList.chunked(BATCH_SIZE).forEach { chunk -> mediaDao.upsertAll(chunk) }
    }

    override suspend fun deleteById(id: String) = mediaDao.deleteById(id)

    override suspend fun transitionToLocalOnlyByCloudIds(cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        cloudIds.chunked(BATCH_SIZE).forEach { chunk ->
            mediaDao.transitionToLocalOnlyByCloudIds(chunk)
        }
    }

    override suspend fun deleteCloudOnlyByCloudIds(cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        cloudIds.chunked(BATCH_SIZE).forEach { chunk ->
            mediaDao.deleteCloudOnlyByCloudIds(chunk)
        }
    }

    override suspend fun clearAll() = mediaDao.clearAll()

    override suspend fun <T> withTransaction(block: suspend () -> T): T = database.useWriterConnection { transactor ->
        transactor.immediateTransaction {
            block()
        }
    }

    private companion object {
        /** Keeps `IN (…)` bind counts well below SQLite's limit. */
        const val BATCH_SIZE = 500
    }
}
