package dev.ruurd.photos.features.albums

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.VideoPlaybackPolicy
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.isActive

/**
 * Dedicated uniform square-tile drag-and-drop reorder grid for `AlbumSort.None`.
 * Separating this from [JustifiedMediaGrid] avoids dragging across variable-height rows and keeps
 * `SelectionChrome` suppressed while reordering.
 */
@Composable
fun AlbumReorderGrid(
    items: ImmutableList<TimelineMediaProjection>,
    excludedPendingCount: Int,
    baseUrl: String,
    contentPadding: PaddingValues,
    onMoveItem: (fromId: String, toId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridState = rememberLazyGridState()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnMove by rememberUpdatedState(onMoveItem)
    var draggedId by remember { mutableStateOf<String?>(null) }
    // Blocks swapping back with the just-displaced tile while animateItem() slides it out from
    // under the pointer, preventing swap ping-pong.
    var blockedSwapKey by remember { mutableStateOf<Any?>(null) }
    // Holder, not state: keeps the dragged tile's last measured offset while auto-scroll briefly
    // unmounts it, instead of snapping the translation back to Offset.Zero.
    val lastDraggedOffset = remember { arrayOf(Offset.Zero) }
    val draggedTileOffset by remember(gridState, draggedId) {
        derivedStateOf {
            val id = draggedId ?: return@derivedStateOf Offset.Zero
            gridState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key == id }
                ?.offset
                ?.toOffset()
                ?.also { lastDraggedOffset[0] = it }
                ?: lastDraggedOffset[0]
        }
    }

    var touchOffsetInTile by remember { mutableStateOf(Offset.Zero) }
    var pointerInGrid by remember { mutableStateOf(Offset.Zero) }
    var autoScrollStepPx by remember { mutableFloatStateOf(0f) }

    val edgeMarginPx = with(density) { 64.dp.toPx() }
    val scrollStepPx = with(density) { 10.dp.toPx() }

    fun trySwapAtPointer(pointer: Offset) {
        val id = draggedId ?: return
        val visible = gridState.layoutInfo.visibleItemsInfo
        if (visible.none { it.key == id }) return
        val blocked = blockedSwapKey
        if (blocked != null) {
            val blockedInfo = visible.firstOrNull { it.key == blocked }
            if (blockedInfo == null || !blockedInfo.bounds().contains(pointer)) {
                blockedSwapKey = null
            }
        }
        val hovered = visible.firstOrNull { info ->
            info.key != id &&
                info.key != blockedSwapKey &&
                info.bounds().contains(pointer)
        }
        // layoutInfo indices lag behind a move until the next measure, and pointer events arrive
        // several times per frame, so hand the ids to the owner and let it resolve the positions
        // against its current list.
        val hoveredId = hovered?.key as? String ?: return
        blockedSwapKey = hovered.key
        // The lazy grid pins the first visible item's key across list changes, so moving that
        // item (the top tile) down scrolls the grid a whole row, which slides a new tile under
        // a stationary finger and repeats until the drag is cancelled. Re-requesting the
        // current position applies it on the next measure and clears that key.
        val pinnedIndex = gridState.firstVisibleItemIndex
        val pinnedOffset = gridState.firstVisibleItemScrollOffset
        currentOnMove(id, hoveredId)
        gridState.requestScrollToItem(pinnedIndex, pinnedOffset)
        haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    LaunchedEffect(draggedId) {
        if (draggedId == null) return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val step = autoScrollStepPx
            if (step == 0f) continue
            gridState.scrollBy(step)
            trySwapAtPointer(pointerInGrid)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        if (excludedPendingCount > 0) {
            Surface(
                shape = RoundedCornerShape(PhotosRadii.NestedCard),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "$excludedPendingCount uploading ${
                            if (excludedPendingCount == 1) "item is" else "items are"
                        } omitted until backed up.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Text(
            text = "Long-press and drag tiles to reorder",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = gridState,
            userScrollEnabled = draggedId == null,
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = 4.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(gridState) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { startOffset ->
                            val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                info.bounds().contains(startOffset)
                            } ?: return@detectDragGesturesAfterLongPress
                            val key = hit.key as? String ?: return@detectDragGesturesAfterLongPress
                            draggedId = key
                            blockedSwapKey = null
                            touchOffsetInTile = startOffset - hit.offset.toOffset()
                            lastDraggedOffset[0] = hit.offset.toOffset()
                            pointerInGrid = startOffset
                            autoScrollStepPx = 0f
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDragEnd = {
                            draggedId = null
                            blockedSwapKey = null
                            autoScrollStepPx = 0f
                        },
                        onDragCancel = {
                            draggedId = null
                            blockedSwapKey = null
                            autoScrollStepPx = 0f
                        },
                        onDrag = { change, dragAmount ->
                            if (draggedId == null) return@detectDragGesturesAfterLongPress
                            change.consume()
                            pointerInGrid += dragAmount

                            val height = size.height.toFloat()
                            autoScrollStepPx = when {
                                pointerInGrid.y < edgeMarginPx -> -scrollStepPx
                                pointerInGrid.y > height - edgeMarginPx -> scrollStepPx
                                else -> 0f
                            }

                            trySwapAtPointer(pointerInGrid)
                        },
                    )
                },
        ) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                val isDragged = item.id == draggedId
                val dragTranslation = if (isDragged) {
                    pointerInGrid - touchOffsetInTile - draggedTileOffset
                } else {
                    Offset.Zero
                }

                ReorderGridTile(
                    item = item,
                    positionNumber = index + 1,
                    baseUrl = baseUrl,
                    isDragged = isDragged,
                    translation = dragTranslation,
                    modifier = if (isDragged) Modifier else Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun ReorderGridTile(
    item: TimelineMediaProjection,
    positionNumber: Int,
    baseUrl: String,
    isDragged: Boolean,
    translation: Offset,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val request = remember(item, baseUrl) {
        MediaImageRequests.previewRequest(
            context = context,
            localContentUri = item.localContentUri,
            cloudId = item.cloudId,
            isVideo = item.isVideo,
            hasThumbnails = item.hasThumbnails,
            baseUrl = baseUrl,
            heightPx = REORDER_THUMB_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }

    Box(
        modifier = modifier
            .zIndex(if (isDragged) 1f else 0f)
            .aspectRatio(1f)
            .graphicsLayer {
                translationX = translation.x
                translationY = translation.y
                val scale = if (isDragged) 1.06f else 1f
                scaleX = scale
                scaleY = scale
                shadowElevation = if (isDragged) 16f else 0f
            }
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (isDragged) {
                    Modifier.border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(12.dp),
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        Surface(
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.58f),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
        ) {
            Text(
                text = positionNumber.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFeatureSettings = "tnum",
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }

        if (item.isVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
                item.durationMs?.let { duration ->
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = VideoPlaybackPolicy.formatVideoTime(duration.toLong()),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
        }

        Icon(
            imageVector = Icons.Default.DragIndicator,
            contentDescription = "Drag handle",
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .size(18.dp),
        )
    }
}

private fun androidx.compose.foundation.lazy.grid.LazyGridItemInfo.bounds(): Rect = Rect(
    left = offset.x.toFloat(),
    top = offset.y.toFloat(),
    right = (offset.x + size.width).toFloat(),
    bottom = (offset.y + size.height).toFloat(),
)

private const val REORDER_THUMB_HEIGHT_PX = 360
