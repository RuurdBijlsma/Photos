package dev.ruurd.photos.features.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.model.DEFAULT_NEW_ALBUM_NAME
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Shared album destination sheet for multi-select and the viewer: search, filters, instant album
 * creation, and editable albums only (owned or contributed).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumPickerBottomSheet(
    state: AlbumPickerUiState,
    actions: AlbumPickerActions,
    baseUrl: String,
    mediaIds: List<String>,
    onDismiss: () -> Unit,
    onAdded: (albumId: String, message: String) -> Unit,
    modifier: Modifier = Modifier,
    onAlbumCreated: (CreateAlbumOutcome) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var isCreatingNewAlbum by remember { mutableStateOf(false) }
    var busyAlbumId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val isBusy = isCreatingNewAlbum || busyAlbumId != null

    LaunchedEffect(mediaIds) {
        actions.prepare(mediaIds)
    }

    fun createNewAlbum() {
        if (isBusy || !state.isOnline) return
        isCreatingNewAlbum = true
        errorMessage = null
        scope.launch {
            try {
                actions.createAlbum(
                    DEFAULT_NEW_ALBUM_NAME,
                    null,
                    false,
                    mediaIds,
                ).fold(
                    onSuccess = { outcome ->
                        onAlbumCreated(outcome)
                        onDismiss()
                    },
                    onFailure = { error ->
                        errorMessage = if (error is IOException) {
                            "Couldn't reach server. Try again."
                        } else {
                            error.message?.takeIf { it.isNotBlank() } ?: "Couldn't create album."
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                isCreatingNewAlbum = false
            }
        }
    }

    fun pick(album: AlbumSummary) {
        if (isBusy || !state.isOnline) return
        busyAlbumId = album.id
        errorMessage = null
        scope.launch {
            try {
                actions.addToAlbum(album.id, mediaIds).fold(
                    onSuccess = { outcome ->
                        onAdded(album.id, albumAddedMessage(outcome))
                        onDismiss()
                    },
                    onFailure = { error ->
                        errorMessage = if (error is IOException) {
                            "Couldn't reach server. Try again."
                        } else {
                            error.message?.takeIf { it.isNotBlank() } ?: "Couldn't add items."
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                busyAlbumId = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isBusy) onDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Add to album",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss, enabled = !isBusy) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = state.query,
                onValueChange = actions.onQueryChanged,
                placeholder = { Text("Search all albums") },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Search, contentDescription = null)
                },
                singleLine = true,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AlbumFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.selectedFilter == filter,
                        onClick = { actions.setFilter(filter) },
                        label = { Text(filter.label) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Last modified",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!state.isOnline) {
                Text(
                    text = "Connect to the internet to add items to an album.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            errorMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "new_album") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                            .clickable(enabled = state.isOnline && !isBusy) { createNewAlbum() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "New album",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (isCreatingNewAlbum) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                items(state.albums, key = { it.id }) { album ->
                    val isInAlbum = album.id in state.containingAlbumIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                            .clickable(
                                enabled = state.isOnline && !isInAlbum && !isBusy,
                            ) { pick(album) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AlbumCoverImage(
                            album = album,
                            baseUrl = baseUrl,
                            placeholderIconSize = 22.dp,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(PhotosRadii.NestedCard)),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = album.name,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = albumCountLabel(album.effectiveMediaCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        when {
                            busyAlbumId == album.id -> CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )

                            isInAlbum -> Text(
                                text = "In album",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (state.albums.isEmpty()) {
                Text(
                    text = if (state.query.isBlank()) {
                        "No editable albums yet. Create one to get started."
                    } else {
                        "No albums match this search."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        }
    }
}

/** `Add to album` strip shown in the expanded selection sheet; `View all` opens the full picker. */
@Composable
fun AlbumPickerStrip(
    albums: ImmutableList<AlbumSummary>,
    baseUrl: String,
    enabled: Boolean,
    onViewAll: () -> Unit,
    onAlbumClick: (AlbumSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Add to album",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "View all",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onViewAll)
                    .padding(8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            albums.take(4).forEach { album ->
                AlbumCoverImage(
                    album = album,
                    baseUrl = baseUrl,
                    placeholderIconSize = 24.dp,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                        .clickable(enabled = enabled) { onAlbumClick(album) },
                )
            }
        }
    }
}

private fun albumCountLabel(count: Int): String = if (count == 1) "1 item" else "$count items"
