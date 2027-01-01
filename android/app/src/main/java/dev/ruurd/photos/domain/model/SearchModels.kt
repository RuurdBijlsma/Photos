package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.network.dto.SearchFilterRangesDto
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.core.network.dto.SearchSortBy
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.core.network.proto.SuggestionType
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

enum class DateFilterGranularity {
    MONTH,
    DAY,
}

enum class SearchDatePreset(val label: String) {
    THIS_YEAR("This year"),
    LAST_YEAR("Last year"),
    ;

    fun range(today: LocalDate): Pair<LocalDate, LocalDate> {
        val year = when (this) {
            THIS_YEAR -> today.year
            LAST_YEAR -> today.year - 1
        }
        return LocalDate.of(year, 1, 1) to LocalDate.of(year, 12, 31)
    }
}

@Immutable
data class SearchPersonFilter(
    val id: String,
    val name: String,
)

@Immutable
data class SearchCountryFilter(
    val code: String,
    val name: String,
)

@Immutable
data class SearchFilters(
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val startGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
    val endGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
    val mediaType: SearchMediaType = SearchMediaType.All,
    val personIds: ImmutableList<String> = persistentListOf(),
    val allFacesRequired: Boolean = false,
    val countryCodes: ImmutableList<String> = persistentListOf(),
    val negativeQuery: String = "",
) {
    val hasActiveFilters: Boolean
        get() = startDate != null ||
            endDate != null ||
            mediaType != SearchMediaType.All ||
            personIds.isNotEmpty() ||
            countryCodes.isNotEmpty() ||
            normalizedNegativeQuery() != null

    val activeFilterCount: Int
        get() = (if (startDate != null || endDate != null) 1 else 0) +
            (if (mediaType != SearchMediaType.All) 1 else 0) +
            personIds.size +
            countryCodes.size +
            (if (normalizedNegativeQuery() != null) 1 else 0)

    /** Lower bound formatted as RFC3339 UTC (`YYYY-MM-DDT00:00:00Z`). */
    fun toStartIsoUtc(): String? {
        val date = startDate ?: return null
        val start = when (startGranularity) {
            DateFilterGranularity.MONTH -> date.withDayOfMonth(1)
            DateFilterGranularity.DAY -> date
        }
        return start.atStartOfDay(ZoneOffset.UTC).format(ISO_UTC_START_FORMATTER)
    }

    /** Upper bound formatted as RFC3339 UTC (`YYYY-MM-DDT23:59:59.999Z`). */
    fun toEndIsoUtc(): String? {
        val date = endDate ?: return null
        val end = when (endGranularity) {
            DateFilterGranularity.MONTH -> YearMonth.from(date).atEndOfMonth()
            DateFilterGranularity.DAY -> date
        }
        return end.atTime(23, 59, 59, 999_000_000)
            .atOffset(ZoneOffset.UTC)
            .format(ISO_UTC_END_FORMATTER)
    }

    /** Trimmed negative query, or `null` when blank (so Retrofit omits the query param). */
    fun normalizedNegativeQuery(): String? = negativeQuery.trim().takeIf { it.isNotEmpty() }

    /** Comma-separated country codes, or `null` when empty. */
    fun normalizedCountryCodes(): String? = countryCodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .takeIf { it.isNotEmpty() }?.joinToString(",")

    /** Comma-separated person IDs, or `null` when empty. */
    fun normalizedPersonIds(): String? = personIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        .takeIf { it.isNotEmpty() }?.joinToString(",")

    private companion object {
        val ISO_UTC_START_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'00:00:00'Z'")
        val ISO_UTC_END_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'23:59:59.999'Z'")
    }
}

@Immutable
data class SearchQueryRequest(
    val text: String = "",
    val filters: SearchFilters = SearchFilters(),
    val sortBy: SearchSortBy = SearchSortBy.Relevancy,
    val similarIds: ImmutableList<String> = persistentListOf(),
) {
    /** Trimmed search query text, or `null` when blank (so Retrofit omits the query param). */
    fun normalizedText(): String? = text.trim().takeIf { it.isNotEmpty() }

    val isSimilarMode: Boolean get() = similarIds.isNotEmpty()

    val isFilterOnlyBrowse: Boolean
        get() = text.isBlank() && !isSimilarMode && filters.hasActiveFilters

    val isEmpty: Boolean
        get() = text.isBlank() && !isSimilarMode && !filters.hasActiveFilters

    /** Server always sorts filter-only browse by date regardless of requested sort. */
    val effectiveSortBy: SearchSortBy
        get() = if (isFilterOnlyBrowse) SearchSortBy.Date else sortBy
}

