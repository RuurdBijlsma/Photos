package dev.ruurd.photos.features.folders

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.ruurd.photos.R
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.model.CreateAlbumOutcome
import dev.ruurd.photos.domain.model.DEFAULT_NEW_ALBUM_NAME
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.VisitedPlace
import dev.ruurd.photos.domain.model.secondaryLabel
import dev.ruurd.photos.features.albums.AlbumCoverImage
import dev.ruurd.photos.features.people.PersonCollectionCard
import dev.ruurd.photos.features.people.PersonCollectionSkeletonCard
import dev.ruurd.photos.ui.components.COLLECTION_GRID_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

private val CarouselCardWidth = 106.dp
private val CarouselCardHeight = 146.dp

/**
 * Collections tab: device folders, albums, people, and library links.
 */
@Composable
fun CollectionsTabContent(
    folders: ImmutableList<DeviceFolderSummary>,
    albums: ImmutableList<AlbumSummary>,
    isAutoBackupEnabled: Boolean,
    baseUrl: String,
    isOnline: Boolean,
    onFolderClick: (bucketId: String) -> Unit,
    onViewAllFoldersClick: () -> Unit,
    onAlbumClick: (albumId: String) -> Unit,
    onViewAllAlbumsClick: () -> Unit,
    onCreateAlbum: suspend (name: String, description: String?, isPublic: Boolean) -> Result<CreateAlbumOutcome>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    onAlbumCreated: (albumId: String) -> Unit = onAlbumClick,
    onCreateAlbumError: (String) -> Unit = {},
    onMapClick: () -> Unit = {},
    onCamerasClick: () -> Unit = {},
    onBinClick: () -> Unit = {},
    people: ImmutableList<Person> = persistentListOf(),
    peopleLoading: Boolean = false,
    peopleError: Boolean = false,
    onPersonClick: (personId: String) -> Unit = {},
    onViewAllPeopleClick: () -> Unit = {},
    onRefreshPeople: () -> Unit = {},
    visitedPlaces: ImmutableList<VisitedPlace>? = null,
    visitedPlacesLoading: Boolean = false,
    visitedPlacesError: Boolean = false,
    onPlaceClick: (locationKey: String) -> Unit = {},
    onRefreshVisitedPlaces: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var isCreatingAlbum by remember { mutableStateOf(false) }
    var showPeopleSkeleton by remember { mutableStateOf(false) }
    var showVisitedPlacesSkeleton by remember { mutableStateOf(false) }

    LaunchedEffect(peopleLoading, people.isEmpty()) {
        if (peopleLoading && people.isEmpty()) {
            delay(PEOPLE_SKELETON_DELAY_MS)
            showPeopleSkeleton = true
        } else {
            showPeopleSkeleton = false
        }
    }

    LaunchedEffect(visitedPlacesLoading, visitedPlaces.isNullOrEmpty()) {
        if (visitedPlacesLoading && visitedPlaces.isNullOrEmpty()) {
            delay(PLACES_SKELETON_DELAY_MS)
            showVisitedPlacesSkeleton = true
        } else {
            showVisitedPlacesSkeleton = false
        }
    }

    fun createInstantAlbum() {
        if (!isOnline || isCreatingAlbum) return
        isCreatingAlbum = true
        scope.launch {
            try {
                onCreateAlbum(DEFAULT_NEW_ALBUM_NAME, null, false).fold(
                    onSuccess = { outcome -> onAlbumCreated(outcome.albumId) },
                    onFailure = { error ->
                        onCreateAlbumError(
                            if (error is IOException) {
                                "Couldn't reach server. Try again."
                            } else {
                                "Couldn't create album."
                            },
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                isCreatingAlbum = false
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
    ) {
        item(key = "device_folders_header") {
            SectionHeader(
                title = "On this device",
                actionLabel = if (folders.isNotEmpty()) "View all" else null,
                onActionClick = onViewAllFoldersClick,
            )
        }
        item(key = "device_folders_row") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CarouselCardHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (folders.isEmpty()) {
                    PlaceholderSectionCard(
                        icon = Icons.Outlined.Folder,
                        text = "Device folders appear here after the next media scan.",
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(folders, key = { it.bucketId }) { folder ->
                            DeviceFolderCard(
                                folder = folder,
                                isBackupEnabled = isAutoBackupEnabled && folder.backupEnabled,
                                baseUrl = baseUrl,
                                onClick = { onFolderClick(folder.bucketId) },
                            )
                        }
                    }
                }
            }
        }
        item(key = "albums_section") {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Albums",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "View all",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onViewAllAlbumsClick)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                IconButton(
                    onClick = ::createInstantAlbum,
                    enabled = isOnline && !isCreatingAlbum,
                    modifier = Modifier.size(36.dp),
                ) {
                    if (isCreatingAlbum) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Create album",
                            tint = if (isOnline) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            },
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CarouselCardHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (albums.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                            .clickable(enabled = isOnline && !isCreatingAlbum) { createInstantAlbum() },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isCreatingAlbum) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.PhotoLibrary,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Create your first album",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (isOnline) {
                                        "Collect photos and videos in one place."
                                    } else {
                                        "Connect to create an album."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(albums, key = { it.id }) { album ->
                            AlbumCollectionCard(
                                album = album,
                                baseUrl = baseUrl,
                                onClick = { onAlbumClick(album.id) },
                            )
                        }
                    }
                }
            }
        }
        item(key = "people_section") {
            Spacer(modifier = Modifier.height(12.dp))
            SectionHeader(
                title = "People",
                actionLabel = if (people.isNotEmpty()) "View all" else null,
                onActionClick = onViewAllPeopleClick,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CarouselCardHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                when {
                    people.isNotEmpty() -> LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = people,
                            key = { it.id },
                            contentType = { "person_card" },
                        ) { person ->
                            PersonCollectionCard(
                                person = person,
                                baseUrl = baseUrl,
                                isOnline = isOnline,
                                onClick = { onPersonClick(person.id) },
                            )
                        }
                    }

                    showPeopleSkeleton -> LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(count = PEOPLE_SKELETON_COUNT, key = { "person_skeleton_$it" }) {
                            PersonCollectionSkeletonCard()
                        }
                    }

                    peopleLoading -> Spacer(modifier = Modifier.height(CarouselCardHeight))

                    peopleError -> PlaceholderSectionCard(
                        icon = Icons.Outlined.CloudOff,
                        text = if (isOnline) {
                            "Couldn't load people. Tap to retry."
                        } else {
                            "Connect to load people."
                        },
                        onClick = onRefreshPeople,
                    )

                    !isOnline -> PlaceholderSectionCard(
                        icon = Icons.Outlined.CloudOff,
                        text = "Connect to load people.",
                        onClick = onRefreshPeople,
                    )

                    else -> PlaceholderSectionCard(
                        icon = Icons.Outlined.Face,
                        text = "People will appear here after faces are detected and clustered on the server.",
                    )
                }
            }
        }
        item(key = "places_section") {
            Spacer(modifier = Modifier.height(12.dp))
            SectionHeader(title = "Places")
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CarouselCardHeight),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "view_map_card", contentType = "view_map_card") {
                    MapCollectionCard(onClick = onMapClick)
                }

                when {
                    !visitedPlaces.isNullOrEmpty() -> items(
                        items = visitedPlaces,
                        key = { it.id },
                        contentType = { "visited_place_card" },
                    ) { place ->
                        VisitedPlaceCollectionCard(
                            place = place,
                            baseUrl = baseUrl,
                            onClick = { onPlaceClick(place.id) },
                        )
                    }

                    showVisitedPlacesSkeleton -> items(
                        count = PLACES_SKELETON_COUNT,
                        key = { "place_skeleton_$it" },
                    ) {
                        VisitedPlaceCollectionSkeletonCard()
                    }

                    visitedPlacesLoading ||
                        (visitedPlaces == null && isOnline && !visitedPlacesError) -> Unit

                    visitedPlacesError -> item(key = "places_error") {
                        CompactPlacePlaceholderCard(
                            icon = Icons.Outlined.CloudOff,
                            text = if (isOnline) {
                                "Couldn't load places.\nTap to retry."
                            } else {
                                "Connect to load places."
                            },
                            onClick = onRefreshVisitedPlaces,
                        )
                    }

                    !isOnline -> item(key = "places_offline") {
                        CompactPlacePlaceholderCard(
                            icon = Icons.Outlined.CloudOff,
                            text = "Connect to load places.",
                            onClick = onRefreshVisitedPlaces,
                        )
                    }

                    else -> item(key = "places_empty") {
                        CompactPlacePlaceholderCard(
                            icon = Icons.Outlined.Place,
                            text = "Visited places appear here after processing.",
                        )
                    }
                }
            }
        }
        item(key = "other_collections_section") {
            Spacer(modifier = Modifier.height(12.dp))
            SectionHeader(title = "Other collections")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OtherCollectionTile(
                    icon = Icons.Outlined.CameraAlt,
                    title = "Cameras",
                    onClick = onCamerasClick,
                    modifier = Modifier.weight(1f),
                )
                OtherCollectionTile(
                    icon = Icons.Outlined.DeleteOutline,
                    title = "Bin",
                    onClick = onBinClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun MapCollectionCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    Box(
        modifier = modifier
            .width(MapCardWidth)
            .height(CarouselCardHeight)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        Image(
            painter = painterResource(id = R.drawable.map_preview),
            contentDescription = "View map",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(68.dp)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.5f to Color.Black.copy(alpha = 0.35f),
                        1.0f to Color.Black.copy(alpha = 0.72f),
                    ),
                ),
        )
        Text(
            text = "View map",
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
            ),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 12.dp, vertical = 14.dp),
        )
    }
}

