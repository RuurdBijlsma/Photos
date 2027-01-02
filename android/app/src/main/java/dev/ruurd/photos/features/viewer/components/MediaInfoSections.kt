package dev.ruurd.photos.features.viewer.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Nightlight
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.DetailGroupCard
import dev.ruurd.photos.domain.model.MediaInfoFormat
import dev.ruurd.photos.domain.model.MediaInfoUiModel
import dev.ruurd.photos.domain.model.MediaPersonUi
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.features.people.PersonAvatar
import dev.ruurd.photos.ui.theme.photosColorScheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay

@Composable
internal fun MediaInfoSectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun MediaPeopleSection(
    people: List<MediaPersonUi>,
    baseUrl: String,
    isOnline: Boolean,
    sourcePersonId: String?,
    onOpenPerson: (personId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MediaInfoSectionTitle("People")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(
                items = people,
                key = { it.id },
                contentType = { "viewer_person" },
            ) { person ->
                val isCurrentPerson = person.id == sourcePersonId
                val openPerson = { onOpenPerson(person.id) }
                MediaPersonPreview(
                    person = person,
                    baseUrl = baseUrl,
                    isOnline = isOnline,
                    // The person the viewer was opened from stays inert; others still navigate.
                    isCurrentPerson = isCurrentPerson,
                    onClick = if (isCurrentPerson) null else openPerson,
                )
            }
        }
    }
}