enum class SearchSuggestionKind {
    HISTORY,
    SEARCH,
    ALBUM,
    PERSON,
    LOCATION,
    ;

    companion object {
        fun fromProto(type: SuggestionType): SearchSuggestionKind = when (type) {
            SuggestionType.ALBUM -> ALBUM

            SuggestionType.PERSON -> PERSON

            SuggestionType.LOCATION -> LOCATION

            SuggestionType.SEARCH,
            SuggestionType.UNRECOGNIZED,
            -> SEARCH
        }
    }
}

@Immutable
data class SearchSuggestionItem(
    val text: String,
    val type: SearchSuggestionKind,
    val id: String? = null,
)

@Immutable
data class SearchFilterRanges(
    val availableMonths: ImmutableList<YearMonth> = persistentListOf(),
    val people: ImmutableList<SearchPersonFilter> = persistentListOf(),
    val countries: ImmutableList<SearchCountryFilter> = persistentListOf(),
)

const val MAX_LANDING_PEOPLE = 20

fun landingPeopleFrom(
    people: ImmutableList<Person>,
    max: Int = MAX_LANDING_PEOPLE,
): ImmutableList<Person> = people
    .asSequence()
    .filter { !it.isUnnamed }
    .take(max)
    .toList()
    .toImmutableList()

private val LANDING_MONTH_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

fun searchMonthLabel(month: YearMonth): String = month.atDay(1).format(LANDING_MONTH_FORMATTER)

fun searchMonthFilter(month: YearMonth): SearchFilters = SearchFilters(
    startDate = month.atDay(1),
    endDate = month.atEndOfMonth(),
)

fun mediaTypeFilters(mediaType: SearchMediaType): SearchFilters = SearchFilters(mediaType = mediaType)

@Immutable
data class SearchPage(
    val items: ImmutableList<SimpleTimelineItem>,
    val hasMore: Boolean,
)

sealed class SearchException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class Offline(cause: Throwable? = null) : SearchException("Offline", cause)

    /** Server returned 404 in similar-image search (item not yet analyzed / missing embedding). */
    class AnalysisNotReady(val httpCode: Int = 404) : SearchException("Analysis is not ready yet (HTTP $httpCode)")

    class Http(val httpCode: Int) : SearchException("HTTP $httpCode")

    class Network(cause: Throwable) : SearchException(cause.message ?: cause::class.simpleName.orEmpty(), cause)
}

/**
 * Converts [SearchFilterRangesDto] to domain types.
 *
 * NOTE: The server reverses tuple ordering between `people` and `countries`:
 * - `people`: `[name, personId]`
 * - `countries`: `[countryCode, countryName]`
 */
fun SearchFilterRangesDto.toDomain(): SearchFilterRanges {
    val parsedMonths = availableMonths
        .mapNotNull { raw ->
            try {
                YearMonth.from(LocalDate.parse(raw.trim()))
            } catch (_: DateTimeParseException) {
                null
            }
        }
        .distinct()
        .sorted()
        .toImmutableList()

    val parsedPeople = people
        .mapNotNull { entry ->
            if (entry.size < 2) return@mapNotNull null
            val name = entry[0].trim()
            val id = entry[1].trim()
            if (id.isEmpty() || name.isEmpty()) null else SearchPersonFilter(id = id, name = name)
        }
        .toImmutableList()

    val parsedCountries = countries
        .mapNotNull { entry ->
            if (entry.size < 2) return@mapNotNull null
            val code = entry[0].trim()
            val name = entry[1].trim()
            if (code.isEmpty() || name.isEmpty()) null else SearchCountryFilter(code = code, name = name)
        }
        .toImmutableList()

    return SearchFilterRanges(
        availableMonths = parsedMonths,
        people = parsedPeople,
        countries = parsedCountries,
    )
}
