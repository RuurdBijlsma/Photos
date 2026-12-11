package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.dao.AlbumCloudMembership
import dev.ruurd.photos.core.database.dao.AlbumCloudRemovalCount
import dev.ruurd.photos.core.database.dao.AlbumDao
import dev.ruurd.photos.core.database.dao.AlbumPendingMembership
import dev.ruurd.photos.core.database.dao.AlbumSummaryRow
import dev.ruurd.photos.core.database.dao.FlushablePendingAlbumAddition
import dev.ruurd.photos.core.database.dao.HydratedAlbumMediaRow
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumMediaItemEntity
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.dto.AlbumCollaboratorDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.AddMediaToAlbumOutcome
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.model.AlbumRefreshResult
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.repository.AlbumRepository
import dev.ruurd.photos.domain.repository.PendingAlbumStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

class FakePendingAlbumStore(
    private val mediaLookup: (String) -> MediaEntity? = { null },
    private val albumExists: (String) -> Boolean = { true },
) : PendingAlbumStore {
    val entries = linkedMapOf<Pair<String, String>, PendingAlbumAdditionEntity>()
    val reassigned = mutableListOf<Pair<String, String>>()
    var pruneCalls = 0
        private set

    private val flow = MutableStateFlow<List<PendingAlbumAdditionEntity>>(emptyList())

    fun observeAll(): Flow<List<PendingAlbumAdditionEntity>> = flow

    fun deleteByAlbumId(albumId: String) {
        val toRemove = entries.keys.filter { it.second == albumId }
        if (toRemove.isNotEmpty()) {
            toRemove.forEach(entries::remove)
            emit()
        }
    }

    override suspend fun insertAllIgnore(entries: List<PendingAlbumAdditionEntity>) {
        var changed = false
        for (entry in entries) {
            if (!albumExists(entry.albumId)) continue
            val key = entry.mediaId to entry.albumId
            if (key !in this.entries) {
                this.entries[key] = entry
                changed = true
            }
        }
        if (changed) emit()
    }

    override suspend fun getByAlbumId(albumId: String): List<PendingAlbumAdditionEntity> = entries.values
        .filter { it.albumId == albumId }
        .sortedBy { it.createdAtMs }

    override suspend fun getFlushable(): List<FlushablePendingAlbumAddition> = entries.values
        .mapNotNull { entry ->
            val cloudId = mediaLookup(entry.mediaId)?.cloudId ?: return@mapNotNull null
            FlushablePendingAlbumAddition(
                albumId = entry.albumId,
                mediaId = entry.mediaId,
                cloudId = cloudId,
            )
        }
        .sortedWith(compareBy<FlushablePendingAlbumAddition> { it.albumId }.thenBy { it.mediaId })

    override suspend fun deleteByAlbumAndMediaIds(albumId: String, mediaIds: List<String>) {
        val target = mediaIds.toHashSet()
        var changed = false
        for (id in target) {
            if (entries.remove(id to albumId) != null) changed = true
        }
        if (changed) emit()
    }

    override suspend fun deleteFlushedByCloudIds(albumId: String, cloudIds: List<String>) {
        val targetCloudIds = cloudIds.toHashSet()
        val toRemove = entries.values
            .filter { entry ->
                entry.albumId == albumId && mediaLookup(entry.mediaId)?.cloudId in targetCloudIds
            }
            .map { it.mediaId to it.albumId }
        if (toRemove.isNotEmpty()) {
            toRemove.forEach(entries::remove)
            emit()
        }
    }

    override suspend fun reassignMediaId(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        reassigned += oldMediaId to newMediaId
        val matching = entries.values.filter { it.mediaId == oldMediaId }
        if (matching.isEmpty()) return
        for (entry in matching) {
            entries.remove(oldMediaId to entry.albumId)
            val newKey = newMediaId to entry.albumId
            if (newKey !in entries) {
                entries[newKey] = entry.copy(mediaId = newMediaId)
            }
        }
        emit()
    }

    override suspend fun pruneOrphaned() {
        pruneCalls++
        val toRemove = entries.keys.filter { (mediaId, _) -> mediaLookup(mediaId) == null }
        if (toRemove.isNotEmpty()) {
            toRemove.forEach(entries::remove)
            emit()
        }
    }

    override suspend fun clearAll() {
        entries.clear()
        emit()
    }

    private fun emit() {
        flow.value = entries.values.toList()
    }
}