@Composable
private fun MediaPersonPreview(
    person: MediaPersonUi,
    baseUrl: String,
    isOnline: Boolean,
    isCurrentPerson: Boolean,
    onClick: (() -> Unit)?,
) {
    val description = if (person.isUnnamed) {
        if (isCurrentPerson) "Unnamed person" else "Open Unnamed person"
    } else {
        if (isCurrentPerson) person.displayName else "Open ${person.displayName}"
    }
    Column(
        modifier = Modifier
            .width(88.dp)
            .clip(RoundedCornerShape(16.dp))
            .then(
                // The person the viewer was opened from reads as a status card, not a link.
                if (isCurrentPerson) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                } else {
                    Modifier
                },
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp, horizontal = 6.dp)
            .semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PersonAvatar(
            person = person.toAvatarPerson(),
            baseUrl = baseUrl,
            size = 64.dp,
            isOnline = isOnline,
            // The merged parent node carries the single TalkBack announcement.
            contentDescription = null,
        )
        if (!person.isUnnamed) {
            Text(
                text = person.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun MediaPersonUi.toAvatarPerson(): Person = Person(
    id = id,
    name = displayName.takeUnless { isUnnamed },
    photoCount = 0,
    faceThumbId = faceThumbId,
    faceClusterIds = persistentListOf(),
)

@Composable
internal fun MediaAlbumPreviewRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    thumbnailId: String? = null,
    baseUrl: String = "",
    onClick: (() -> Unit)? = null,
    isCurrentAlbum: Boolean = false,
) {
    val model = remember(thumbnailId, baseUrl) {
        thumbnailId?.let { id ->
            MediaImageRequests.previewModel(
                localContentUri = null,
                cloudId = id,
                isVideo = false,
                hasThumbnails = false,
                baseUrl = baseUrl,
                heightPx = ALBUM_ROW_THUMB_HEIGHT_PX,
                bypassPlatformThumbnail = false,
            )
        }
    }
    var coverFailed by remember(model) { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (isCurrentAlbum) 16.dp else 14.dp))
            .then(
                // The album the viewer was opened from reads as a status card, not a link.
                if (isCurrentAlbum) {
                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                } else {
                    Modifier
                },
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(
                if (isCurrentAlbum) {
                    Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)
                } else {
                    Modifier.padding(vertical = 4.dp)
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (model != null && !coverFailed) {
                AsyncImage(
                    model = model,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    onError = { coverFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val ALBUM_ROW_THUMB_HEIGHT_PX = 168

@Composable
internal fun MediaLocationSection(
    latitude: Double?,
    longitude: Double?,
    placeLabel: String?,
    coordinates: String?,
    canEditLocation: Boolean,
    needsLocationPermission: Boolean,
    isLocalLocationWritable: Boolean,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
    isMiniMapActive: Boolean = false,
    onEditLocation: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
) {
    val context = LocalContext.current
    val hasCoordinates = latitude != null && longitude != null
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier,
    ) {
        MediaInfoSectionTitle("Location")
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (hasCoordinates) {
                    MiniMapPreviewCard(
                        latitude = latitude,
                        longitude = longitude,
                        isOnline = isOnline,
                        isActive = isMiniMapActive,
                        onClick = onOpenMap?.let { openMap -> { openMap(latitude, longitude) } },
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            LocationIcon()
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = placeLabel ?: "Pinned location",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                coordinates?.let { coords ->
                                    Text(
                                        text = coords,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { openMaps(context, latitude, longitude) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Open in Maps")
                            }
                            if (canEditLocation) {
                                TextButton(
                                    onClick = onEditLocation,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Edit")
                                }
                            }
                        }
                    }
                } else if (canEditLocation) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LocationIcon()
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = "No location",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onEditLocation) {
                            Text("Add location")
                        }
                    }
                } else if (needsLocationPermission) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LocationIcon()
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = if (isLocalLocationWritable) {
                                "Allow location access to view or edit GPS metadata"
                            } else {
                                "Allow location access to view GPS metadata"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRequestLocationPermission) {
                            Text("Allow")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationIcon() {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.LocationOn,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun MiniMapPreviewCard(
    latitude: Double,
    longitude: Double,
    isOnline: Boolean,
    isActive: Boolean,
    onClick: (() -> Unit)?,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val isDark = isSystemInDarkTheme()
    val mapPinColor = photosColorScheme(darkTheme = false).primary
    val placeholderBg = photosColorScheme(darkTheme = isDark).surfaceContainerHighest
    val placeholderIconTint = photosColorScheme(darkTheme = isDark).onSurfaceVariant.copy(alpha = 0.5f)
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    val snapshotKey = remember(latitude, longitude, isDark, cardSize) {
        if (cardSize.width > 0 && cardSize.height > 0) {
            miniMapSnapshotKey(
                latitude = latitude,
                longitude = longitude,
                isDark = isDark,
                widthPx = cardSize.width,
                heightPx = cardSize.height,
            )
        } else {
            null
        }
    }
    var snapshotBitmap by remember(snapshotKey) {
        mutableStateOf(snapshotKey?.let(MiniMapSnapshotRenderer::getCached))
    }

    LaunchedEffect(snapshotKey, isActive, isOnline, latitude, longitude, isDark, density) {
        val key = snapshotKey ?: return@LaunchedEffect
        if (snapshotBitmap != null || !isActive || !isOnline) return@LaunchedEffect
        delay(MINI_MAP_DEBOUNCE_MS)
        val rendered = MiniMapSnapshotRenderer.render(
            context = context,
            key = key,
            latitude = latitude,
            longitude = longitude,
            isDark = isDark,
            density = density,
        )
        if (rendered != null) {
            snapshotBitmap = rendered
        }
    }

    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(MINI_MAP_HEIGHT_DP)
            .clip(shape)
            .background(placeholderBg)
            .onSizeChanged { size ->
                if (size.width > 0 && size.height > 0 && size != cardSize) {
                    cardSize = size
                }
            }
            .then(
                if (onClick != null) {
                    Modifier
                        .clickable(onClick = onClick)
                        .semantics { contentDescription = "Open on map" }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = snapshotBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Centered pin marker overlaid in Compose using light-scheme primary so it stays
            // saturated and high-contrast against its white border on both light and dark maps.
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .shadow(elevation = 4.dp, shape = CircleShape)
                    .border(width = 3.dp, color = Color.White, shape = CircleShape)
                    .background(mapPinColor, CircleShape),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.LocationOn,
                contentDescription = null,
                tint = placeholderIconTint,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

private val MINI_MAP_HEIGHT_DP = 168.dp
private const val MINI_MAP_DEBOUNCE_MS = 120L

@Composable
internal fun MediaDetailsSection(
    model: MediaInfoUiModel,
    modifier: Modifier = Modifier,
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        MediaInfoSectionTitle("Details")

        if (model.syncStatus != null) {
            SyncStatusCard(
                syncStatus = model.syncStatus,
                hasCloudId = model.hasCloudId,
                hasServerDetails = model.hasServerDetails,
                isOnline = model.isOnline,
                isDetailsLoading = model.isDetailsLoading,
                hasDetailsFailed = model.hasDetailsFailed,
            )
        }

        if (model.detailCardTypes.isNotEmpty()) {
            if (model.syncStatus != null) {
                Spacer(modifier = Modifier.height(2.dp))
            }
            model.detailCardTypes.forEachIndexed { index, cardType ->
                val shape = groupedCardShape(index, model.detailCardTypes.size)
                when (cardType) {
                    DetailGroupCard.CAMERA_HEADER -> {
                        val cameraTarget = model.cameraRouteTarget
                        val onCameraClick: (() -> Unit)? = if (
                            model.hasCloudId &&
                            model.isOnline &&
                            cameraTarget != null &&
                            onOpenCamera != null
                        ) {
                            { onOpenCamera(cameraTarget.first, cameraTarget.second) }
                        } else {
                            null
                        }
                        CameraHeaderCard(
                            shape = shape,
                            cameraName = model.cameraName,
                            lensName = model.lensName,
                            onClick = onCameraClick,
                        )
                    }

                    DetailGroupCard.EXIF_METRICS -> ExifMetricsCard(
                        shape = shape,
                        model = model,
                    )

                    DetailGroupCard.FILE_SPECS -> FileSpecsCard(
                        shape = shape,
                        fileName = model.fileName,
                        specSummary = model.specChips
                            .takeIf { it.isNotEmpty() }
                            ?.joinToString(" · "),
                        onCopyFilename = { name -> copyFilenameToClipboard(context, name) },
                    )
                }
            }
        }

        if (model.weather != null || model.windSummary != null) {
            Spacer(modifier = Modifier.height(2.dp))
            InfoSummaryRowCard(
                icon = if (model.isDaytime) {
                    Icons.Outlined.WbSunny
                } else {
                    Icons.Outlined.Nightlight
                },
                title = model.weather ?: model.windSummary.orEmpty(),
                subtitle = if (model.weather != null) model.windSummary else null,
            )
        }
    }
}

@Composable
private fun SyncStatusCard(
    syncStatus: SyncStatus,
    hasCloudId: Boolean,
    hasServerDetails: Boolean,
    isOnline: Boolean,
    isDetailsLoading: Boolean,
    hasDetailsFailed: Boolean,
) {
    val (icon, title, subtitle) = when (syncStatus) {
        SyncStatus.SYNCED -> Triple(
            Icons.Outlined.CloudDone,
            "Backed up",
            "Synced between this device and your Ruurd Photos server.",
        )

        SyncStatus.CLOUD_ONLY -> Triple(
            Icons.Outlined.CloudQueue,
            "Backed up · Cloud only",
            "Stored safely on your server. Original file is not on this device.",
        )

        SyncStatus.LOCAL_ONLY -> Triple(
            Icons.Outlined.CloudOff,
            "On device only",
            "Not backed up yet. Folder backup settings control automatic upload.",
        )
    }

    val effectiveSubtitle = if (hasCloudId && !hasServerDetails) {
        when {
            !isOnline -> "$subtitle Offline — showing cached local and database details."
            isDetailsLoading -> "$subtitle Loading full server details…"
            hasDetailsFailed -> "$subtitle Server details unavailable — showing cached details."
            else -> subtitle
        }
    } else {
        subtitle
    }

    InfoSummaryRowCard(
        icon = icon,
        title = title,
        subtitle = effectiveSubtitle,
    )
}

@Composable
private fun InfoSummaryRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = if (subtitle != null) Alignment.Top else Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .then(if (subtitle != null) Modifier.padding(top = 2.dp) else Modifier)
                    .size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                subtitle?.let { text ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** `geo:` first; devices without a maps app get the OpenStreetMap web page. */
private fun openMaps(context: Context, latitude: Double, longitude: Double) {
    val geo = Intent(Intent.ACTION_VIEW, MediaInfoFormat.geoUri(latitude, longitude).toUri())
    try {
        context.startActivity(geo)
    } catch (_: ActivityNotFoundException) {
        val web = Intent(
            Intent.ACTION_VIEW,
            MediaInfoFormat.webMapUrl(latitude, longitude).toUri(),
        )
        try {
            context.startActivity(web)
        } catch (_: ActivityNotFoundException) {
            // No browser or maps app; nothing sensible left to open.
        }
    }
}
