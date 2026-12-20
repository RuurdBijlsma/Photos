package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.toTimelineProjection
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.model.computeYearMonth
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.withContext

/**
 * Lightweight remote item descriptor mapped from `SimpleTimelineItem` (and Phase 10–11
 * `MapPhotoItem` / `LocationMediaItem`) before Room hydration.
 */
data class RemoteMediaSeed(
    val cloudId: String,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val durationMs: Int? = null,
    val ratio: Float,
    val sortTimestamp: Long = 0L,
    val timezoneOffsetMinutes: Int = 0,
)

fun SimpleTimelineItem.toRemoteMediaSeed(): RemoteMediaSeed = RemoteMediaSeed(
    cloudId = id,
    isVideo = isVideo,
    hasThumbnails = hasThumbnails,
    durationMs = if (hasDurationMs()) durationMs else null,
    ratio = ratio,
    sortTimestamp = if (hasSortTimestamp()) sortTimestamp else 0L,
    timezoneOffsetMinutes = if (hasTimezoneOffsetMinutes()) timezoneOffsetMinutes else 0,
)

/**
 * Shared off-main-thread Room hydrator for remote collection screens (Cameras, Bin, People,
 * Search, Map, Explore, Places). Looks up matching local/synced rows in Room in O(N) via chunked
 * `getAllByCloudIds`, collapses duplicate `SYNCED` copies deterministically like `AlbumDao`, and
 * falls back to `"cloud_${cloudId}"` `CLOUD_ONLY` projections when absent or when
 * [linkLocalCopies] is `false` (e.g. Bin).
 */
class RemoteMediaHydrator(
    private val mediaRepository: MediaRepository,
    private val dispatchers: AppDispatchers,
) {
    suspend fun hydrate(
        items: List<SimpleTimelineItem>,
        groupingMode: TimelineGroupingMode = TimelineGroupingMode.FLAT,
        linkLocalCopies: Boolean = true,
    ): ImmutableList<TimelineMediaProjection> {
        if (items.isEmpty()) return persistentListOf()
        val seeds = withContext(dispatchers.default) {
            items.map { it.toRemoteMediaSeed() }
        }
        return hydrateSeeds(
            items = seeds,
            groupingMode = groupingMode,
            linkLocalCopies = linkLocalCopies,
        )
    }

    suspend fun hydrateSeeds(
        items: List<RemoteMediaSeed>,
        groupingMode: TimelineGroupingMode = TimelineGroupingMode.FLAT,
        linkLocalCopies: Boolean = true,
    ): ImmutableList<TimelineMediaProjection> {
        if (items.isEmpty()) return persistentListOf()

        val roomRows = if (linkLocalCopies) {
            val distinctCloudIds = withContext(dispatchers.default) {
                items.mapTo(LinkedHashSet(items.size)) { it.cloudId }.toList()
            }
            withContext(dispatchers.io) {
                mediaRepository.getAllByCloudIds(distinctCloudIds)
            }
        } else {
            emptyList()
        }

        return withContext(dispatchers.default) {
            hydrateInMemory(
                items = items,
                roomRows = roomRows,
                groupingMode = groupingMode,
                linkLocalCopies = linkLocalCopies,
            )
        }
    }

    internal fun hydrateInMemory(
        items: List<RemoteMediaSeed>,
        roomRows: List<MediaEntity>,
        groupingMode: TimelineGroupingMode,
        linkLocalCopies: Boolean,
    ): ImmutableList<TimelineMediaProjection> {
        val preferredByCloudId = if (linkLocalCopies && roomRows.isNotEmpty()) {
            indexPreferredByCloudId(roomRows)
        } else {
            emptyMap()
        }

        val seenCloudIds = HashSet<String>((items.size * 4) / 3 + 1)
        val projections = ArrayList<TimelineMediaProjection>(items.size)
        for (item in items) {
            if (!seenCloudIds.add(item.cloudId)) continue
            val roomEntity = if (linkLocalCopies) preferredByCloudId[item.cloudId] else null
            projections += roomEntity?.toTimelineProjection() ?: toCloudOnlyProjection(item)
        }

        return when (groupingMode) {
            TimelineGroupingMode.FLAT -> projections.toImmutableList()
            TimelineGroupingMode.BY_MONTH -> sortByMonth(projections)
        }
    }

    internal fun indexPreferredByCloudId(rows: List<MediaEntity>): Map<String, MediaEntity> {
        if (rows.isEmpty()) return emptyMap()
        val byCloudId = HashMap<String, MediaEntity>((rows.size * 4) / 3 + 1)
        for (row in rows) {
            val cloudId = row.cloudId ?: continue
            val existing = byCloudId[cloudId]
            if (existing == null || isPreferredEntity(candidate = row, existing = existing)) {
                byCloudId[cloudId] = row
            }
        }
        return byCloudId
    }

    internal fun sortByMonth(items: List<TimelineMediaProjection>): ImmutableList<TimelineMediaProjection> = items
        .sortedWith(BY_MONTH_COMPARATOR)
        .toImmutableList()

    private fun toCloudOnlyProjection(item: RemoteMediaSeed): TimelineMediaProjection = TimelineMediaProjection(
        id = "cloud_${item.cloudId}",
        cloudId = item.cloudId,
        localContentUri = null,
        yearMonth = computeYearMonth(item.sortTimestamp, item.timezoneOffsetMinutes),
        ratio = item.ratio.takeIf { it.isFinite() && it > 0f } ?: 1f,
        isVideo = item.isVideo,
        durationMs = item.durationMs,
        hasThumbnails = item.hasThumbnails,
        syncStatus = SyncStatus.CLOUD_ONLY,
        sortTimestamp = item.sortTimestamp,
        timezoneOffsetMinutes = item.timezoneOffsetMinutes,
    )

    private fun isPreferredEntity(candidate: MediaEntity, existing: MediaEntity): Boolean {
        val candidateSynced = candidate.syncStatus == SyncStatus.SYNCED
        val existingSynced = existing.syncStatus == SyncStatus.SYNCED
        if (candidateSynced != existingSynced) return candidateSynced

        val candidateHasUri = candidate.localContentUri != null
        val existingHasUri = existing.localContentUri != null
        if (candidateHasUri != existingHasUri) return candidateHasUri

        return candidate.id < existing.id
    }

    private companion object {
        val BY_MONTH_COMPARATOR: Comparator<TimelineMediaProjection> =
            compareByDescending<TimelineMediaProjection> { it.yearMonth }
                .thenByDescending { it.sortTimestamp }
                .thenByDescending { it.id }
    }
}
