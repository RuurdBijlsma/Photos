package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.network.dto.ExploreMediaItemDto
import dev.ruurd.photos.core.network.dto.HistogramResponseDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.core.network.proto.VisitedLocation
import dev.ruurd.photos.data.repository.RemoteMediaSeed
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.util.Locale

@Immutable
data class VisitedPlace(
    val id: String,
    val name: String,
    val admin1: String? = null,
    val admin2: String? = null,
    val countryCode: String,
    val countryName: String,
    val photoCount: Long,
    val thumbnailId: String? = null,
)

@Immutable
data class LocationContextLink(
    val label: String,
    val locationKey: String,
)

data class LocationDetails(
    val location: VisitedPlace,
    val items: ImmutableList<LocationMediaItem>,
)

@Immutable
data class ExploreMediaItem(
    val id: String,
    val filename: String,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val durationMs: Long? = null,
    val takenAtLocal: String,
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

@Immutable
data class ExploreTablePage(
    val items: ImmutableList<ExploreMediaItem>,
    val total: Long,
    val limit: Int,
    val offset: Int,
)

class LocationNotFoundException(locationKey: String) : Exception("Location not found: $locationKey")

internal fun VisitedLocationDto.toDomain(): VisitedPlace = VisitedPlace(
    id = id,
    name = name,
    admin1 = admin1?.ifBlank { null },
    admin2 = admin2?.ifBlank { null },
    countryCode = countryCode,
    countryName = countryName,
    photoCount = photoCount,
    thumbnailId = thumbnailId?.ifBlank { null },
)

internal fun VisitedLocation.toDomain(): VisitedPlace = VisitedPlace(
    id = id,
    name = name,
    admin1 = if (hasAdmin1()) admin1.ifBlank { null } else null,
    admin2 = if (hasAdmin2()) admin2.ifBlank { null } else null,
    countryCode = countryCode,
    countryName = countryName,
    photoCount = photoCount,
    thumbnailId = if (hasThumbnailId()) thumbnailId.ifBlank { null } else null,
)

internal fun ExploreMediaItemDto.toDomain(): ExploreMediaItem = ExploreMediaItem(
    id = id,
    filename = filename,
    isVideo = isVideo,
    hasThumbnails = hasThumbnails,
    durationMs = durationMs,
    takenAtLocal = takenAtLocal,
    latitude = latitude,
    longitude = longitude,
    altitude = altitude,
    temperature = temperature,
    windSpeed = windSpeed,
    relativeHumidity = relativeHumidity,
    precipitation = precipitation,
    snow = snow,
    iso = iso,
    exposureTime = exposureTime,
    aperture = aperture,
    focalLength = focalLength,
    sizeBytes = sizeBytes,
    ratio = ratio,
    sortTimestamp = sortTimestamp,
    timezoneOffsetMinutes = timezoneOffsetMinutes,
)

fun VisitedPlace.secondaryLabel(): String {
    if (
        !admin1.isNullOrBlank() &&
        admin1 != name &&
        (countryCode == "US" || countryCode == "CA")
    ) {
        return admin1
    }
    return countryName.ifBlank { admin1.orEmpty() }
}

fun isPlaceScope(locationKey: String): Boolean = locationKey.startsWith("place:") ||
    (locationKey.isNotEmpty() && locationKey.all(Char::isDigit))

fun placeKeyFromLocationId(locationId: Int): String = "place:$locationId"

fun locationContextLinks(place: VisitedPlace): ImmutableList<LocationContextLink> {
    val code = place.countryCode.uppercase()
    if (code.isBlank()) return persistentListOf()
    val links = mutableListOf<LocationContextLink>()
    place.admin1?.takeIf { it.isNotBlank() && it != place.name }?.let { admin1 ->
        links += LocationContextLink(admin1, "admin1:$code:$admin1")
    }
    if (place.countryName.isNotBlank() && place.countryName != place.name) {
        links += LocationContextLink(place.countryName, "country:$code")
    }
    return links.toImmutableList()
}

fun LocationMediaItem.toRemoteMediaSeed(): RemoteMediaSeed = RemoteMediaSeed(
    cloudId = id,
    isVideo = isVideo,
    hasThumbnails = hasThumbnails,
    durationMs = if (hasDurationMs()) durationMs else null,
    ratio = if (ratio > 0f && ratio.isFinite()) ratio else 1f,
    sortTimestamp = if (hasSortTimestamp()) sortTimestamp else 0L,
    timezoneOffsetMinutes = if (hasTimezoneOffsetMinutes()) timezoneOffsetMinutes else 0,
)

fun ExploreMediaItem.toRemoteMediaSeed(): RemoteMediaSeed = RemoteMediaSeed(
    cloudId = id,
    isVideo = isVideo,
    hasThumbnails = hasThumbnails,
    durationMs = durationMs?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt(),
    ratio = if (ratio > 0f && ratio.isFinite()) ratio else 1f,
    sortTimestamp = sortTimestamp,
    timezoneOffsetMinutes = timezoneOffsetMinutes,
)

enum class ExploreSortField(
    val wireField: String,
    val defaultDirection: SortDirection,
) {
    DATE("takenAtLocal", SortDirection.Desc),
    TEMPERATURE("temperature", SortDirection.Desc),
    WIND("windSpeed", SortDirection.Desc),
    HUMIDITY("relativeHumidity", SortDirection.Desc),
    PRECIPITATION("precipitation", SortDirection.Desc),
    SNOW("snow", SortDirection.Desc),
    ISO("iso", SortDirection.Desc),
    SHUTTER("exposureTime", SortDirection.Asc),
    APERTURE("aperture", SortDirection.Asc),
    FOCAL_LENGTH("focalLength", SortDirection.Desc),
    ALTITUDE("altitude", SortDirection.Desc),
    FILE_SIZE("sizeBytes", SortDirection.Desc),
    ;

    fun wireSort(direction: SortDirection): String = "$wireField:${direction.wireValue}"
}

fun formatDate(takenAtLocal: String): String = takenAtLocal.substringBefore('T').ifBlank { "-" }

fun formatTemperature(value: Float?): String = if (value == null || !value.isFinite()) "-" else String.format(Locale.US, "%.1f°C", value)

fun formatWindSpeed(value: Float?): String = if (value == null || !value.isFinite()) "-" else String.format(Locale.US, "%.1f km/h", value)

fun formatHumidity(value: Int?): String = if (value == null) "-" else String.format(Locale.US, "%.1f%%", value.toDouble())

fun formatPrecipitation(value: Float?): String = if (value == null || !value.isFinite()) "-" else String.format(Locale.US, "%.1f mm", value)

fun formatSnow(value: Int?): String = if (value == null) "-" else String.format(Locale.US, "%.1f mm", value.toDouble())

fun formatIso(value: Int?): String = value?.toString() ?: "-"

fun formatShutterSpeed(seconds: Float?): String {
    if (seconds == null || !seconds.isFinite() || seconds <= 0f) return "-"
    return if (seconds >= 1f) {
        String.format(Locale.US, "%.1fs", seconds)
    } else {
        val fraction = 1f / seconds
        if (!fraction.isFinite()) {
            "-"
        } else {
            val denominator = Math.round(fraction)
            if (denominator <= 1) String.format(Locale.US, "%.1fs", seconds) else "1/${denominator}s"
        }
    }
}

fun formatAperture(value: Float?): String = if (value == null || !value.isFinite()) "-" else String.format(Locale.US, "f/%.1f", value)

fun formatFocalLength(mm: Float?): String = if (mm == null || !mm.isFinite()) "-" else "${Math.round(mm)}mm"

fun formatAltitude(meters: Double?): String = if (meters == null || !meters.isFinite()) "-" else "${Math.round(meters)}m"

fun formatFileSize(bytes: Long?): String = if (bytes == null || bytes < 0L) "-" else prettyBytes(bytes)

fun formatExploreMetric(field: ExploreSortField, item: ExploreMediaItem): String = when (field) {
    ExploreSortField.DATE -> formatDate(item.takenAtLocal)
    ExploreSortField.TEMPERATURE -> formatTemperature(item.temperature)
    ExploreSortField.WIND -> formatWindSpeed(item.windSpeed)
    ExploreSortField.HUMIDITY -> formatHumidity(item.relativeHumidity)
    ExploreSortField.PRECIPITATION -> formatPrecipitation(item.precipitation)
    ExploreSortField.SNOW -> formatSnow(item.snow)
    ExploreSortField.ISO -> formatIso(item.iso)
    ExploreSortField.SHUTTER -> formatShutterSpeed(item.exposureTime)
    ExploreSortField.APERTURE -> formatAperture(item.aperture)
    ExploreSortField.FOCAL_LENGTH -> formatFocalLength(item.focalLength)
    ExploreSortField.ALTITUDE -> formatAltitude(item.altitude)
    ExploreSortField.FILE_SIZE -> formatFileSize(item.sizeBytes)
}

private val BYTE_UNITS = arrayOf("B", "KB", "MB", "GB", "TB", "PB", "EB", "ZB", "YB")

private fun prettyBytes(bytes: Long): String {
    if (bytes == 0L) return "0 B"
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024.0 && index < BYTE_UNITS.lastIndex) {
        value /= 1024.0
        index++
    }
    val integerDigits = value.toLong().toString().length
    val decimals = if (integerDigits >= 3) 0 else 1
    val formatted = String.format(Locale.US, "%.${decimals}f", value)
        .let { if (decimals > 0) it.trimEnd('0').trimEnd('.') else it }
    return "$formatted ${BYTE_UNITS[index]}"
}

