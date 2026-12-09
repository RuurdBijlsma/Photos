package dev.ruurd.photos.features.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun AlbumCoverImage(
    album: AlbumSummary,
    baseUrl: String,
    modifier: Modifier = Modifier,
    heightPx: Int = ALBUM_COVER_THUMB_HEIGHT_PX,
    placeholderIconSize: Dp = 32.dp,
) {
    val effectiveThumbId = album.effectiveThumbnailId
    val model = remember(
        effectiveThumbId,
        album.coverLocalContentUri,
        album.coverIsVideo,
        album.coverHasThumbnails,
        album.pendingCount,
        album.pendingCoverLocalUri,
        album.pendingCoverCloudId,
        album.pendingCoverIsVideo,
        album.pendingCoverHasThumbnails,
        baseUrl,
        heightPx,
    ) {
        when {
            effectiveThumbId != null -> MediaImageRequests.previewModel(
                localContentUri = album.coverLocalContentUri,
                cloudId = effectiveThumbId,
                isVideo = album.coverIsVideo == true,
                hasThumbnails = album.coverHasThumbnails == true,
                baseUrl = baseUrl,
                heightPx = heightPx,
                bypassPlatformThumbnail = false,
            )

            album.pendingCount > 0 &&
                (album.pendingCoverLocalUri != null || album.pendingCoverCloudId != null) ->
                MediaImageRequests.previewModel(
                    localContentUri = album.pendingCoverLocalUri,
                    cloudId = album.pendingCoverCloudId,
                    isVideo = album.pendingCoverIsVideo == true,
                    hasThumbnails = album.pendingCoverHasThumbnails == true,
                    baseUrl = baseUrl,
                    heightPx = heightPx,
                    bypassPlatformThumbnail = false,
                )

            else -> null
        }
    }

    var hasLoadError by remember(model) { mutableStateOf(false) }

    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (model != null && !hasLoadError) {
            AsyncImage(
                model = model,
                contentDescription = album.name,
                contentScale = ContentScale.Crop,
                onError = { hasLoadError = true },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = album.name,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(placeholderIconSize),
            )
        }
    }
}

@Composable
fun CollaboratorAvatar(
    name: String,
    avatarId: String?,
    baseUrl: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val model = remember(avatarId, baseUrl) {
        if (avatarId.isNullOrBlank() || baseUrl.isBlank()) {
            null
        } else {
            MediaImageRequests.previewModel(
                localContentUri = null,
                cloudId = avatarId,
                isVideo = false,
                hasThumbnails = false,
                baseUrl = baseUrl,
                heightPx = AVATAR_THUMB_HEIGHT_PX,
                bypassPlatformThumbnail = false,
            )
        }
    }
    var hasLoadError by remember(model) { mutableStateOf(false) }
    val initial = name.trim().take(1).uppercase(LocalLocale.current.platformLocale).ifEmpty { "?" }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (model != null && !hasLoadError) {
            AsyncImage(
                model = model,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                onError = { hasLoadError = true },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initial,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
fun CreateAlbumDialog(
    onDismiss: () -> Unit,
    onCreate: suspend (name: String, description: String?, isPublic: Boolean) -> Result<*>,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var isPublic by rememberSaveable { mutableStateOf(false) }
    var isCreating by rememberSaveable { mutableStateOf(false) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }

    val trimmedName = name.trim()

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        shape = RoundedCornerShape(PhotosRadii.Dialog),
        title = { Text("New album") },
        modifier = modifier,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        errorMessage = null
                    },
                    label = { Text("Album name") },
                    singleLine = true,
                    enabled = !isCreating,
                    shape = RoundedCornerShape(PhotosRadii.NestedCard),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !isCreating,
                    shape = RoundedCornerShape(PhotosRadii.NestedCard),
                    modifier = Modifier.fillMaxWidth(),
                )

                Surface(
                    shape = RoundedCornerShape(PhotosRadii.NestedCard),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                        .clickable(enabled = !isCreating) { isPublic = !isPublic },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Public link",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Anyone with the link can view",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = isPublic,
                            enabled = !isCreating,
                            onCheckedChange = { isPublic = it },
                        )
                    }
                }

                if (!isOnline && errorMessage == null) {
                    Text(
                        text = "Connect to the internet to create an album.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                errorMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = trimmedName.isNotEmpty() && isOnline && !isCreating,
                onClick = {
                    if (trimmedName.isEmpty() || isCreating) return@Button
                    isCreating = true
                    errorMessage = null
                    scope.launch {
                        try {
                            val result = onCreate(
                                trimmedName,
                                description.trim().ifEmpty { null },
                                isPublic,
                            )
                            result.fold(
                                onSuccess = { onDismiss() },
                                onFailure = { err ->
                                    errorMessage = when (err) {
                                        is IOException -> "Couldn't reach server. Try again."

                                        else -> err.message?.takeIf { it.isNotBlank() }
                                            ?: "Couldn't create album."
                                    }
                                },
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } finally {
                            isCreating = false
                        }
                    }
                },
            ) {
                if (isCreating) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isCreating,
            ) {
                Text("Cancel")
            }
        },
    )
}

fun AlbumSort.displayLabel(): String = when (this) {
    AlbumSort.DateAsc -> "Oldest first"
    AlbumSort.DateDesc -> "Newest first"
    AlbumSort.AddedAsc -> "Added (oldest)"
    AlbumSort.AddedDesc -> "Added (newest)"
    AlbumSort.None -> "Custom order"
}

fun AlbumSortField.displayLabel(): String = when (this) {
    AlbumSortField.UpdatedAt -> "Recently updated"
    AlbumSortField.LatestPhoto -> "Most recent photo"
    AlbumSortField.Name -> "Album title"
}

fun formatAlbumDateRange(
    earliestMs: Long?,
    latestMs: Long?,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String? {
    val startMs = earliestMs ?: latestMs ?: return null
    val endMs = latestMs ?: startMs
    val startDate = Instant.ofEpochMilli(minOf(startMs, endMs)).atZone(zoneId).toLocalDate()
    val endDate = Instant.ofEpochMilli(maxOf(startMs, endMs)).atZone(zoneId).toLocalDate()

    return when {
        startDate == endDate -> startDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))

        startDate.year == endDate.year && startDate.month == endDate.month -> {
            val monthYear = endDate.format(DateTimeFormatter.ofPattern("MMM yyyy", locale))
            "${startDate.dayOfMonth}–${endDate.dayOfMonth} $monthYear"
        }

        startDate.year == endDate.year -> {
            val startFmt = startDate.format(DateTimeFormatter.ofPattern("d MMM", locale))
            val endFmt = endDate.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale))
            "$startFmt – $endFmt"
        }

        else -> {
            val fmt = DateTimeFormatter.ofPattern("MMM yyyy", locale)
            "${startDate.format(fmt)} – ${endDate.format(fmt)}"
        }
    }
}

internal const val ALBUM_COVER_THUMB_HEIGHT_PX = 480
private const val AVATAR_THUMB_HEIGHT_PX = 144