@Composable
private fun CompactPlacePlaceholderCard(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .width(168.dp)
            .height(CarouselCardHeight)
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OtherCollectionTile(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AlbumCollectionCard(
    album: AlbumSummary,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    val shared = album.userRole != null && album.userRole != AlbumRole.Owner

    Box(
        modifier = modifier
            .width(CarouselCardWidth)
            .height(CarouselCardHeight)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        AlbumCoverImage(
            album = album,
            baseUrl = baseUrl,
            heightPx = ALBUM_COLLECTION_THUMB_HEIGHT_PX,
            placeholderIconSize = 28.dp,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(68.dp)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.4f to Color.Black.copy(alpha = 0.38f),
                        1.0f to Color.Black.copy(alpha = 0.80f),
                    ),
                ),
        )
        Text(
            text = album.name,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                lineHeight = 16.sp,
            ),
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
        )
        if (album.isPublic || shared) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp),
            ) {
                Icon(
                    imageVector = if (album.isPublic) Icons.Outlined.Public else Icons.Outlined.Group,
                    contentDescription = if (album.isPublic) "Public album" else "Shared album",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(5.dp)
                        .size(14.dp),
                )
            }
        }
    }
}

private const val ALBUM_COLLECTION_THUMB_HEIGHT_PX = 360

