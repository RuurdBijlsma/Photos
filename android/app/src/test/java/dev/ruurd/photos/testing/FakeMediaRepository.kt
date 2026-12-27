package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.dao.HashedLocalRowRef
import dev.ruurd.photos.core.database.dao.LocalRowRef
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.time.YearMonth

/** In-memory repository mirroring the DAO semantics and unique constraints the use cases rely on. */
class FakeMediaRepository : MediaRepository {
    val items = mutableMapOf<String, MediaEntity>()

    /** bucket_id -> backup_enabled, mirroring `device_folder.backup_enabled` in timeline & candidate queries. */
    val folderBackupEnabled = mutableMapOf<String, Boolean>()

    /** Counters for tests that assert a sync does not touch the database. */
    var transactionCount = 0
        private set
    var getAllCloudIdsCalls = 0
        private set

    private val allItemsFlow = MutableStateFlow<List<MediaEntity>>(emptyList())
    val allItems: StateFlow<List<MediaEntity>> get() = allItemsFlow
    private val timelineFlow = MutableStateFlow<List<TimelineMediaProjection>>(emptyList())

    fun setFolderBackupEnabled(bucketId: String, enabled: Boolean) {
        folderBackupEnabled[bucketId] = enabled
        emitTimeline()
    }

    override fun getTimelineStage1(limitMonths: Int): Flow<List<TimelineMediaProjection>> = timelineFlow.map { list ->
        val topMonths = list.asSequence()
            .map { it.yearMonth }
            .distinct()
            .take(limitMonths)
            .toHashSet()
        list.filter { it.yearMonth in topMonths }
    }

    override fun getTimelineStage2(): Flow<List<TimelineMediaProjection>> = timelineFlow

    override fun getTimelineMonthCounts(): Flow<Map<YearMonth, Int>> = timelineFlow.map { list ->
        buildMap {
            for (item in list) {
                if (item.yearMonth <= 0) continue
                val month = item.yearMonth % 100
                if (month !in 1..12) continue
                val ym = YearMonth.of(item.yearMonth / 100, month)
                put(ym, (get(ym) ?: 0) + 1)
            }
        }
    }

    override suspend fun getById(id: String): MediaEntity? = items[id]

    override suspend fun getByIds(ids: List<String>): List<MediaEntity> = ids.mapNotNull { items[it] }

    override suspend fun getByLocalContentUris(uris: List<String>): List<MediaEntity> {
        val uriSet = uris.toHashSet()
        return items.values.filter { it.localContentUri in uriSet }
    }

    fun getByCloudId(cloudId: String): MediaEntity? = items.values.firstOrNull { it.cloudId == cloudId }

    override suspend fun getAllByCloudId(cloudId: String): List<MediaEntity> = items.values.filter { it.cloudId == cloudId }

    override suspend fun getAllByCloudIds(cloudIds: List<String>): List<MediaEntity> {
        val ids = cloudIds.toHashSet()
        return items.values.filter { it.cloudId in ids }
    }

    override suspend fun getSyncedWithLocalUri(): List<MediaEntity> = items.values
        .filter { it.syncStatus == SyncStatus.SYNCED && it.localContentUri != null }
        .sortedBy { it.sortTimestamp }

    override suspend fun getHashedLocalOnlyRows(): List<HashedLocalRowRef> = items.values
        .mapNotNull { row ->
            val hash = row.blake3Hash ?: return@mapNotNull null
            if (row.syncStatus == SyncStatus.LOCAL_ONLY && row.autoBackupSuppressed) {
                HashedLocalRowRef(row.id, hash)
            } else {
                null
            }
        }

    override suspend fun getLocalRows(isVideo: Boolean): List<MediaEntity> = items.values.filter { it.localContentUri != null && it.isVideo == isVideo }

    override suspend fun getLocalRowRefs(isVideo: Boolean): List<LocalRowRef> = items.values.mapNotNull { row ->
        val uri = row.localContentUri ?: return@mapNotNull null
        if (row.isVideo == isVideo) LocalRowRef(row.id, uri) else null
    }

    override suspend fun getAllCloudIds(): List<String> {
        getAllCloudIdsCalls++
        return items.values.mapNotNull { it.cloudId }.distinct()
    }

