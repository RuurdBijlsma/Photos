package dev.ruurd.photos.features.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.network.dto.SearchSortBy

val SearchSortHeaderHeight = 48.dp

internal fun sortHeaderLabel(sortBy: SearchSortBy): String = when (sortBy) {
    SearchSortBy.Relevancy -> "Most relevant"
    SearchSortBy.Date -> "Most recent"
}

@Composable
fun SearchSortHeader(
    effectiveSortBy: SearchSortBy,
    onSortByChange: (SearchSortBy) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(SearchSortHeaderHeight)
                .clip(CircleShape)
                .clickable { expanded = true }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sortHeaderLabel(effectiveSortBy),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = "Change sort order",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            SearchSortBy.entries.forEach { sortBy ->
                DropdownMenuItem(
                    text = { Text(sortHeaderLabel(sortBy)) },
                    onClick = {
                        expanded = false
                        onSortByChange(sortBy)
                    },
                )
            }
        }
    }
}
