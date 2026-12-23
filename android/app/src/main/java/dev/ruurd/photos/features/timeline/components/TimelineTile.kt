package dev.ruurd.photos.features.timeline.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import dev.ruurd.photos.R
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.image.LocalMemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.LocalTimelineTileBoundsRegistry
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.TimelineGridItemUiModel
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One justified-grid photo: the thumbnail request, the bounds/cache-key registry writes the viewer
 * needs, and the video/not-backed-up overlays. Size comes from the precomputed layout.
 */
@Composable
internal fun TimelineTile(
    item: TimelineGridItemUiModel,
    heightDp: Float,
    thumbnailTargetHeightPx: Int,
    baseUrl: String,
    isGatingLoads: Boolean,
    isHidden: Boolean,
    cornerRadii: TileCornerRadii,
    onClick: (sourceRect: Rect?) -> Unit,
    imageRevision: Int = 0,
    uploadState: UploadTileState? = null,
    isOnline: Boolean = true,
    isSelected: State<Boolean> = remember { mutableStateOf(false) },
    isSelectionMode: Boolean = false,
) {
    val context = LocalContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val density = LocalDensity.current.density
    val boundsRegistry = LocalTimelineTileBoundsRegistry.current
    val memoryCacheKeyRegistry = LocalMemoryCacheKeyRegistry.current
    val widthPx = (item.widthDp * density).roundToInt().coerceAtLeast(1)
    val heightPx = (heightDp * density).roundToInt().coerceAtLeast(1)
    // Square grids spread 0..cols-1 leftover pixels onto trailing tiles; normalize to heightPx
    // so shifting columns doesn't miss MemoryCache or re-query MediaStore thumbnails.
    val cacheWidthPx = if (abs(widthPx - heightPx) <= 2) heightPx else widthPx
    val selected = isSelected.value

    // Plain holders, not state: updating these must not recompose the tile during scroll.
    val loadState = remember(item, thumbnailTargetHeightPx, baseUrl, widthPx, heightPx, imageRevision) {
        TileLoadState()
    }
    val coordsHolder = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val registeredCornersHolder = remember(item.id, boundsRegistry) {
        arrayOfNulls<TileCornerRadii>(1)
    }

    SideEffect {
        val coords = coordsHolder[0]
        if (coords != null && coords.isAttached && registeredCornersHolder[0] != cornerRadii) {
            registeredCornersHolder[0] = cornerRadii
            boundsRegistry.register(item.id, coords, cornerRadii)
        }
    }

    DisposableEffect(item.id, boundsRegistry) {
        onDispose {
            boundsRegistry.unregister(item.id, coordsHolder[0])
            coordsHolder[0] = null
            registeredCornersHolder[0] = null
        }
    }

    var gateLoads by remember(item, thumbnailTargetHeightPx, baseUrl, widthPx, heightPx, imageRevision) {
        mutableStateOf(isGatingLoads)
    }
    if (gateLoads) {
        LaunchedEffect(isGatingLoads) {
            if (!isGatingLoads && !loadState.succeeded) {
                gateLoads = false
            }
        }
    }

    val request = remember(
        item,
        thumbnailTargetHeightPx,
        baseUrl,
        cacheWidthPx,
        heightPx,
        gateLoads,
        imageRevision,
    ) {
        val model = MediaImageRequests.previewModel(
            localContentUri = item.localContentUri,
            cloudId = item.cloudId,
            isVideo = item.isVideo,
            hasThumbnails = item.hasThumbnails,
            baseUrl = baseUrl,
            heightPx = thumbnailTargetHeightPx,
            bypassPlatformThumbnail = false,
        )
        ImageRequest.Builder(context)
            .data(model)
            .size(cacheWidthPx, heightPx)
            .placeholderMemoryCacheKey(memoryCacheKeyRegistry.get(item.id))
            .apply {
                if (gateLoads) {
                    // Fast scrubbing/pinching: reuse memory/disk caches without flooding MediaStore
                    // IPC or network.
                    memoryCachePolicy(CachePolicy.ENABLED)
                    diskCachePolicy(CachePolicy.READ_ONLY)
                    networkCachePolicy(CachePolicy.DISABLED)
                }
            }
            .build()
    }

    Box(
        modifier = Modifier
            .width(item.widthDp.dp)
            .height(heightDp.dp)
            // Only section edges carry radii; inner tiles keep the zero-overhead path.
            .then(
                if (cornerRadii.isZero) {
                    Modifier
                } else {
                    Modifier.clip(
                        RoundedCornerShape(
                            topStart = cornerRadii.topStartDp.dp,
                            topEnd = cornerRadii.topEndDp.dp,
                            bottomEnd = cornerRadii.bottomEndDp.dp,
                            bottomStart = cornerRadii.bottomStartDp.dp,
                        ),
                    )
                },
            )
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            )
            .onPlaced { coords ->
                coordsHolder[0] = coords
                registeredCornersHolder[0] = cornerRadii
                boundsRegistry.register(item.id, coords, cornerRadii)
            }
            .clickable {
                val rect = coordsHolder[0]?.takeIf { it.isAttached }?.boundsInRoot()
                onClick(rect)
            },
    ) {
        if (gateLoads && !loadState.succeeded) {
            // A READ_ONLY disk miss at the newly stepped thumbnail size would otherwise leave the
            // remounted AsyncImage blank until its request resolves.
            val fallbackPainter = remember(gateLoads, item.id) {
                memoryCacheKeyRegistry.peekPainter(imageLoader, context, item.id)
            }
            if (fallbackPainter != null) {
                Image(
                    painter = fallbackPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = if (selected) SELECTED_SCALE else 1f
                    scaleX = scale
                    scaleY = scale
                }
                .clip(
                    if (selected) RoundedCornerShape(PhotosRadii.NestedCard) else RectangleShape,
                ),
        ) {
            // Coil 3's default model equality ignores CachePolicy changes, and local mutations keep
            // the same URI, so re-mount on scrub stop or image revision bumps.
            key(gateLoads, imageRevision) {
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = { result ->
                        loadState.succeeded = true
                        result.result.memoryCacheKey?.let { key ->
                            memoryCacheKeyRegistry.put(item.id, key)
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (isHidden) 0f else 1f },
                )
            }

            if (item.isVideo && !isHidden) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.durationLabel != null) {
                        Text(
                            text = item.durationLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = (14f * BADGE_SCALE).sp,
                                lineHeight = (18f * BADGE_SCALE).sp,
                            ),
                            color = Color.White,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size((19f * BADGE_SCALE).dp)
                            .border(1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size((15f * BADGE_SCALE).dp),
                        )
                    }
                }
            }

            if (item.isMotionPhoto && !item.isVideo && !isHidden) {
                MotionPhotoBadge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }

            if (!isHidden && item.syncStatus == SyncStatus.LOCAL_ONLY) {
                UploadStateBadge(
                    uploadState = uploadState,
                    isOnline = isOnline,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                )
            }
        }

        if (isSelectionMode && !isHidden) {
            SelectionBadge(
                selected = selected,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(SELECTION_BADGE_INSET_DP.dp),
            )
        }
    }
}