    override suspend fun findBySizesAndStatus(
        sizeBytes: List<Long>,
        syncStatus: SyncStatus,
    ): List<MediaEntity> {
        val sizes = sizeBytes.toHashSet()
        return items.values
            .filter { it.sizeBytes in sizes && it.syncStatus == syncStatus }
            .sortedBy { it.id }
    }

    override fun getTimelineByBucket(bucketId: String): Flow<List<TimelineMediaProjection>> = allItemsFlow.map { list ->
        list.filter { it.bucketId == bucketId }
            .map { it.toTimelineProjection() }
    }

    override suspend fun getAutoBackupCandidates(): List<MediaEntity> = items.values
        .filter {
            it.syncStatus == SyncStatus.LOCAL_ONLY &&
                !it.autoBackupSuppressed &&
                it.bucketId?.let(folderBackupEnabled::get) == true
        }
        .sortedBy { it.sortTimestamp }

    override suspend fun updateBlake3Hash(id: String, hash: String?) {
        items[id]?.let { items[id] = it.copy(blake3Hash = hash) }
    }

    override suspend fun clearAutoBackupSuppressed(ids: List<String>) {
        val targetIds = ids.toHashSet()
        items.values
            .filter { it.id in targetIds && it.autoBackupSuppressed }
            .forEach { items[it.id] = it.copy(autoBackupSuppressed = false) }
        emitTimeline()
    }

    override suspend fun suppressAutoBackup(ids: List<String>) {
        val targetIds = ids.toHashSet()
        items.values
            .filter { it.id in targetIds && !it.autoBackupSuppressed }
            .forEach { items[it.id] = it.copy(autoBackupSuppressed = true) }
        emitTimeline()
    }

    override suspend fun upsert(media: MediaEntity) {
        enforceUniqueLocalContentUri(media)
        items[media.id] = media
        emitTimeline()
    }

    override suspend fun upsertAll(mediaList: List<MediaEntity>) {
        mediaList.forEach { media ->
            enforceUniqueLocalContentUri(media)
            items[media.id] = media
        }
        emitTimeline()
    }

    override suspend fun deleteById(id: String) {
        items.remove(id)
        emitTimeline()
    }

    override suspend fun transitionToLocalOnlyByCloudIds(cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        val targetIds = cloudIds.toHashSet()
        items.values
            .filter { it.cloudId in targetIds && it.localContentUri != null }
            .forEach {
                items[it.id] = it.copy(
                    cloudId = null,
                    syncStatus = SyncStatus.LOCAL_ONLY,
                    autoBackupSuppressed = true,
                )
            }
        emitTimeline()
    }

    override suspend fun deleteCloudOnlyByCloudIds(cloudIds: List<String>) {
        if (cloudIds.isEmpty()) return
        val targetIds = cloudIds.toHashSet()
        items.values
            .filter { it.cloudId in targetIds && it.localContentUri == null }
            .map { it.id }
            .forEach { items.remove(it) }
        emitTimeline()
    }

    override suspend fun clearAll() {
        items.clear()
        emitTimeline()
    }

    override suspend fun <T> withTransaction(block: suspend () -> T): T {
        transactionCount++
        return block()
    }

    private fun enforceUniqueLocalContentUri(media: MediaEntity) {
        val uri = media.localContentUri ?: return
        val conflict = items.values.firstOrNull { it.id != media.id && it.localContentUri == uri }
        check(conflict == null) {
            "UNIQUE constraint failed: media_item.local_content_uri ($uri owned by ${conflict?.id}, cannot assign to ${media.id})"
        }
    }

    private fun isVisibleInTimeline(row: MediaEntity): Boolean = row.bucketId == null ||
        folderBackupEnabled[row.bucketId] == true ||
        row.syncStatus == SyncStatus.SYNCED

    private fun emitTimeline() {
        val sorted = items.values.sortedWith(
            compareByDescending<MediaEntity> { it.yearMonth }
                .thenByDescending { it.sortTimestamp }
                .thenByDescending { it.id },
        )
        allItemsFlow.value = sorted
        timelineFlow.value = sorted
            .filter(::isVisibleInTimeline)
            .map { it.toTimelineProjection() }
    }
}
