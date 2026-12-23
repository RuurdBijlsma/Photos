package dev.ruurd.photos.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.core.network.dto.SearchSortBy
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.ui.components.DateRangeFilterHelpers

val SearchFilterChipsRowHeight = 48.dp

/**
 * Scrollable horizontal row below [SearchBarHeader] showing the sort toggle (`Relevancy` / `Date`,
 * locked to `Date` when [isFilterOnlyBrowse] is true) and individually removable chips for each
 * active filter, plus `"Clear all"` when more than one filter is active.
 */
@Composable
fun SearchFilterChipsRow(
    filters: SearchFilters,
    filterRanges: SearchFilterRanges?,
    effectiveSortBy: SearchSortBy,
    isFilterOnlyBrowse: Boolean,
    showSortToggle: Boolean,
    onSortByChange: (SearchSortBy) -> Unit,
    onClearDateFilter: () -> Unit,
    onClearMediaTypeFilter: () -> Unit,
    onClearPeopleFilter: () -> Unit,
    onClearCountriesFilter: () -> Unit,
    onClearNegativeQueryFilter: () -> Unit,
    onClearAllFilters: () -> Unit,
    onOpenFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateLabel = remember(
        filters.startDate,
        filters.endDate,
        filters.startGranularity,
        filters.endGranularity,
    ) {
        DateRangeFilterHelpers.formatDateRangeLabel(
            startDate = filters.startDate,
            endDate = filters.endDate,
            startGranularity = filters.startGranularity,
            endGranularity = filters.endGranularity,
        )
    }

    val peopleLabel = remember(filters.personIds, filters.allFacesRequired, filterRanges?.people) {
        formatPeopleChipLabel(filters, filterRanges)
    }

    val countriesLabel = remember(filters.countryCodes, filterRanges?.countries) {
        formatCountriesChipLabel(filters, filterRanges)
    }

    val negativeQuery = filters.normalizedNegativeQuery()
    val mediaTypeLabel = when (filters.mediaType) {
        SearchMediaType.All -> null
        SearchMediaType.Photo -> "Photos"
        SearchMediaType.Video -> "Videos"
        SearchMediaType.Panorama -> "360 Photos"
    }

    val activeChipGroupCount = (if (dateLabel != null) 1 else 0) +
        (if (mediaTypeLabel != null) 1 else 0) +
        (if (peopleLabel != null) 1 else 0) +
        (if (countriesLabel != null) 1 else 0) +
        (if (negativeQuery != null) 1 else 0)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .height(SearchFilterChipsRowHeight)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSortToggle) {
            SortTogglePill(
                effectiveSortBy = effectiveSortBy,
                lockedToDate = isFilterOnlyBrowse,
                onSortByChange = onSortByChange,
            )
        }

        if (dateLabel != null) {
            RemovableFilterChip(
                label = dateLabel,
                onClick = onOpenFilters,
                onRemove = onClearDateFilter,
                removeContentDescription = "Remove date filter",
            )
        }

        if (mediaTypeLabel != null) {
            RemovableFilterChip(
                label = mediaTypeLabel,
                onClick = onOpenFilters,
                onRemove = onClearMediaTypeFilter,
                removeContentDescription = "Remove media type filter",
            )
        }

        if (peopleLabel != null) {
            RemovableFilterChip(
                label = peopleLabel,
                onClick = onOpenFilters,
                onRemove = onClearPeopleFilter,
                removeContentDescription = "Remove people filter",
            )
        }

        if (countriesLabel != null) {
            RemovableFilterChip(
                label = countriesLabel,
                onClick = onOpenFilters,
                onRemove = onClearCountriesFilter,
                removeContentDescription = "Remove country filter",
            )
        }

        if (negativeQuery != null) {
            RemovableFilterChip(
                label = "Exclude: “$negativeQuery”",
                onClick = onOpenFilters,
                onRemove = onClearNegativeQueryFilter,
                removeContentDescription = "Remove exclude filter",
            )
        }

        if (activeChipGroupCount > 1) {
            TextButton(onClick = onClearAllFilters) {
                Text(text = "Clear all")
            }
        }
    }
}

@Composable
private fun SortTogglePill(
    effectiveSortBy: SearchSortBy,
    lockedToDate: Boolean,
    onSortByChange: (SearchSortBy) -> Unit,
) {
    if (lockedToDate) {
        AssistChip(
            onClick = {},
            enabled = false,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(text = "Date") },
        )
    } else {
        FilterChip(
            selected = effectiveSortBy == SearchSortBy.Date,
            onClick = {
                val next = if (effectiveSortBy == SearchSortBy.Relevancy) {
                    SearchSortBy.Date
                } else {
                    SearchSortBy.Relevancy
                }
                onSortByChange(next)
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.SwapVert,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = {
                Text(
                    text = if (effectiveSortBy == SearchSortBy.Date) "Date" else "Relevancy",
                )
            },
        )
    }
}

@Composable
private fun RemovableFilterChip(
    label: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    removeContentDescription: String,
) {
    InputChip(
        selected = true,
        onClick = onClick,
        label = { Text(text = label, maxLines = 1) },
        trailingIcon = {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = removeContentDescription,
                    modifier = Modifier.size(16.dp),
                )
            }
        },
        modifier = Modifier.height(34.dp),
    )
}

internal fun formatPeopleChipLabel(
    filters: SearchFilters,
    filterRanges: SearchFilterRanges?,
): String? {
    if (filters.personIds.isEmpty()) return null
    val nameById = filterRanges?.people?.associate { it.id to it.name }.orEmpty()
    val names = filters.personIds.map { id -> nameById[id] ?: id }
    return if (names.size == 1) {
        names.first()
    } else {
        val conjunction = if (filters.allFacesRequired) "and" else "or"
        if (names.size == 2) {
            "${names[0]} $conjunction ${names[1]}"
        } else {
            "${names[0]}, ${names[1]} $conjunction ${names.size - 2} more"
        }
    }
}

internal fun formatCountriesChipLabel(
    filters: SearchFilters,
    filterRanges: SearchFilterRanges?,
): String? {
    if (filters.countryCodes.isEmpty()) return null
    val nameByCode = filterRanges?.countries?.associate { it.code to it.name }.orEmpty()
    val labels = filters.countryCodes.map { code ->
        val name = nameByCode[code]
        if (name != null) "$code · $name" else code
    }
    return if (labels.size == 1) {
        labels.first()
    } else {
        "${labels.first()} +${labels.size - 1}"
    }
}
