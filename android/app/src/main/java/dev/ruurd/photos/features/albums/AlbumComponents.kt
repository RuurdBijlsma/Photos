package dev.ruurd.photos.features.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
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
    bypassPlatformThumbnail: Boolean = heightPx > ALBUM_COVER_THUMB_HEIGHT_PX,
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
        bypassPlatformThumbnail,
    ) {
        when {
            effectiveThumbId != null -> {
                val isVideo = album.coverIsVideo == true
                MediaImageRequests.previewModel(
                    localContentUri = album.coverLocalContentUri,
                    cloudId = effectiveThumbId,
                    isVideo = isVideo,
                    hasThumbnails = album.coverHasThumbnails == true,
                    baseUrl = baseUrl,
                    heightPx = minOf(heightPx, MediaImageRequests.previewHeightPx(isVideo)),
                    bypassPlatformThumbnail = bypassPlatformThumbnail && !isVideo,
                )
            }

            album.pendingCount > 0 &&
                (album.pendingCoverLocalUri != null || album.pendingCoverCloudId != null) -> {
                val isVideo = album.pendingCoverIsVideo == true
                MediaImageRequests.previewModel(
                    localContentUri = album.pendingCoverLocalUri,
                    cloudId = album.pendingCoverCloudId,
                    isVideo = isVideo,
                    hasThumbnails = album.pendingCoverHasThumbnails == true,
                    baseUrl = baseUrl,
                    heightPx = minOf(heightPx, MediaImageRequests.previewHeightPx(isVideo)),
                    bypassPlatformThumbnail = bypassPlatformThumbnail && !isVideo,
                )
            }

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
