package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.Serializable

/** Media type filter sent as lowercase `mediaType` query param to `/api/search*`. */
enum class SearchMediaType(val queryValue: String) {
    All("all"),
    Photo("photo"),
    Video("video"),
    Panorama("panorama"),
}

/** Sort order sent as lowercase `sortBy` query param to `/api/search*`. */
enum class SearchSortBy(val queryValue: String) {
    Relevancy("relevancy"),
    Date("date"),
}

/**
 * Response payload from `GET /api/search/params`.
 *
 * Tuple ordering differs intentionally between lists (matching server `service.rs`):
 * - [people] entries are `[name, personId]` (name first, ID second).
 * - [countries] entries are `[countryCode, countryName]` (code first, name second).
 * - [availableMonths] contains distinct `YYYY-MM-DD` date strings ordered ascending (no counts).
 */
@Serializable
data class SearchFilterRangesDto(
    val availableMonths: List<String> = emptyList(),
    val people: List<List<String>> = emptyList(),
    val countries: List<List<String>> = emptyList(),
)
