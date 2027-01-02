package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.mediaInfoUiModel
import dev.ruurd.photos.ui.theme.PhotosRadii

/**
 * Inline Media Info panel anchored directly beneath the active photo/video in shared vertical
 * coordinate space. Measured unbounded by the parent Layout so dragging upward continuously scrolls
 * the info content and pushes the photo smoothly off the top of the viewport.
 */
@Composable
fun MediaInfoPanel(
    details: MediaDetails?,
    localInfo: LocalMediaInfo?,
    item: TimelineMediaProjection?,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
    isDetailsLoading: Boolean = false,
    hasDetailsFailed: Boolean = false,
    canEditDateTime: Boolean = false,
    canEditTimezone: Boolean = false,
    onEditDateTime: (focusTimezone: Boolean) -> Unit = {},
    canEditCaption: Boolean = false,
    onEditCaption: () -> Unit = {},
    canEditLocation: Boolean = false,
    needsLocationPermission: Boolean = false,
    isLocalLocationWritable: Boolean = false,
    onEditLocation: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
    baseUrl: String = "",
    onOpenAlbum: (albumId: String) -> Unit = {},
    onOpenPerson: (personId: String) -> Unit = {},
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
    isMiniMapActive: Boolean = false,
    isBinMode: Boolean = false,
    sourceAlbumId: String? = null,
    sourcePersonId: String? = null,
) {
    val model = remember(details, localInfo, item, isOnline, isDetailsLoading, hasDetailsFailed, isBinMode) {
        mediaInfoUiModel(
            details = details,
            localInfo = localInfo,
            item = item,
            isOnline = isOnline,
            isDetailsLoading = isDetailsLoading,
            hasDetailsFailed = hasDetailsFailed,
            isBinMode = isBinMode,
        )
    }

    Surface(
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 10.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Drag handle pill
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
                )
            }

            // Capture Date & Time + Timezone
            if (model.captureDateTime != null || model.timezone != null || canEditDateTime) {
                val dateTimeLabel = model.captureDateTime
                    ?: if (canEditDateTime) "Set date & time" else null
                val canEdit = canEditDateTime || canEditTimezone
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .then(
                            if (canEdit) {
                                Modifier.clickable {
                                    onEditDateTime(dateTimeLabel == null && canEditTimezone)
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(vertical = if (canEdit) 4.dp else 0.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        dateTimeLabel?.let { label ->
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    letterSpacing = 0.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        model.timezone?.let { tz ->
                            Text(
                                text = tz,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (canEditTimezone && dateTimeLabel != null) {
                                            Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { onEditDateTime(true) }
                                        } else {
                                            Modifier
                                        },
                                    ),
                            )
                        }
                    }
                    if (canEdit) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Edit date & time",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // User Caption
            if (model.caption != null || canEditCaption) {
                val captionShape = RoundedCornerShape(PhotosRadii.NestedCard)
                Surface(
                    shape = captionShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(captionShape)
                        .then(
                            if (canEditCaption) {
                                Modifier.clickable(onClick = onEditCaption)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Text(
                        text = model.caption ?: "Add a caption…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (model.caption != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }

            // People Section
            if (model.people.isNotEmpty()) {
                MediaPeopleSection(
                    people = model.people,
                    baseUrl = baseUrl,
                    isOnline = isOnline,
                    sourcePersonId = sourcePersonId,
                    onOpenPerson = onOpenPerson,
                )
            }

            // Albums Section
            if (model.albums.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MediaInfoSectionTitle("Albums")
                    model.albums.forEach { album ->
                        val isCurrentAlbum = album.id == sourceAlbumId
                        val openAlbum = { onOpenAlbum(album.id) }
                        MediaAlbumPreviewRow(
                            title = album.name,
                            subtitle = when {
                                album.mediaCount == 1 -> "1 item"
                                album.mediaCount > 1 -> "${album.mediaCount} items"
                                else -> "In album"
                            },
                            thumbnailId = album.thumbnailId,
                            baseUrl = baseUrl,
                            // The album the viewer was opened from stays inert; others still navigate.
                            onClick = if (isCurrentAlbum) null else openAlbum,
                            isCurrentAlbum = isCurrentAlbum,
                        )
                    }
                }
            }

            // Location Section
            val showLocationSection = !isBinMode && (
                (model.latitude != null && model.longitude != null) ||
                    model.placeLabel != null ||
                    canEditLocation ||
                    needsLocationPermission
                )
            if (showLocationSection) {
                MediaLocationSection(
                    latitude = model.latitude,
                    longitude = model.longitude,
                    placeLabel = model.placeLabel,
                    coordinates = model.coordinates,
                    canEditLocation = canEditLocation,
                    needsLocationPermission = needsLocationPermission,
                    isLocalLocationWritable = isLocalLocationWritable,
                    isOnline = isOnline,
                    isMiniMapActive = isMiniMapActive,
                    onEditLocation = onEditLocation,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onOpenMap = onOpenMap,
                )
            }

            // Details Section
            if (model.hasDetailsSection) {
                MediaDetailsSection(
                    model = model,
                    onOpenCamera = onOpenCamera,
                )
            }
        }
    }
}
