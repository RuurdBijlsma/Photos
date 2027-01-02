package dev.ruurd.photos.features.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.domain.model.DateFilterGranularity
import dev.ruurd.photos.domain.model.SearchDatePreset
import dev.ruurd.photos.domain.model.SearchFilterRanges
import dev.ruurd.photos.domain.model.SearchFilters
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
    var showDatePicker by remember { mutableStateOf(false) }
    var showPeoplePicker by remember { mutableStateOf(false) }
    var showCountryPicker by remember { mutableStateOf(false) }
    val today = remember { LocalDate.now() }

    val availablePeople = filterRanges?.people ?: persistentListOf()
    val peopleSummary = if (draft.personIds.isEmpty()) {
        "Any person"
    } else {
        formatSelectionSummary(
            names = draft.personIds.mapNotNull { id -> availablePeople.firstOrNull { it.id == id }?.name },
            emptyLabel = "${draft.personIds.size} people",
        )
    }

    val availableCountries = filterRanges?.countries ?: persistentListOf()
    val countrySummary = if (draft.countryCodes.isEmpty()) {
        "Any country"
    } else {
        formatSelectionSummary(
            names = draft.countryCodes.mapNotNull { code -> availableCountries.firstOrNull { it.code == code }?.name },
            emptyLabel = "${draft.countryCodes.size} countries",
        )
    }
    val firstCountryCode = draft.countryCodes.firstOrNull()
    val flagCodes = rememberCountryFlagCodes()
    val firstCountryHasFlag = firstCountryCode != null && firstCountryCode.lowercase() in flagCodes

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
                            // Match the OutlinedCard rows above (M3 card token = 12dp = shapes.small).
                            shape = MaterialTheme.shapes.small,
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

                // People section: compact row opening a picker sheet, like the date range above.
                item(key = "section_people") {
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

                        if (filterRanges == null) {
                            RangesUnavailableNote(
                                isLoading = isRangesLoading,
                                hasError = rangesError,
                                label = "people",
                                onRetry = onRetryLoadRanges,
                            )
                        } else if (availablePeople.isNotEmpty()) {
                            OutlinedCard(
                                onClick = { showPeoplePicker = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = peopleSummary,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (draft.personIds.isEmpty()) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "No named people available.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
                    }
                }

                // Countries section: compact row (flag of the first pick) opening a picker sheet.
                item(key = "section_countries") {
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
                            OutlinedCard(
                                onClick = { showCountryPicker = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (firstCountryHasFlag && firstCountryCode != null) {
                                        AsyncImage(
                                            model = CountryFlags.assetUrl(firstCountryCode),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(width = 24.dp, height = 16.dp)
                                                .clip(RoundedCornerShape(2.dp)),
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Public,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = countrySummary,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (draft.countryCodes.isEmpty()) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "No countries available.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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

    if (showPeoplePicker) {
        PeoplePickerSheet(
            persons = availablePeople,
            personClusterIds = personClusterIds,
            baseUrl = baseUrl,
            selectedIds = draft.personIds,
            onToggle = { person ->
                val isSelected = person.id in draft.personIds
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
            onDismiss = { showPeoplePicker = false },
        )
    }

    if (showCountryPicker) {
        CountryPickerSheet(
            countries = availableCountries,
            selectedCodes = draft.countryCodes,
            onToggle = { country ->
                val isSelected = country.code in draft.countryCodes
                val updated = if (isSelected) {
                    draft.countryCodes.filterNot { it == country.code }
                } else {
                    draft.countryCodes + country.code
                }.toImmutableList()
                draft = draft.copy(countryCodes = updated)
            },
            onDismiss = { showCountryPicker = false },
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