/** Top-right motion-photo marker: a plain white play-in-ring glyph, sized to match the status badges. */
@Composable
private fun MotionPhotoBadge(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(R.drawable.ic_motion_photo_play),
        contentDescription = "Motion photo",
        tint = Color.White,
        modifier = modifier.size((23f * BADGE_SCALE).dp),
    )
}

/** Empty outline while unselected, filled checkmark once picked (Style & Layout §6.4). */
@Composable
private fun SelectionBadge(
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size((SELECTION_BADGE_DP * BADGE_SCALE).dp)
            .clip(CircleShape)
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    Color.Black.copy(alpha = 0.28f)
                },
            )
            .then(
                if (selected) {
                    Modifier
                } else {
                    Modifier.border(1.5.dp, Color.White, CircleShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size((14f * BADGE_SCALE).dp),
            )
        }
    }
}

/**
 * Bottom-right backup state of a `LOCAL_ONLY` tile: a progress ring while the item waits in or
 * runs through `upload_queue`, a warning when the last attempt failed, otherwise the plain
 * "not backed up" cloud. Kept local so the badge never costs a layout pass.
 */
@Composable
private fun UploadStateBadge(
    uploadState: UploadTileState?,
    isOnline: Boolean,
    modifier: Modifier = Modifier,
) {
    val isOfflinePending = !isOnline && when (uploadState?.status) {
        UploadStatus.QUEUED, UploadStatus.HASHING, UploadStatus.UPLOADING -> true
        else -> false
    }
    Box(
        modifier = modifier.size((18f * BADGE_SCALE).dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isOfflinePending) {
            Icon(
                imageVector = Icons.Default.CloudOff,
                contentDescription = "Offline, upload pending",
                tint = Color.White,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            when (uploadState?.status) {
                UploadStatus.QUEUED, UploadStatus.HASHING -> CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.fillMaxSize(),
                )

                UploadStatus.UPLOADING -> CircularProgressIndicator(
                    progress = { uploadState.progress ?: 0f },
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.fillMaxSize(),
                )

                UploadStatus.UPLOADED_PENDING_SYNC -> Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = "Backed up, waiting for sync",
                    tint = Color.White,
                    modifier = Modifier.fillMaxSize(),
                )

                UploadStatus.FAILED -> Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = "Backup failed",
                    tint = Color.White,
                    modifier = Modifier.fillMaxSize(),
                )

                null -> Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = "Not backed up",
                    tint = Color.White,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** Mutable-without-recomposition flag for "this tile already rendered its image". */
private class TileLoadState {
    var succeeded = false
}

private const val SELECTED_SCALE = 0.92f

/** Single knob for all overlay badge sizes; hairline borders and insets stay unscaled. */
private const val BADGE_SCALE = 0.9f
private const val SELECTION_BADGE_DP = 22f
private const val SELECTION_BADGE_INSET_DP = 6f
