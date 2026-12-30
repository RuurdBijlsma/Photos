package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.network.dto.ExploreMediaItemDto
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.core.network.proto.VisitedLocation
import dev.ruurd.photos.data.repository.RemoteMediaSeed
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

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

class LocationNotFoundException(locationKey: String) :
    Exception("Location not found: $locationKey")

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

fun isPlaceScope(locationKey: String): Boolean =
    locationKey.startsWith("place:") ||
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
    ratio = ratio,
    sortTimestamp = sortTimestamp,
    timezoneOffsetMinutes = timezoneOffsetMinutes,
)