/**
 * In-memory [AlbumDao] mirroring `ROW_NUMBER()` canonical media selection, `ON DELETE CASCADE` on
 * `album(id)`, and `pending_album_addition` unioning.
 */
class FakeAlbumDao(
    private val mediaRepo: FakeMediaRepository,
    private val pendingStore: FakePendingAlbumStore,
) : AlbumDao {
    val albums = linkedMapOf<String, AlbumEntity>()
    val albumMedia = linkedMapOf<Pair<String, String>, AlbumMediaItemEntity>()

    private val albumsFlow = MutableStateFlow<Map<String, AlbumEntity>>(emptyMap())
    private val albumMediaFlow = MutableStateFlow<List<AlbumMediaItemEntity>>(emptyList())

    override fun observeAlbumSummaries(): Flow<List<AlbumSummaryRow>> = combine(
        albumsFlow,
        albumMediaFlow,
        mediaRepo.allItems,
        pendingStore.observeAll(),
    ) { albumMap, amiList, mediaList, pendingList ->
        val canonical = canonicalByCloudId(mediaList)
        albumMap.values
            .sortedWith(compareByDescending<AlbumEntity> { it.updatedAt }.thenBy { it.id })
            .map { album ->
                buildSummaryRow(album, amiList, canonical, pendingList, mediaRepo.items)
            }
    }

    override fun observeAlbumSummary(albumId: String): Flow<AlbumSummaryRow?> = combine(
        albumsFlow,
        albumMediaFlow,
        mediaRepo.allItems,
        pendingStore.observeAll(),
    ) { albumMap, amiList, mediaList, pendingList ->
        val album = albumMap[albumId] ?: return@combine null
        buildSummaryRow(
            album = album,
            amiList = amiList,
            canonical = canonicalByCloudId(mediaList),
            pendingList = pendingList,
            mediaMap = mediaRepo.items,
        )
    }

    override fun observeAlbum(albumId: String): Flow<AlbumEntity?> = albumsFlow.map { it[albumId] }

    override suspend fun getAlbum(albumId: String): AlbumEntity? = albums[albumId]

    override suspend fun getAllAlbumIds(): List<String> = albums.keys.toList()

    override suspend fun getAllAlbums(): List<AlbumEntity> = albums.values.toList()

    override suspend fun upsertAlbum(album: AlbumEntity) {
        albums[album.id] = album
        emitAlbums()
    }

    override suspend fun upsertAlbums(albums: List<AlbumEntity>) {
        albums.forEach { this.albums[it.id] = it }
        emitAlbums()
    }

    override suspend fun deleteAlbumById(albumId: String) {
        albums.remove(albumId)
        cascadeDeleteAlbumChildren(albumId)
        emitAlbums()
        emitAlbumMedia()
    }

    override suspend fun deleteAlbumsByIds(albumIds: List<String>) {
        albumIds.forEach { id ->
            albums.remove(id)
            cascadeDeleteAlbumChildren(id)
        }
        emitAlbums()
        emitAlbumMedia()
    }

    override suspend fun clearAllAlbums() {
        albums.clear()
        albumMedia.clear()
        pendingStore.clearAll()
        emitAlbums()
        emitAlbumMedia()
    }

    override fun observeHydratedAlbumMedia(
        albumId: String,
        cloudOnlyStatus: SyncStatus,
    ): Flow<List<HydratedAlbumMediaRow>> = combine(
        albumMediaFlow,
        mediaRepo.allItems,
        pendingStore.observeAll(),
    ) { amiList, mediaList, pendingList ->
        val canonical = canonicalByCloudId(mediaList)
        val serverItems = amiList.filter { it.albumId == albumId }
        val serverCloudIds = serverItems.mapTo(HashSet()) { it.cloudId }

        val serverRows = serverItems.map { ami ->
            val cm = canonical[ami.cloudId]
            HydratedAlbumMediaRow(
                id = cm?.id ?: "cloud_${ami.cloudId}",
                cloudId = ami.cloudId,
                localContentUri = cm?.localContentUri,
                yearMonth = cm?.yearMonth,
                ratio = cm?.ratio ?: ami.ratio,
                isVideo = cm?.isVideo ?: ami.isVideo,
                durationMs = cm?.durationMs ?: ami.durationMs,
                hasThumbnails = cm?.hasThumbnails ?: ami.hasThumbnails,
                syncStatus = cm?.syncStatus ?: cloudOnlyStatus,
                sortTimestamp = cm?.sortTimestamp ?: ami.sortTimestamp,
                timezoneOffsetMinutes = cm?.timezoneOffsetMinutes ?: ami.timezoneOffsetMinutes,
                isOwned = cm != null,
                isPending = false,
                serverPosition = ami.position,
                pendingCreatedAtMs = 0L,
            )
        }

        val mediaById = mediaList.associateBy { it.id }
        val pendingRows = pendingList
            .filter { p ->
                p.albumId == albumId &&
                    mediaById[p.mediaId]?.let { m ->
                        m.cloudId == null || m.cloudId !in serverCloudIds
                    } == true
            }
            .mapNotNull { p ->
                val m = mediaById[p.mediaId] ?: return@mapNotNull null
                HydratedAlbumMediaRow(
                    id = m.id,
                    cloudId = m.cloudId,
                    localContentUri = m.localContentUri,
                    yearMonth = m.yearMonth,
                    ratio = m.ratio,
                    isVideo = m.isVideo,
                    durationMs = m.durationMs,
                    hasThumbnails = m.hasThumbnails,
                    syncStatus = m.syncStatus,
                    sortTimestamp = m.sortTimestamp,
                    timezoneOffsetMinutes = m.timezoneOffsetMinutes,
                    isOwned = true,
                    isPending = true,
                    serverPosition = 0,
                    pendingCreatedAtMs = p.createdAtMs,
                )
            }

        (serverRows + pendingRows).sortedWith(
            compareBy<HydratedAlbumMediaRow> { it.isPending }
                .thenBy { it.serverPosition }
                .thenBy { it.pendingCreatedAtMs }
                .thenBy { it.id },
        )
    }

    override suspend fun getAlbumMediaCloudIds(albumId: String): List<String> = albumMedia.values
        .filter { it.albumId == albumId }
        .sortedBy { it.position }
        .map { it.cloudId }

    override suspend fun getCachedAlbumIds(): List<String> = albumMedia.values
        .map { it.albumId }
        .distinct()

    override suspend fun getAlbumMembershipsForCloudIds(cloudIds: List<String>): List<AlbumCloudMembership> = albumMedia.values
        .filter { it.cloudId in cloudIds }
        .map { AlbumCloudMembership(albumId = it.albumId, cloudId = it.cloudId) }

    override suspend fun getPendingMembershipsForMediaIds(mediaIds: List<String>): List<AlbumPendingMembership> = pendingStore.entries.values
        .filter { it.mediaId in mediaIds }
        .map { AlbumPendingMembership(albumId = it.albumId, mediaId = it.mediaId) }

    override suspend fun deleteAlbumMediaByAlbumId(albumId: String) {
        albumMedia.keys.removeAll { it.first == albumId }
        emitAlbumMedia()
    }

    override suspend fun upsertAlbumMedia(items: List<AlbumMediaItemEntity>) {
        items.forEach { albumMedia[it.albumId to it.cloudId] = it }
        emitAlbumMedia()
    }

    override suspend fun deleteAlbumMediaByCloudIds(albumId: String, cloudIds: List<String>): Int {
        val target = cloudIds.toHashSet()
        val before = albumMedia.size
        albumMedia.keys.removeAll { it.first == albumId && it.second in target }
        val removed = before - albumMedia.size
        if (removed > 0) emitAlbumMedia()
        return removed
    }

    override suspend fun countMediaInAlbums(cloudIds: List<String>): List<AlbumCloudRemovalCount> {
        val target = cloudIds.toHashSet()
        return albumMedia.values
            .filter { it.cloudId in target }
            .groupBy { it.albumId }
            .map { (albumId, rows) -> AlbumCloudRemovalCount(albumId, rows.size) }
    }

    override suspend fun deleteMediaFromAllAlbums(cloudIds: List<String>) {
        val target = cloudIds.toHashSet()
        albumMedia.keys.removeAll { it.second in target }
        emitAlbumMedia()
    }

    override suspend fun decrementMediaCount(albumId: String, removedCount: Int) {
        albums[albumId]?.let { existing ->
            albums[albumId] = existing.copy(
                mediaCount = (existing.mediaCount - removedCount).coerceAtLeast(0),
            )
            emitAlbums()
        }
    }

    override suspend fun clearThumbnailIfIn(cloudIds: List<String>) {
        val target = cloudIds.toHashSet()
        var changed = false
        albums.forEach { (id, album) ->
            if (album.thumbnailId in target) {
                albums[id] = album.copy(thumbnailId = null)
                changed = true
            }
        }
        if (changed) emitAlbums()
    }

    override suspend fun deleteConflictingNewCloudId(oldCloudId: String, newCloudId: String) {
        val affectedAlbums = albumMedia.values
            .filter { it.cloudId == oldCloudId }
            .mapTo(HashSet()) { it.albumId }
        if (albumMedia.keys.removeAll { it.first in affectedAlbums && it.second == newCloudId }) {
            emitAlbumMedia()
        }
    }

    override suspend fun updateRotatedMedia(oldCloudId: String, newCloudId: String, newRatio: Float) {
        val updates = albumMedia.values
            .filter { it.cloudId == oldCloudId }
            .map { it.copy(cloudId = newCloudId, ratio = newRatio, hasThumbnails = false) }
        if (updates.isNotEmpty()) {
            updates.forEach { updated ->
                albumMedia.remove(updated.albumId to oldCloudId)
                albumMedia[updated.albumId to newCloudId] = updated
            }
            emitAlbumMedia()
        }
    }

    override suspend fun updateRotatedThumbnail(oldCloudId: String, newCloudId: String) {
        var changed = false
        albums.forEach { (id, album) ->
            if (album.thumbnailId == oldCloudId) {
                albums[id] = album.copy(thumbnailId = newCloudId)
                changed = true
            }
        }
        if (changed) emitAlbums()
    }

    override suspend fun clearAllAlbumMedia() {
        albumMedia.clear()
        emitAlbumMedia()
    }

    private fun cascadeDeleteAlbumChildren(albumId: String) {
        albumMedia.keys.removeAll { it.first == albumId }
        pendingStore.deleteByAlbumId(albumId)
    }

    private fun canonicalByCloudId(mediaList: List<MediaEntity>): Map<String, MediaEntity> = mediaList
        .filter { it.cloudId != null }
        .groupBy { it.cloudId!! }
        .mapValues { (_, list) ->
            list.sortedWith(
                compareByDescending<MediaEntity> { it.syncStatus == SyncStatus.SYNCED }
                    .thenByDescending { it.localContentUri != null }
                    .thenBy { it.id },
            ).first()
        }

    private fun buildSummaryRow(
        album: AlbumEntity,
        amiList: List<AlbumMediaItemEntity>,
        canonical: Map<String, MediaEntity>,
        pendingList: List<PendingAlbumAdditionEntity>,
        mediaMap: Map<String, MediaEntity>,
    ): AlbumSummaryRow {
        val cm = if (album.mediaCount > 0 && album.thumbnailId != null) canonical[album.thumbnailId] else null
        val ami = if (album.mediaCount > 0 && album.thumbnailId != null) {
            amiList.firstOrNull { it.albumId == album.id && it.cloudId == album.thumbnailId }
        } else {
            null
        }
        val serverCloudIds = amiList.asSequence()
            .filter { it.albumId == album.id }
            .mapTo(HashSet()) { it.cloudId }
        val pendingForAlbum = pendingList
            .filter { p ->
                p.albumId == album.id &&
                    mediaMap[p.mediaId]?.let { m ->
                        m.cloudId == null || m.cloudId !in serverCloudIds
                    } == true
            }
            .sortedWith(compareBy<PendingAlbumAdditionEntity> { it.createdAtMs }.thenBy { it.mediaId })
        val firstPendingMedia = pendingForAlbum.firstOrNull()?.let { mediaMap[it.mediaId] }

        return AlbumSummaryRow(
            album = album,
            coverLocalContentUri = cm?.localContentUri,
            coverHasThumbnails = ami?.hasThumbnails ?: cm?.hasThumbnails,
            coverIsVideo = ami?.isVideo ?: cm?.isVideo,
            pendingCount = pendingForAlbum.size,
            pendingCoverLocalUri = firstPendingMedia?.localContentUri,
            pendingCoverCloudId = firstPendingMedia?.cloudId,
            pendingCoverIsVideo = firstPendingMedia?.isVideo,
            pendingCoverHasThumbnails = firstPendingMedia?.hasThumbnails,
        )
    }

    private fun emitAlbums() {
        albumsFlow.value = albums.toMap()
    }

    private fun emitAlbumMedia() {
        albumMediaFlow.value = albumMedia.values.toList()
    }
}

