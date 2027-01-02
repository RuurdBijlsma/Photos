package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Response entry from `GET /api/daily-cards?date=YYYY-MM-DD`.
 * `payload` is kept as raw [JsonObject] so unknown/future card types and Phase 13 `estimatr`
 * fields survive caching without loss.
 */
@Serializable
data class DailyCardResponseDto(
    val id: Int,
    val cardDate: String? = null,
    val cardType: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailMediaItemId: String? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
)

/**
 * Embedded media item inside a daily card payload.
 * `takenAtLocal` is nullable because `cluster` cards omit it.
 */
@Serializable
data class DailyCardMediaItemDto(
    val id: String,
    val ratio: Float = 1f,
    val durationMs: Long? = null,
    val hasThumbnails: Boolean = false,
    val isVideo: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val usePanoramaViewer: Boolean = false,
    val takenAtLocal: String? = null,
)

/**
 * Payload shape for `on_this_day`, `cluster`, and `person_through_the_years` cards.
 */
@Serializable
data class CardCollectionPayloadDto(
    val mediaItems: List<DailyCardMediaItemDto> = emptyList(),
    val personId: String? = null,
    val personName: String? = null,
)

/**
 * Minimal preview of an `estimatr` round entry for validation and cover thumbnail lookup.
 * Full round scoring lives in Phase 13.
 */
@Serializable
data class EstimatrRoundPreviewDto(
    val mediaItem: DailyCardMediaItemDto,
    val latitude: Double? = null,
    val longitude: Double? = null,
)

/**
 * Minimal preview of an `estimatr` payload for validation and cover thumbnail lookup.
 */
@Serializable
data class EstimatrPayloadPreviewDto(
    val rounds: List<EstimatrRoundPreviewDto> = emptyList(),
    val areaKm2: Double? = null,
)

@Serializable
data class ValidateMediaRequestDto(
    val mediaItemIds: List<String>,
)