@Immutable
data class HistogramBar(
    val key: Int,
    val label: String,
    val count: Long,
)

@Immutable
data class ExploreHistograms(
    val dayOfWeek: ImmutableList<HistogramBar>,
    val hourOfDay: ImmutableList<HistogramBar>,
    val weekOfYear: ImmutableList<HistogramBar>,
    val maxDayCount: Long,
    val maxHourCount: Long,
    val maxWeekCount: Long,
)

private val WEEKDAY_NAMES = arrayOf(
    "Sunday",
    "Monday",
    "Tuesday",
    "Wednesday",
    "Thursday",
    "Friday",
    "Saturday",
)
private val DAYS_ORDER = intArrayOf(1, 2, 3, 4, 5, 6, 0)

fun normalizeHistograms(dto: HistogramResponseDto): ExploreHistograms {
    val dayCounts = mutableMapOf<Int, Long>()
    dto.dayOfWeek.forEach { bucket ->
        if (bucket.day in 0..6) {
            dayCounts[bucket.day] = (dayCounts[bucket.day] ?: 0L) + bucket.count
        }
    }
    val days = DAYS_ORDER.map { day ->
        HistogramBar(key = day, label = WEEKDAY_NAMES[day], count = dayCounts[day] ?: 0L)
    }.toImmutableList()

    val hourCounts = mutableMapOf<Int, Long>()
    dto.hourOfDay.forEach { bucket ->
        if (bucket.hour in 0..23) {
            hourCounts[bucket.hour] = (hourCounts[bucket.hour] ?: 0L) + bucket.count
        }
    }
    val hours = (0..23).map { hour ->
        HistogramBar(
            key = hour,
            label = "$hour:00 - ${(hour + 1) % 24}:00",
            count = hourCounts[hour] ?: 0L,
        )
    }.toImmutableList()

    val weekCounts = mutableMapOf<Int, Long>()
    dto.weekOfYear.forEach { bucket ->
        if (bucket.week in 1..53) {
            val key = if (bucket.week == 53) 52 else bucket.week
            weekCounts[key] = (weekCounts[key] ?: 0L) + bucket.count
        }
    }
    val weeks = (1..52).map { week ->
        HistogramBar(key = week, label = "Week $week", count = weekCounts[week] ?: 0L)
    }.toImmutableList()

    return ExploreHistograms(
        dayOfWeek = days,
        hourOfDay = hours,
        weekOfYear = weeks,
        maxDayCount = days.maxOfOrNull { it.count }?.coerceAtLeast(1L) ?: 1L,
        maxHourCount = hours.maxOfOrNull { it.count }?.coerceAtLeast(1L) ?: 1L,
        maxWeekCount = weeks.maxOfOrNull { it.count }?.coerceAtLeast(1L) ?: 1L,
    )
}