open class FakeAlbumRepository : AlbumRepository {
    val rotatedEvents = mutableListOf<Triple<String, String, Float>>()
    val deletedCloudIdBatches = mutableListOf<List<String>>()
    var refreshCachedCalls = 0
        private set

    override fun observeAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Flow<List<AlbumSummary>> = emptyFlow()

    override fun observeAlbum(albumId: String): Flow<AlbumSummary?> = emptyFlow()

    override fun observeAlbumMedia(albumId: String): Flow<AlbumHydratedMedia> = emptyFlow()

    override suspend fun getAlbum(albumId: String): AlbumEntity? = null

    override suspend fun syncAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Result<List<AlbumSummary>> = Result.success(emptyList())

    override suspend fun refreshAlbum(albumId: String): Result<AlbumRefreshResult> = Result.failure(UnsupportedOperationException())

    override suspend fun createAlbum(
        name: String,
        description: String?,
        isPublic: Boolean,
        mediaIds: List<String>,
    ): Result<CreateAlbumOutcome> = Result.failure(UnsupportedOperationException())

    override suspend fun updateAlbum(
        albumId: String,
        name: String?,
        description: PatchField<String>,
        thumbnailId: PatchField<String>,
        isPublic: Boolean?,
    ): Result<AlbumEntity> = Result.failure(UnsupportedOperationException())

