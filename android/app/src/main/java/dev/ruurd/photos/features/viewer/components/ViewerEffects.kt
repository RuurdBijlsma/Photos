package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

@Composable
internal fun ViewerTransitionEffects(
    transition: MediaViewerTransitionState,
    items: ImmutableList<TimelineMediaProjection>,
    activeMediaId: String,
    isZoomed: Boolean,
    isActiveItemMissing: Boolean,
    videoController: ViewerVideoController,
    motionPhotoController: MotionPhotoController,
    onHiddenTimelineMediaChanged: (String?) -> Unit,
    onActiveMediaChanged: (String) -> Unit,
    isTopEntry: Boolean = true,
) {
    val currentOnHiddenChanged by rememberUpdatedState(onHiddenTimelineMediaChanged)
    val currentOnActiveMediaChanged by rememberUpdatedState(onActiveMediaChanged)

    LaunchedEffect(activeMediaId, videoController, motionPhotoController) {
        // Handles in-place list shifts (e.g. deleting a playing video at index N so a photo
        // shifts into index N without changing pagerState.currentPage).
        if (videoController.activeMediaId != null && videoController.activeMediaId != activeMediaId) {
            videoController.stopAndClear()
        }
        if (motionPhotoController.activeMediaId != null && motionPhotoController.activeMediaId != activeMediaId) {
            motionPhotoController.stop()
        }
        currentOnActiveMediaChanged(activeMediaId)
    }
    LaunchedEffect(transition.hasValidOpenSource) {
        transition.playOpening()
    }
    LaunchedEffect(transition.isOpeningHero, transition.openingHeroImageReady, items) {
        if (transition.isOpeningHero && transition.openingHeroImageReady && items.isNotEmpty()) {
            currentOnHiddenChanged(activeMediaId)
        }
    }
    LaunchedEffect(transition.closingState) {
        if (transition.closingState != null) {
            videoController.stopAndClear()
            motionPhotoController.stopAndRelease()
        }
        transition.playClosing()
    }
    LaunchedEffect(isZoomed, transition.isOpeningHero) {
        transition.retryPendingInfoRequest()
    }
    LaunchedEffect(isZoomed) {
        if (isZoomed && transition.isInfoPanelActive) transition.requestCloseInfoPanel()
    }
    LaunchedEffect(isTopEntry, isActiveItemMissing) {
        if (isTopEntry && isActiveItemMissing && !transition.isClosing) {
            transition.resetInfoPanelImmediate()
            transition.startClosing(Offset.Zero, 1f, 1f)
        }
    }
}

@Composable
internal fun ViewerPagerBindingEffects(
    pagerState: PagerState,
    items: ImmutableList<TimelineMediaProjection>,
    activeMediaId: String,
    isOnline: Boolean,
    videoController: ViewerVideoController,
    motionPhotoController: MotionPhotoController,
    transition: MediaViewerTransitionState,
    onPageChanged: (String) -> Unit,
    onSettledPage: (String) -> Unit,
    onPageZoomReset: () -> Unit,
    onReconnectRetry: () -> Unit,
    isTopEntry: Boolean = true,
) {
    val currentItems by rememberUpdatedState(items)
    val currentActiveId by rememberUpdatedState(activeMediaId)

    var wasOnline by remember { mutableStateOf(isOnline) }
    LaunchedEffect(isOnline, isTopEntry) {
        if (isTopEntry && isOnline && !wasOnline) {
            onReconnectRetry()
        }
        wasOnline = isOnline
    }

    // Anchor HorizontalPager by mediaId across live Room updates.
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (pagerState.isScrollInProgress) null else currentItems to currentActiveId
        }
            .filterNotNull()
            .collect { (latestItems, activeId) ->
                if (latestItems.isEmpty()) return@collect
                val targetIndex = latestItems.indexOfFirst { it.id == activeId }
                if (targetIndex >= 0 && pagerState.currentPage != targetIndex) {
                    pagerState.scrollToPage(targetIndex)
                }
            }
    }

    // Synchronize page changes with ViewModel activeMediaId and stop video playback synchronously.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            onPageZoomReset()
            val latestItems = currentItems
            if (page in latestItems.indices) {
                val nextId = latestItems[page].id
                if (videoController.activeMediaId != null && videoController.activeMediaId != nextId) {
                    videoController.stopAndClear()
                }
                if (motionPhotoController.activeMediaId != null) {
                    motionPhotoController.stop()
                }
                onPageChanged(nextId)
            }
        }
    }

    // A swipe across motion photos kills playback the moment it starts: the source resolver
    // re-resolves mid-scroll and the old item's clip must not keep decoding off-screen.
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress }.collect { inProgress ->
            if (inProgress) motionPhotoController.stop()
        }
    }

    // Reset per-item sheet scroll overflow once a horizontal swipe finishes settling on a new page.
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (pagerState.isScrollInProgress || currentItems.isEmpty()) null else pagerState.settledPage
        }
            .filterNotNull()
            .collect { page ->
                currentItems.getOrNull(page)?.let { transition.onHorizontalPageSettled(it.id) }
            }
    }

    LaunchedEffect(pagerState, isTopEntry) {
        if (!isTopEntry) return@LaunchedEffect
        snapshotFlow {
            if (currentItems.isEmpty()) {
                null
            } else {
                currentItems.getOrNull(pagerState.settledPage)?.let {
                    pagerState.settledPage to it.id
                }
            }
        }
            .filterNotNull()
            .collectLatest { (_, mediaId) ->
                delay(SETTLED_DETAILS_DELAY_MS)
                onSettledPage(mediaId)
            }
    }
}

private const val SETTLED_DETAILS_DELAY_MS = 130L
