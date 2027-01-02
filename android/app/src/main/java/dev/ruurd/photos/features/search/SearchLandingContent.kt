package dev.ruurd.photos.features.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Panorama
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.core.network.dto.SearchMediaType
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.domain.model.mediaTypeFilters
import dev.ruurd.photos.domain.model.searchMonthFilter
import dev.ruurd.photos.domain.model.searchMonthLabel
import kotlinx.collections.immutable.ImmutableList
import java.time.YearMonth

private val SEARCH_TIP_PHRASES = listOf(
    "colourful sunsets",
    "Alice and me laughing",
    "beach at golden hour",
    "city lights at night",
)

private data class LandingShortcut(
    val label: String,
    val icon: ImageVector,
    val filters: SearchFilters,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchLandingContent(
    placeholderSuggestion: String?,
    recentHistory: ImmutableList<String>,
    people: ImmutableList<Person>,
    availableMonths: ImmutableList<YearMonth>,
    baseUrl: String,
    topPadding: Dp,
    bottomPadding: Dp,
    onPersonClick: (String) -> Unit,
    onApplyFilters: (SearchFilters) -> Unit,
    onHistoryClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // The floating search pill rides above the keyboard, so the scroll area must clear the
    // keyboard plus the pill. bottomPadding already covers the nav bar + pill, so only add the
    // part of the ime inset the nav bar doesn't already account for.
    val imeAboveNavBar = (
        WindowInsets.ime.asPaddingValues().calculateBottomPadding() -
            WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        ).coerceAtLeast(0.dp)
    val tipPhrases = remember(placeholderSuggestion) {
        val suggestion = placeholderSuggestion?.trim()?.takeIf { it.isNotEmpty() }
        val pool = SEARCH_TIP_PHRASES.shuffled()
        if (suggestion != null) listOf(suggestion, pool.first()) else pool.take(2)
    }
    val latestMonth = availableMonths.maxOrNull()
    val shortcuts = buildList {
        add(LandingShortcut("Videos", Icons.Default.Movie, mediaTypeFilters(SearchMediaType.Video)))
        add(LandingShortcut("360 Photos", Icons.Default.Panorama, mediaTypeFilters(SearchMediaType.Panorama)))
        if (latestMonth != null) {
            add(
                LandingShortcut(
                    label = searchMonthLabel(latestMonth),
                    icon = Icons.Default.CalendarMonth,
                    filters = searchMonthFilter(latestMonth),
                ),
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = topPadding, bottom = bottomPadding + imeAboveNavBar, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Default.Lightbulb,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Try describing what you want",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = "Try typing “${tipPhrases[0]}” or “${tipPhrases[1]}”",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (people.isNotEmpty() && baseUrl.isNotBlank()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(people, key = { it.id }) { person ->
                    val request = remember(context, baseUrl, person.id, person.mainClusterId) {
                        PersonImageRequests.avatarRequest(
                            context = context,
                            baseUrl = baseUrl,
                            personId = person.id,
                            clusterId = person.mainClusterId,
                            size = PersonAvatarSize.Compact,
                        )
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = person.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable { onPersonClick(person.id) },
                    )
                }
            }
        }

        shortcuts.forEach { shortcut ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onApplyFilters(shortcut.filters) }
                    .padding(vertical = 8.dp),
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
                        imageVector = shortcut.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Text(
                    text = shortcut.label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (recentHistory.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Recent searches",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    recentHistory.forEach { entry ->
                        SuggestionChip(
                            onClick = { onHistoryClick(entry) },
                            label = { Text(text = entry, maxLines = 1) },
                        )
                    }
                }
            }
        }
    }
}
