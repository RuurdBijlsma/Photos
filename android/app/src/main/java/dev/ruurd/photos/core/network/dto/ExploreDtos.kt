package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/** `GET /api/explore/locations` returns JSON (camelCase), not protobuf. */
@Serializable
data class VisitedLocationDto(
    val id: String = "",
    val name: String = "",
    val admin1: String? = null,
    val admin2: String? = null,
    val countryCode: String = "",
    val countryName: String = "",
    val photoCount: Long = 0,
    val thumbnailId: String? = null,
)

@Serializable
data class ExploreMediaItemDto(
    val id: String = "",
    val filename: String = "",
    val isVideo: Boolean = false,
    val hasThumbnails: Boolean = false,
    val durationMs: Long? = null,
    val takenAtLocal: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitude: Double? = null,
    val temperature: Float? = null,
    val windSpeed: Float? = null,
    val relativeHumidity: Int? = null,
    val precipitation: Float? = null,
    val snow: Int? = null,
    val iso: Int? = null,
    val exposureTime: Float? = null,
    val aperture: Float? = null,
    val focalLength: Float? = null,
    val sizeBytes: Long? = null,
    val ratio: Float = 1f,
    val sortTimestamp: Long = 0L,
    val timezoneOffsetMinutes: Int = 0,
)

@Serializable
data class PaginatedExploreTableResponseDto(
    val data: List<ExploreMediaItemDto> = emptyList(),
    val total: Long = 0,
    val limit: Long = 0,
    val offset: Long = 0,
)

@Serializable
data class HistogramResponseDto(
    val dayOfWeek: List<DayOfWeekBucketDto> = emptyList(),
    val weekOfYear: List<WeekOfYearBucketDto> = emptyList(),
    val hourOfDay: List<HourOfDayBucketDto> = emptyList(),
)

@Serializable
data class DayOfWeekBucketDto(
    val day: Int = 0,
    val label: String = "",
    val count: Long = 0,
)

@Serializable
data class WeekOfYearBucketDto(
    val week: Int = 0,
    val count: Long = 0,
)

@Serializable
data class HourOfDayBucketDto(
    val hour: Int = 0,
    val count: Long = 0,
)