    override suspend fun deleteAlbum(albumId: String): Result<Unit> = Result.success(Unit)

    override suspend fun addMediaToAlbum(
        albumId: String,
        mediaIds: List<String>,
    ): Result<AddMediaToAlbumOutcome> = Result.success(AddMediaToAlbumOutcome())

    override suspend fun removeMediaFromAlbum(albumId: String, mediaIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun albumIdsContaining(mediaIds: List<String>): Set<String> = emptySet()

    override suspend fun changeSortMode(albumId: String, sortMode: AlbumSort): Result<Unit> = Result.success(Unit)

    override suspend fun reorderMedia(albumId: String, orderedCloudIds: List<String>): Result<Unit> = Result.success(Unit)

    override suspend fun getSortedMedia(albumId: String, sortMode: AlbumSort): Result<List<SimpleTimelineItem>> = Result.success(emptyList())

    override suspend fun listUsers(): Result<List<SmallUserDto>> = Result.success(emptyList())

    override suspend fun addCollaborator(
        albumId: String,
        userId: Int,
        role: AlbumRole,
    ): Result<AlbumCollaboratorDto> = Result.failure(UnsupportedOperationException())

    override suspend fun removeCollaborator(
        albumId: String,
        collaboratorId: Long,
        isSelf: Boolean,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun onCloudMediaRotated(oldCloudId: String, newCloudId: String, newRatio: Float) {
        rotatedEvents += Triple(oldCloudId, newCloudId, newRatio)
    }

    override suspend fun onCloudMediaDeleted(cloudIds: List<String>) {
        deletedCloudIdBatches += cloudIds
    }

    override suspend fun refreshCachedAlbums() {
        refreshCachedCalls++
    }

    override suspend fun clearAll() = Unit
}
