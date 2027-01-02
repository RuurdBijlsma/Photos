package dev.ruurd.photos.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.domain.model.DateFilterGranularity
import dev.ruurd.photos.domain.model.SearchCountryFilter
import dev.ruurd.photos.domain.model.SearchDatePreset
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.domain.model.SearchPersonFilter
import dev.ruurd.photos.ui.components.DateRangeFilterHelpers
import dev.ruurd.photos.ui.components.DateRangeFilterSheet
import dev.ruurd.photos.ui.components.DateRangeSelection
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import java.time.YearMonth

/**
 * Filter bottom sheet for Search.
 *
 * Holds a local draft copy of [initialFilters] so typing in Exclude or toggling checkboxes never
 * recomposes the results grid behind the scrim. Changes are only committed on `"Show results"`
 * (or cleared via `"Reset"`).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchFilterSheet(
    initialFilters: SearchFilters,
    filterRanges: SearchFilterRanges?,
    isRangesLoading: Boolean,
    rangesError: Boolean,
    personClusterIds: ImmutableMap<String, String>,
    baseUrl: String,
    onRetryLoadRanges: () -> Unit,
    onApply: (SearchFilters) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    monthCounts: ImmutableMap<YearMonth, Int> = persistentMapOf(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draft by remember(initialFilters) { mutableStateOf(initialFilters) }
    var peopleQuery by remember { mutableStateOf("") }
    var countriesQuery by remember { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    val today = remember { LocalDate.now() }

    val availablePeople = filterRanges?.people ?: persistentListOf()
    val filteredPeople = remember(availablePeople, peopleQuery) {
        val trimmed = peopleQuery.trim()
        if (trimmed.isEmpty()) {
            availablePeople
        } else {
            availablePeople.filter { it.name.contains(trimmed, ignoreCase = true) }
        }
    }

    val availableCountries = filterRanges?.countries ?: persistentListOf()
    val filteredCountries = remember(availableCountries, countriesQuery) {
        val trimmed = countriesQuery.trim()
        if (trimmed.isEmpty()) {
            availableCountries
        } else {
            availableCountries.filter {
                it.name.contains(trimmed, ignoreCase = true) ||
                    it.code.contains(trimmed, ignoreCase = true)
            }
        }
    }

    val dateLabel = remember(
        draft.startDate,
        draft.endDate,
        draft.startGranularity,
        draft.endGranularity,
    ) {
        DateRangeFilterHelpers.formatDateRangeLabel(
            startDate = draft.startDate,
            endDate = draft.endDate,
            startGranularity = draft.startGranularity,
            endGranularity = draft.endGranularity,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Filters",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close filters",
                    )
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 520.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // Date range section
                item(key = "section_date") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Date range")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = draft.startDate == null && draft.endDate == null,
                                onClick = {
                                    draft = draft.copy(startDate = null, endDate = null)
                                },
                                label = { Text("Any time") },
                            )
                            SearchDatePreset.entries.forEach { preset ->
                                val range = preset.range(today)
                                FilterChip(
                                    selected = draft.startDate == range.first &&
                                        draft.endDate == range.second,
                                    onClick = {
                                        draft = draft.copy(
                                            startDate = range.first,
                                            endDate = range.second,
                                            startGranularity = DateFilterGranularity.MONTH,
                                            endGranularity = DateFilterGranularity.MONTH,
                                        )
                                    },
                                    label = { Text(preset.label) },
                                )
                            }
                        }
                        OutlinedCard(
                            onClick = { showDatePicker = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CalendarMonth,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = dateLabel ?: "Any date",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (dateLabel != null) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (dateLabel != null) {
                                    IconButton(
                                        onClick = {
                                            draft = draft.copy(startDate = null, endDate = null)
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear date range",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }

                // Media type section
                item(key = "section_media_type") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Media type")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val options = listOf(
                                SearchMediaType.All to "All",
                                SearchMediaType.Photo to "Photos",
                                SearchMediaType.Video to "Videos",
                                SearchMediaType.Panorama to "360 Photos",
                            )
                            options.forEach { (type, label) ->
                                FilterChip(
                                    selected = draft.mediaType == type,
                                    onClick = { draft = draft.copy(mediaType = type) },
                                    label = { Text(label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                                )
                            }
                        }
                    }
                }

                // Exclude query section
                item(key = "section_exclude") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionTitle("Exclude")
                        OutlinedTextField(
                            value = draft.negativeQuery,
                            onValueChange = { draft = draft.copy(negativeQuery = it) },
                            placeholder = { Text("E.g. orange") },
                            supportingText = {
                                Text("Excludes matching visual concepts and text.")
                            },
                            singleLine = true,
                            trailingIcon = if (draft.negativeQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { draft = draft.copy(negativeQuery = "") }) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear exclude query",
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                // People section header + search + AND/OR switch
                item(key = "section_people_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SectionTitle("People")
                            if (draft.personIds.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        draft = draft.copy(
                                            personIds = persistentListOf(),
                                            allFacesRequired = false,
                                        )
                                    },
                                ) {
                                    Text("Clear (${draft.personIds.size})")
                                }
                            }
                        }

                        if (draft.personIds.size >= 2) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Must include all selected people",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = draft.allFacesRequired,
                                    onCheckedChange = { draft = draft.copy(allFacesRequired = it) },
                                )
                            }
                        }

                        if (filterRanges == null) {
                            RangesUnavailableNote(
                                isLoading = isRangesLoading,
                                hasError = rangesError,
                                label = "people",
                                onRetry = onRetryLoadRanges,
                            )
                        } else if (availablePeople.isNotEmpty()) {
                            OutlinedTextField(
                                value = peopleQuery,
                                onValueChange = { peopleQuery = it },
                                placeholder = { Text("Search people") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                text = "No named people available.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Keyed people rows so hundreds of people compose lazily without firing all avatar loads.
                items(
                    items = filteredPeople,
                    key = { person -> "person_${person.id}" },
                ) { person ->
                    val isSelected = person.id in draft.personIds
                    PersonFilterRow(
                        person = person,
                        clusterId = personClusterIds[person.id],
                        baseUrl = baseUrl,
                        selected = isSelected,
                        onToggle = {
                            val updated = if (isSelected) {
                                draft.personIds.filterNot { it == person.id }
                            } else {
                                draft.personIds + person.id
                            }.toImmutableList()
                            draft = draft.copy(
                                personIds = updated,
                                allFacesRequired = if (updated.size >= 2) draft.allFacesRequired else false,
                            )
                        },
                    )
                }

                // Countries section header + search
                item(key = "section_countries_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SectionTitle("Countries")
                            if (draft.countryCodes.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        draft = draft.copy(countryCodes = persistentListOf())
                                    },
                                ) {
                                    Text("Clear (${draft.countryCodes.size})")
                                }
                            }
                        }

                        if (filterRanges == null) {
                            RangesUnavailableNote(
                                isLoading = isRangesLoading,
                                hasError = rangesError,
                                label = "countries",
                                onRetry = onRetryLoadRanges,
                            )
                        } else if (availableCountries.isNotEmpty()) {
                            OutlinedTextField(
                                value = countriesQuery,
                                onValueChange = { countriesQuery = it },
                                placeholder = { Text("Search countries") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                text = "No countries available.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                items(
                    items = filteredCountries,
                    key = { country -> "country_${country.code}" },
                ) { country ->
                    val isSelected = country.code in draft.countryCodes
                    CountryFilterRow(
                        country = country,
                        selected = isSelected,
                        onToggle = {
                            val updated = if (isSelected) {
                                draft.countryCodes.filterNot { it == country.code }
                            } else {
                                draft.countryCodes + country.code
                            }.toImmutableList()
                            draft = draft.copy(countryCodes = updated)
                        },
                    )
                }
            }

            HorizontalDivider()

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            draft = SearchFilters()
                        },
                        enabled = draft.hasActiveFilters,
                    ) {
                        Text("Reset")
                    }

                    Button(
                        onClick = {
                            onApply(draft)
                            onDismiss()
                        },
                    ) {
                        Text("Show results")
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        DateRangeFilterSheet(
            initialSelection = DateRangeSelection(
                startDate = draft.startDate,
                endDate = draft.endDate,
                startGranularity = draft.startGranularity,
                endGranularity = draft.endGranularity,
            ),
            availableMonths = filterRanges?.availableMonths ?: persistentListOf(),
            monthCounts = monthCounts,
            isRangesLoading = isRangesLoading,
            onRetryLoadRanges = onRetryLoadRanges,
            onApply = { selection ->
                draft = draft.copy(
                    startDate = selection.startDate,
                    endDate = selection.endDate,
                    startGranularity = selection.startGranularity,
                    endGranularity = selection.endGranularity,
                )
                showDatePicker = false
            },
            onDismiss = { showDatePicker = false },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun RangesUnavailableNote(
    isLoading: Boolean,
    hasError: Boolean,
    label: String,
    onRetry: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = when {
                isLoading -> "Loading $label…"
                hasError -> "Couldn't load $label."
                else -> "Filter $label aren't loaded yet."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (!isLoading) {
            TextButton(onClick = onRetry) {
                Text("Retry")
            }
        }
    }
}

@Composable
private fun PersonFilterRow(
    person: SearchPersonFilter,
    clusterId: String?,
    baseUrl: String,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (baseUrl.isNotBlank()) {
            val context = LocalContext.current
            val request = remember(baseUrl, person.id, clusterId) {
                PersonImageRequests.avatarRequest(
                    context = context,
                    baseUrl = baseUrl,
                    personId = person.id,
                    clusterId = clusterId,
                    size = PersonAvatarSize.Compact,
                )
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = person.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
        )
    }
}

@Composable
private fun CountryFilterRow(
    country: SearchCountryFilter,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${country.code} · ${country.name}",
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
        )
    }
}
