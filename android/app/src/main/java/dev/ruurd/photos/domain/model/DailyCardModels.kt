package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.database.entity.DailyCardEntity
import dev.ruurd.photos.core.database.entity.MediaEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.network.dto.CardCollectionPayloadDto
import dev.ruurd.photos.core.network.dto.DailyCardMediaItemDto
import dev.ruurd.photos.core.network.dto.DailyCardResponseDto
import dev.ruurd.photos.core.network.dto.EstimatrPayloadPreviewDto
import dev.ruurd.photos.data.repository.RemoteMediaSeed
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.ZoneOffset

@Immutable
enum class DailyCardType(val wireName: String, val sortOrder: Int) {
    ON_THIS_DAY(wireName = "on_this_day", sortOrder = 0),
    CLUSTER(wireName = "cluster", sortOrder = 1),
    PERSON_THROUGH_THE_YEARS(wireName = "person_through_the_years", sortOrder = 2),
    ESTIMATR(wireName = "estimatr", sortOrder = 3),
    UNKNOWN(wireName = "unknown", sortOrder = 4),
    ;

    companion object {
        fun fromWireName(value: String): DailyCardType = entries.firstOrNull { it.wireName == value } ?: UNKNOWN

        fun sortOrderFor(wireName: String): Int = fromWireName(wireName).sortOrder
    }
}

@Immutable
data class DailyCardMediaItem(
    val id: String,
    val ratio: Float,
    val durationMs: Long?,
    val hasThumbnails: Boolean,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val usePanoramaViewer: Boolean,
    val takenAtLocal: String?,
) {
    fun toRemoteMediaSeed(): RemoteMediaSeed {
        val sortTs = parseLocalTimestampMillis(takenAtLocal)
        return RemoteMediaSeed(
            cloudId = id,
            isVideo = isVideo,
            hasThumbnails = hasThumbnails,
            durationMs = durationMs?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt(),
            ratio = ratio.takeIf { it.isFinite() && it > 0f } ?: 1f,
            sortTimestamp = sortTs,
            timezoneOffsetMinutes = 0,
        )
    }
}

@Immutable
data class DailyCardSummary(
    val id: Int,
    val cardType: DailyCardType,
    val title: String,
    val subtitle: String?,
    val thumbnailMediaItemId: String?,
    val thumbnailHasThumbnails: Boolean,
    val thumbnailLocalContentUri: String?,
    val thumbnailIsVideo: Boolean,
    val itemCount: Int,
)

@Immutable
data class DailyCardDetail(
    val id: Int,
    val cardType: DailyCardType,
    val title: String,
    val subtitle: String?,
    val thumbnailMediaItemId: String?,
    val items: ImmutableList<DailyCardMediaItem>,
    val personId: String?,
    val personName: String?,
    val payloadJson: String,
)

internal val dailyCardJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

data class ParsedDailyCardPayload(
    val mediaItems: List<DailyCardMediaItem>,
    val personId: String? = null,
    val personName: String? = null,
    val estimatrRoundItems: List<DailyCardMediaItem> = emptyList(),
)

fun parseDailyCardPayload(cardType: DailyCardType, payloadJson: String): ParsedDailyCardPayload {
    if (payloadJson.isBlank()) return ParsedDailyCardPayload(emptyList())
    return when (cardType) {
        DailyCardType.ESTIMATR -> {
            val preview = runCatching {
                dailyCardJson.decodeFromString<EstimatrPayloadPreviewDto>(payloadJson)
            }.getOrNull() ?: return ParsedDailyCardPayload(emptyList())
            val roundItems = preview.rounds.map { it.mediaItem.toDomain() }
            ParsedDailyCardPayload(
                mediaItems = emptyList(),
                estimatrRoundItems = roundItems,
            )
        }

        DailyCardType.ON_THIS_DAY,
        DailyCardType.CLUSTER,
        DailyCardType.PERSON_THROUGH_THE_YEARS,
        DailyCardType.UNKNOWN,
        -> {
            val collection = runCatching {
                dailyCardJson.decodeFromString<CardCollectionPayloadDto>(payloadJson)
            }.getOrNull() ?: return ParsedDailyCardPayload(emptyList())
            ParsedDailyCardPayload(
                mediaItems = collection.mediaItems.map { it.toDomain() },
                personId = collection.personId,
                personName = collection.personName,
            )
        }
    }
}

private fun DailyCardMediaItemDto.toDomain(): DailyCardMediaItem = DailyCardMediaItem(
    id = id,
    ratio = ratio.takeIf { it.isFinite() && it > 0f } ?: 1f,
    durationMs = durationMs,
    hasThumbnails = hasThumbnails,
    isVideo = isVideo,
    width = width,
    height = height,
    usePanoramaViewer = usePanoramaViewer,
    takenAtLocal = takenAtLocal,
)

fun DailyCardResponseDto.toEntity(
    cacheDate: String,
    fetchedAtMs: Long,
): DailyCardEntity = DailyCardEntity(
    id = id,
    cacheDate = cacheDate,
    serverCardDate = cardDate,
    cardType = cardType,
    title = title,
    subtitle = subtitle,
    thumbnailMediaItemId = thumbnailMediaItemId,
    payloadJson = payload.toString(),
    sortOrder = DailyCardType.sortOrderFor(cardType),
    fetchedAtMs = fetchedAtMs,
)