@Composable
private fun VisitedPlaceCollectionCard(
    place: VisitedPlace,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    // VisitedLocation does not carry hasThumbnails; try the static AVIF first and fall back to
    // the on-demand endpoint on error (matching web's ThumbnailImg.vue).
    var useOnDemandThumb by remember(place.thumbnailId, baseUrl) { mutableStateOf(false) }
    var hasLoadError by remember(place.thumbnailId, baseUrl) { mutableStateOf(false) }
    val request = remember(context, place.thumbnailId, baseUrl, useOnDemandThumb) {
        place.thumbnailId?.let { thumbnailId ->
            MediaImageRequests.previewRequest(
                context = context,
                localContentUri = null,
                cloudId = thumbnailId,
                isVideo = false,
                hasThumbnails = !useOnDemandThumb,
                baseUrl = baseUrl,
                heightPx = PLACE_AVATAR_THUMB_HEIGHT_PX,
                bypassPlatformThumbnail = false,
            )
        }
    }
    val secondary = place.secondaryLabel()

    val thumbShape = RoundedCornerShape(12.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .width(CarouselCardWidth)
            .height(CarouselCardHeight)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PLACE_THUMB_HEIGHT)
                    .clip(thumbShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (request != null && !hasLoadError) {
                    AsyncImage(
                        model = request,
                        contentDescription = place.name,
                        contentScale = ContentScale.Crop,
                        onError = {
                            if (!useOnDemandThumb) {
                                useOnDemandThumb = true
                            } else {
                                hasLoadError = true
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Place,
                        contentDescription = place.name,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = place.name,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (secondary.isNotBlank()) {
                    Text(
                        text = secondary,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun VisitedPlaceCollectionSkeletonCard(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    val thumbShape = RoundedCornerShape(12.dp)
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHighest

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .width(CarouselCardWidth)
            .height(CarouselCardHeight),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PLACE_THUMB_HEIGHT)
                    .clip(thumbShape)
                    .background(placeholderColor),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(12.dp)
                        .clip(CircleShape)
                        .background(placeholderColor),
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onActionClick != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onActionClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PlaceholderSectionCard(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeviceFolderCard(
    folder: DeviceFolderSummary,
    isBackupEnabled: Boolean,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val model = remember(
        folder.coverLocalContentUri,
        folder.coverCloudId,
        folder.coverIsVideo,
        folder.coverHasThumbnails,
        baseUrl,
    ) {
        MediaImageRequests.previewModel(
            localContentUri = folder.coverLocalContentUri,
            cloudId = folder.coverCloudId,
            isVideo = folder.coverIsVideo == true,
            hasThumbnails = folder.coverHasThumbnails == true,
            baseUrl = baseUrl,
            heightPx = FOLDER_CARD_THUMB_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }
    val cardShape = RoundedCornerShape(PhotosRadii.NestedCard)

    Box(
        modifier = modifier
            .width(CarouselCardWidth)
            .height(CarouselCardHeight)
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = folder.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = folder.displayName,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(28.dp),
            )
        }

        if (!isBackupEnabled) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(42.dp)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.36f),
                            1.0f to Color.Transparent,
                        ),
                    ),
            )
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = "Backup is off",
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(18.dp),
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(68.dp)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.4f to Color.Black.copy(alpha = 0.38f),
                        1.0f to Color.Black.copy(alpha = 0.80f),
                    ),
                ),
        )

        Text(
            text = folder.displayName,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                lineHeight = 16.sp,
            ),
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
        )
    }
}

private val MapCardWidth = 186.dp
private const val FOLDER_CARD_THUMB_HEIGHT_PX = COLLECTION_GRID_THUMB_HEIGHT_PX
private const val PEOPLE_SKELETON_DELAY_MS = 150L
private const val PEOPLE_SKELETON_COUNT = 4
private val PLACE_THUMB_HEIGHT = 82.dp
private const val PLACE_AVATAR_THUMB_HEIGHT_PX = 240
private const val PLACES_SKELETON_DELAY_MS = 150L
private const val PLACES_SKELETON_COUNT = 4
