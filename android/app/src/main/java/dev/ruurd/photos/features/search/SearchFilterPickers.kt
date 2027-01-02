package dev.ruurd.photos.features.search

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import dev.ruurd.photos.domain.model.SearchCountryFilter
import dev.ruurd.photos.domain.model.SearchPersonFilter
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap

// Multi-select pickers for the Search filter sheet. People and countries open as nested sheets
// instead of inline lists so the filter sheet stays short (the date range already works this way).

/** Country-flag SVGs bundled under `assets/flags` (country-flag-icons, MIT — see LICENSE there). */
internal object CountryFlags {
    private const val DIR = "flags"

    /** Lowercased ISO alpha-2 codes that have a bundled flag. */
    fun availableCodes(context: Context): Set<String> = context.assets
        .list(DIR)
        ?.filter { it.endsWith(".svg") }
        ?.mapTo(mutableSetOf()) { it.removeSuffix(".svg").lowercase() }
        .orEmpty()

    fun assetUrl(code: String): String = "file:///android_asset/$DIR/${code.lowercase()}.svg"
}

@Composable
internal fun rememberCountryFlagCodes(): Set<String> {
    val context = LocalContext.current
    return remember(context) { CountryFlags.availableCodes(context) }
}

/** "Heit, Berber, Jorn…" (UI truncates with ellipsis), or [emptyLabel] when [names] is empty. */
internal fun formatSelectionSummary(names: List<String>, emptyLabel: String): String = if (names.isEmpty()) emptyLabel else names.joinToString(", ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> MultiSelectPickerSheet(
    title: String,
    searchPlaceholder: String,
    emptyNote: String,
    items: ImmutableList<T>,
    keyOf: (T) -> String,
    matchesQuery: (T, String) -> Boolean,
    isSelected: (T) -> Boolean,
    onToggle: (T) -> Unit,
    onDismiss: () -> Unit,
    rowContent: @Composable (item: T, selected: Boolean, onToggle: () -> Unit) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val filtered = remember(items, query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            items
        } else {
            items.filter { matchesQuery(it, trimmed) }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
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
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close $title",
                    )
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 480.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "picker_search") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(searchPlaceholder) },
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
                }

                if (filtered.isEmpty()) {
                    item(key = "picker_empty") {
                        Text(
                            text = emptyNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    // Keyed rows so long lists compose lazily without loading every thumbnail.
                    items(
                        items = filtered,
                        key = keyOf,
                    ) { item ->
                        rowContent(item, isSelected(item)) { onToggle(item) }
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
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = onDismiss) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
internal fun PeoplePickerSheet(
    persons: ImmutableList<SearchPersonFilter>,
    personClusterIds: ImmutableMap<String, String>,
    baseUrl: String,
    selectedIds: ImmutableList<String>,
    onToggle: (SearchPersonFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    MultiSelectPickerSheet(
        title = "People",
        searchPlaceholder = "Search people",
        emptyNote = "No people match your search.",
        items = persons,
        keyOf = { "person_${it.id}" },
        matchesQuery = { person, query -> person.name.contains(query, ignoreCase = true) },
        isSelected = { it.id in selectedIds },
        onToggle = onToggle,
        onDismiss = onDismiss,
    ) { person, selected, toggle ->
        PersonFilterRow(
            person = person,
            clusterId = personClusterIds[person.id],
            baseUrl = baseUrl,
            selected = selected,
            onToggle = toggle,
        )
    }
}

@Composable
internal fun CountryPickerSheet(
    countries: ImmutableList<SearchCountryFilter>,
    selectedCodes: ImmutableList<String>,
    onToggle: (SearchCountryFilter) -> Unit,
    onDismiss: () -> Unit,
) {
    MultiSelectPickerSheet(
        title = "Countries",
        searchPlaceholder = "Search countries",
        emptyNote = "No countries match your search.",
        items = countries,
        keyOf = { "country_${it.code}" },
        matchesQuery = { country, query ->
            country.name.contains(query, ignoreCase = true) ||
                country.code.contains(query, ignoreCase = true)
        },
        isSelected = { it.code in selectedCodes },
        onToggle = onToggle,
        onDismiss = onDismiss,
    ) { country, selected, toggle ->
        CountryFilterRow(
            country = country,
            selected = selected,
            onToggle = toggle,
        )
    }
}

@Composable
internal fun PersonFilterRow(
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
            Spacer(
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
internal fun CountryFilterRow(
    country: SearchCountryFilter,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val flagCodes = rememberCountryFlagCodes()
    val hasFlag = country.code.lowercase() in flagCodes
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasFlag) {
            AsyncImage(
                model = CountryFlags.assetUrl(country.code),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width = 24.dp, height = 16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Text(
            text = if (hasFlag) country.name else "${country.code} · ${country.name}",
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