/** Collects all distinct non-blank media item IDs referenced by a card for server validation. */
fun DailyCardEntity.collectReferencedMediaIds(): Set<String> {
    val type = DailyCardType.fromWireName(cardType)
    val parsed = parseDailyCardPayload(type, payloadJson)
    val ids = LinkedHashSet<String>()
    thumbnailMediaItemId?.takeIf { it.isNotBlank() }?.let(ids::add)
    for (item in parsed.mediaItems) {
        if (item.id.isNotBlank()) ids.add(item.id)
    }
    for (item in parsed.estimatrRoundItems) {
        if (item.id.isNotBlank()) ids.add(item.id)
    }
    return ids
}

/**
 * Selects the preferred Room row per `cloudId` when resolving cover thumbnails:
 * prefers a row with a non-null `localContentUri`, then `SYNCED` status, then lexicographical `id`.
 */
fun preferredMediaRowsByCloudId(rows: List<MediaEntity>): Map<String, MediaEntity> {
    if (rows.isEmpty()) return emptyMap()
    val byCloudId = HashMap<String, MediaEntity>((rows.size * 4) / 3 + 1)
    for (row in rows) {
        val cloudId = row.cloudId ?: continue
        val existing = byCloudId[cloudId]
        if (existing == null || isPreferredCoverRow(candidate = row, existing = existing)) {
            byCloudId[cloudId] = row
        }
    }
    return byCloudId
}

private fun isPreferredCoverRow(candidate: MediaEntity, existing: MediaEntity): Boolean {
    val candidateHasUri = candidate.localContentUri != null
    val existingHasUri = existing.localContentUri != null
    if (candidateHasUri != existingHasUri) return candidateHasUri

    val candidateSynced = candidate.syncStatus == SyncStatus.SYNCED
    val existingSynced = existing.syncStatus == SyncStatus.SYNCED
    if (candidateSynced != existingSynced) return candidateSynced

    return candidate.id < existing.id
}

data class ResolvedDailyCard(
    val entity: DailyCardEntity,
    val cardType: DailyCardType,
    val parsed: ParsedDailyCardPayload,
    val survivingItems: List<DailyCardMediaItem>,
    val effectiveThumbnailId: String?,
)

/**
 * Applies excluded/deleted IDs to a cached card entity. Returns `null` when all media items
 * (or rounds for `estimatr`) have been removed so users never tap into an empty card.
 */
fun filterDailyCard(
    entity: DailyCardEntity,
    excludedIds: Set<String>,
): ResolvedDailyCard? {
    val cardType = DailyCardType.fromWireName(entity.cardType)
    val parsed = parseDailyCardPayload(cardType, entity.payloadJson)
    val sourceItems = if (cardType == DailyCardType.ESTIMATR) {
        parsed.estimatrRoundItems
    } else {
        parsed.mediaItems
    }
    val surviving = if (excludedIds.isEmpty()) {
        sourceItems
    } else {
        sourceItems.filterNot { it.id in excludedIds }
    }
    if (surviving.isEmpty()) return null

    val rawThumb = entity.thumbnailMediaItemId?.takeIf { it.isNotBlank() }
    val effectiveThumb = when {
        rawThumb != null && rawThumb !in excludedIds -> rawThumb
        else -> surviving.firstOrNull()?.id
    }

    return ResolvedDailyCard(
        entity = entity,
        cardType = cardType,
        parsed = parsed,
        survivingItems = surviving,
        effectiveThumbnailId = effectiveThumb,
    )
}

fun ResolvedDailyCard.toSummary(
    roomRowsByCloudId: Map<String, MediaEntity>,
): DailyCardSummary {
    val thumbId = effectiveThumbnailId
    val embeddedItem = thumbId?.let { id -> survivingItems.firstOrNull { it.id == id } }
    val roomRow = thumbId?.let { roomRowsByCloudId[it] }

    val hasThumbnails = embeddedItem?.hasThumbnails ?: roomRow?.hasThumbnails ?: false
    val isVideo = embeddedItem?.isVideo ?: roomRow?.isVideo ?: false
    val localUri = roomRow?.localContentUri

    return DailyCardSummary(
        id = entity.id,
        cardType = cardType,
        title = entity.title,
        subtitle = entity.subtitle,
        thumbnailMediaItemId = thumbId,
        thumbnailHasThumbnails = hasThumbnails,
        thumbnailLocalContentUri = localUri,
        thumbnailIsVideo = isVideo,
        itemCount = survivingItems.size,
    )
}

fun ResolvedDailyCard.toDetail(): DailyCardDetail = DailyCardDetail(
    id = entity.id,
    cardType = cardType,
    title = entity.title,
    subtitle = entity.subtitle,
    thumbnailMediaItemId = effectiveThumbnailId,
    items = survivingItems.toImmutableList(),
    personId = parsed.personId,
    personName = parsed.personName,
    payloadJson = entity.payloadJson,
)

fun sortDailyCardSummaries(cards: List<DailyCardSummary>): ImmutableList<DailyCardSummary> = cards
    .sortedWith(compareBy<DailyCardSummary> { it.cardType.sortOrder }.thenBy { it.id })
    .toImmutableList()

private fun parseLocalTimestampMillis(takenAtLocal: String?): Long {
    if (takenAtLocal.isNullOrBlank()) return 0L
    return runCatching {
        LocalDateTime.parse(takenAtLocal).toInstant(ZoneOffset.UTC).toEpochMilli()
    }.getOrDefault(0L)
}
