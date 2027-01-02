package dev.ruurd.photos.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import dev.ruurd.photos.domain.model.SearchSuggestionKind
import kotlinx.collections.immutable.ImmutableList

@Composable
fun SearchSuggestionsPanel(
    query: String,
    suggestions: ImmutableList<SearchSuggestionUiItem>,
    recentHistory: ImmutableList<String>,
    baseUrl: String,
    topPadding: Dp,
    bottomPadding: Dp,
    onSearchSubmit: (String) -> Unit,
    onSuggestionClick: (SearchSuggestionUiItem) -> Unit,
    onHistoryClick: (String) -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showRecentHistory = query.isBlank()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(
                WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
            ),
        contentPadding = PaddingValues(
            top = topPadding + 4.dp,
            bottom = bottomPadding + 16.dp,
        ),
    ) {
        if (showRecentHistory) {
            if (recentHistory.isNotEmpty()) {
                item(key = "recent_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Recent searches",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onClearHistory) {
                            Text(text = "Clear history")
                        }
                    }
                }
                items(
                    items = recentHistory,
                    key = { "history_$it" },
                ) { entry ->
                    HistorySuggestionRow(
                        text = entry,
                        onClick = { onHistoryClick(entry) },
                        onRemove = { onRemoveHistoryItem(entry) },
                    )
                }
            }
        } else {
            item(key = "search_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSearchSubmit(query.trim()) }
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(
                        text = "Search “${query.trim()}”",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            items(
                items = suggestions,
                key = { item ->
                    val s = item.suggestion
                    "${s.type.name}_${s.id.orEmpty()}_${s.text}"
                },
            ) { item ->
                SuggestionRow(
                    item = item,
                    query = query,
                    baseUrl = baseUrl,
                    onClick = { onSuggestionClick(item) },
                    onRemoveHistory = if (item.suggestion.type == SearchSuggestionKind.HISTORY) {
                        { onRemoveHistoryItem(item.suggestion.text) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun HistorySuggestionRow(
    text: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove from history",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SuggestionRow(
    item: SearchSuggestionUiItem,
    query: String,
    baseUrl: String,
    onClick: () -> Unit,
    onRemoveHistory: (() -> Unit)?,
) {
    val suggestion = item.suggestion
    val highlighted = remember(suggestion.text, query) {
        highlightMatch(text = suggestion.text, query = query)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = if (onRemoveHistory != null) 4.dp else 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SuggestionLeadingIcon(
            suggestion = suggestion,
            personClusterId = item.personClusterId,
            baseUrl = baseUrl,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = highlighted,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = suggestionSubtitle(suggestion.type)
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        val showChevron = when (suggestion.type) {
            SearchSuggestionKind.ALBUM,
            SearchSuggestionKind.PERSON,
            SearchSuggestionKind.LOCATION,
            -> !suggestion.id.isNullOrBlank()

            SearchSuggestionKind.SEARCH,
            SearchSuggestionKind.HISTORY,
            -> false
        }
        if (showChevron) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        if (onRemoveHistory != null) {
            IconButton(onClick = onRemoveHistory) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Remove from history",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun SuggestionLeadingIcon(
    suggestion: SearchSuggestionItem,
    personClusterId: String?,
    baseUrl: String,
) {
    if (suggestion.type == SearchSuggestionKind.PERSON && suggestion.id != null && baseUrl.isNotBlank()) {
        val context = LocalContext.current
        val request = remember(baseUrl, suggestion.id, personClusterId) {
            PersonImageRequests.avatarRequest(
                context = context,
                baseUrl = baseUrl,
                personId = suggestion.id,
                clusterId = personClusterId,
                size = PersonAvatarSize.Compact,
            )
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
        return
    }

    val icon = when (suggestion.type) {
        SearchSuggestionKind.HISTORY -> Icons.Default.History
        SearchSuggestionKind.SEARCH -> Icons.Default.Search
        SearchSuggestionKind.ALBUM -> Icons.Default.PhotoAlbum
        SearchSuggestionKind.PERSON -> Icons.Default.Search
        SearchSuggestionKind.LOCATION -> Icons.Default.LocationOn
    }
    val containerColor = when (suggestion.type) {
        SearchSuggestionKind.ALBUM -> MaterialTheme.colorScheme.secondaryContainer

        SearchSuggestionKind.LOCATION -> MaterialTheme.colorScheme.tertiaryContainer

        SearchSuggestionKind.SEARCH -> MaterialTheme.colorScheme.primaryContainer

        SearchSuggestionKind.HISTORY,
        SearchSuggestionKind.PERSON,
        -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when (suggestion.type) {
        SearchSuggestionKind.ALBUM -> MaterialTheme.colorScheme.onSecondaryContainer

        SearchSuggestionKind.LOCATION -> MaterialTheme.colorScheme.onTertiaryContainer

        SearchSuggestionKind.SEARCH -> MaterialTheme.colorScheme.onPrimaryContainer

        SearchSuggestionKind.HISTORY,
        SearchSuggestionKind.PERSON,
        -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun suggestionSubtitle(type: SearchSuggestionKind): String? = when (type) {
    SearchSuggestionKind.ALBUM -> "Album"

    SearchSuggestionKind.PERSON -> "Person"

    SearchSuggestionKind.LOCATION -> "Place"

    SearchSuggestionKind.HISTORY,
    SearchSuggestionKind.SEARCH,
    -> null
}

internal fun highlightMatch(
    text: String,
    query: String,
): AnnotatedString {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return AnnotatedString(text)
    val startIndex = text.indexOf(trimmed, ignoreCase = true)
    if (startIndex < 0) return AnnotatedString(text)
    val endIndex = (startIndex + trimmed.length).coerceAtMost(text.length)
    return buildAnnotatedString {
        append(text)
        addStyle(
            style = SpanStyle(fontWeight = FontWeight.Bold),
            start = startIndex,
            end = endIndex,
        )
    }
}
