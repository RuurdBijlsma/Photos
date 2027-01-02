package dev.ruurd.photos.features.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.LocalTimelineTileBoundsRegistry
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.ExploreMediaItem
import dev.ruurd.photos.domain.model.ExploreSortField
import dev.ruurd.photos.domain.model.MediaInfoFormat
import dev.ruurd.photos.domain.model.formatDate
import dev.ruurd.photos.domain.model.formatExploreMetric
import dev.ruurd.photos.domain.model.formatFileSize
import dev.ruurd.photos.domain.model.formatIso
import dev.ruurd.photos.domain.model.formatTemperature
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.toImmutableList

private val SORT_FIELDS = ExploreSortField.entries.toImmutableList()
private val THUMB_SIZE = 56.dp
private val THUMB_CORNER_DP = 12f
private val THUMB_CORNERS = TileCornerRadii(
    topStartDp = THUMB_CORNER_DP,
    topEndDp = THUMB_CORNER_DP,
    bottomEndDp = THUMB_CORNER_DP,
    bottomStartDp = THUMB_CORNER_DP,
)
private const val EXPLORE_ROW_THUMB_HEIGHT_PX = 240

@Composable
fun ExploreSortChipsRow(
    selectedField: ExploreSortField,
    direction: SortDirection,
    onChipClick: (ExploreSortField) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items = SORT_FIELDS, key = { it.name }) { field ->
            val selected = field == selectedField
            FilterChip(
                selected = selected,
                onClick = { onChipClick(field) },
                label = {
                    Text(
                        text = field.chipLabel(),
                        maxLines = 1,
                    )
                },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            imageVector = if (direction == SortDirection.Asc) {
                                Icons.Rounded.ArrowUpward
                            } else {
                                Icons.Rounded.ArrowDownward
                            },
                            contentDescription = if (direction == SortDirection.Asc) {
                                "Ascending"
                            } else {
                                "Descending"
                            },
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
fun ExploreBrowserRow(
    item: ExploreMediaItem,
    projectionId: String,
    localContentUri: String?,
    serverUrl: String,
    sortField: ExploreSortField,
    isHidden: Boolean,
    onClick: (sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
) {
    val boundsRegistry = LocalTimelineTileBoundsRegistry.current
    val coordsHolder = remember { arrayOfNulls<LayoutCoordinates>(1) }

    DisposableEffect(boundsRegistry, projectionId) {
        onDispose {
            boundsRegistry.unregister(projectionId, coordsHolder[0])
        }
    }

    val thumbnailModel = remember(
        localContentUri,
        item.id,
        item.isVideo,
        item.hasThumbnails,
        serverUrl,
    ) {
        MediaImageRequests.previewModel(
            localContentUri = localContentUri,
            cloudId = item.id,
            isVideo = item.isVideo,
            hasThumbnails = item.hasThumbnails,
            baseUrl = serverUrl,
            heightPx = EXPLORE_ROW_THUMB_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }

    val metricPillText = remember(sortField, item) {
        formatMetricPill(sortField = sortField, item = item)
    }
    val secondaryText = remember(sortField, item) {
        buildSecondaryMetadata(sortField = sortField, item = item)
    }
    val durationLabel = remember(item.isVideo, item.durationMs) {
        if (item.isVideo) MediaInfoFormat.formatDuration(item.durationMs) else null
    }
    val hasLocation = item.latitude != null && item.longitude != null

    val rowShape = RoundedCornerShape(PhotosRadii.NestedCard)
    val thumbShape = RoundedCornerShape(THUMB_CORNER_DP.dp)

    Surface(
        shape = rowShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(rowShape)
            .clickable {
                val rect = coordsHolder[0]?.takeIf { it.isAttached }?.boundsInRoot()
                onClick(rect, THUMB_CORNERS)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(THUMB_SIZE)
                    .clip(thumbShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .onPlaced { coords ->
                        coordsHolder[0] = coords
                        boundsRegistry.register(projectionId, coords, THUMB_CORNERS)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (item.isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.size(22.dp),
                )
                if (thumbnailModel != null) {
                    AsyncImage(
                        model = thumbnailModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = if (isHidden) 0f else 1f },
                    )
                }
                if (item.isVideo && !isHidden) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(3.dp)
                            .clip(RoundedCornerShape(PhotosRadii.TileOverlay))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 3.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Video",
                            tint = Color.White,
                            modifier = Modifier.size(10.dp),
                        )
                        if (durationLabel != null) {
                            Text(
                                text = durationLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.filename.ifBlank { formatDate(item.takenAtLocal) },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasLocation) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = "Has location",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = secondaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (metricPillText == EMPTY_VALUE) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                },
            ) {
                Text(
                    text = metricPillText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (metricPillText == EMPTY_VALUE) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
fun ExploreBrowserSkeletonRow(modifier: Modifier = Modifier) {
    val rowShape = RoundedCornerShape(PhotosRadii.NestedCard)
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(
        shape = rowShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(THUMB_SIZE)
                    .clip(RoundedCornerShape(THUMB_CORNER_DP.dp))
                    .background(placeholderColor),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.65f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(placeholderColor),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.45f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(placeholderColor.copy(alpha = 0.7f)),
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .width(64.dp)
                    .height(28.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(placeholderColor),
            )
        }
    }
}

private fun ExploreSortField.chipLabel(): String = when (this) {
    ExploreSortField.DATE -> "Date"
    ExploreSortField.TEMPERATURE -> "Temp"
    ExploreSortField.WIND -> "Wind"
    ExploreSortField.HUMIDITY -> "Humidity"
    ExploreSortField.PRECIPITATION -> "Downfall"
    ExploreSortField.SNOW -> "Snow"
    ExploreSortField.ISO -> "ISO"
    ExploreSortField.SHUTTER -> "Shutter"
    ExploreSortField.APERTURE -> "Aperture"
    ExploreSortField.FOCAL_LENGTH -> "Focal"
    ExploreSortField.ALTITUDE -> "Altitude"
    ExploreSortField.FILE_SIZE -> "Size"
}

private fun formatMetricPill(
    sortField: ExploreSortField,
    item: ExploreMediaItem,
): String {
    val raw = formatExploreMetric(field = sortField, item = item)
    if (raw == "-") return EMPTY_VALUE
    return when (sortField) {
        ExploreSortField.ISO -> "ISO $raw"
        else -> raw
    }
}

private fun buildSecondaryMetadata(
    sortField: ExploreSortField,
    item: ExploreMediaItem,
): String {
    val parts = buildList {
        val date = formatDate(item.takenAtLocal)
        if (sortField != ExploreSortField.DATE && date != "-") {
            add(date)
        }
        if (sortField != ExploreSortField.TEMPERATURE && item.temperature != null) {
            val temp = formatTemperature(item.temperature)
            if (temp != "-") add(temp)
        }
        if (sortField != ExploreSortField.ISO && item.iso != null) {
            val iso = formatIso(item.iso)
            if (iso != "-") add("ISO $iso")
        }
        if (sortField != ExploreSortField.FILE_SIZE && item.sizeBytes != null) {
            val size = formatFileSize(item.sizeBytes)
            if (size != "-") add(size)
        }
    }
    return if (parts.isEmpty()) EMPTY_VALUE else parts.joinToString(" · ")
}

private const val EMPTY_VALUE = "—"
