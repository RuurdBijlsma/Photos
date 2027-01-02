package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.core.database.dao.HashedLocalRowRef
import dev.ruurd.photos.core.database.dao.LocalRowRef
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.time.YearMonth

interface MediaRepository {
    fun getTimelineStage1(limitMonths: Int = 2): Flow<List<TimelineMediaProjection>>
    fun getTimelineStage2(): Flow<List<TimelineMediaProjection>>
    fun getTimelineMonthCounts(): Flow<Map<YearMonth, Int>> = emptyFlow()

    suspend fun getById(id: String): MediaEntity?
    suspend fun getByIds(ids: List<String>): List<MediaEntity>
    suspend fun getByLocalContentUris(uris: List<String>): List<MediaEntity>
    suspend fun getAllByCloudId(cloudId: String): List<MediaEntity>
    suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity>
    suspend fun getLocalRows(isVideo: Boolean): List<MediaEntity>
    suspend fun getLocalRowRefs(isVideo: Boolean): List<LocalRowRef>
    suspend fun findBySizesAndStatus(sizeBytes: List<Long>, syncStatus: SyncStatus): List<MediaEntity>
    suspend fun getAllCloudIds(): List<String>

    fun getTimelineByBucket(bucketId: String): Flow<List<TimelineMediaProjection>>

    /** `LOCAL_ONLY` rows in a `backup_enabled` folder that are not suppressed. */
    suspend fun getAutoBackupCandidates(): List<MediaEntity>

    /** `SYNCED` rows that still have a phone copy, for `FreeUpSpaceUseCase`. */
    suspend fun getSyncedWithLocalUri(): List<MediaEntity>

    /** Slim projection of `LOCAL_ONLY` rows that have a BLAKE3 digest, for Bin restore hash re-linking. */
    suspend fun getHashedLocalOnlyRows(): List<HashedLocalRowRef>

    suspend fun updateBlake3Hash(id: String, hash: String?)
    suspend fun clearAutoBackupSuppressed(ids: List<String>)
    suspend fun suppressAutoBackup(ids: List<String>) = Unit

    suspend fun upsert(media: MediaEntity)
    suspend fun upsertAll(mediaList: List<MediaEntity>)
    suspend fun deleteById(id: String)
    suspend fun transitionToLocalOnlyByCloudIds(cloudIds: List<String>)
    suspend fun deleteCloudOnlyByCloudIds(cloudIds: List<String>)
    suspend fun clearAll()
    suspend fun <T> withTransaction(block: suspend () -> T): T
}
