package dev.ruurd.photos.features.viewer

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.features.viewer.components.HeroImageOverlay
import dev.ruurd.photos.features.viewer.components.MediaViewerPager
import dev.ruurd.photos.features.viewer.components.ViewerChromeOverlay
import dev.ruurd.photos.features.viewer.components.ViewerHdrCoordinator
import dev.ruurd.photos.features.viewer.components.ViewerPreSyncScrollEffect
import dev.ruurd.photos.features.viewer.components.ViewerPrefetchEffect
import dev.ruurd.photos.features.viewer.components.ViewerSystemBarsEffect
import dev.ruurd.photos.features.viewer.components.rememberMediaViewerTransitionState
import dev.ruurd.photos.features.viewer.components.rememberViewerSystemBars
import dev.ruurd.photos.features.viewer.components.rememberViewerVideoChromeState
import dev.ruurd.photos.features.viewer.components.rememberViewerVideoController
import dev.ruurd.photos.features.viewer.components.viewerVerticalGestures
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Full-screen media pager with the tile↔fullscreen hero transition, drag-to-dismiss, floating
 * chrome, and the inline swipe-up Media Info panel anchored under each page so horizontal swipes
 * move the media item and its info sheet together.
 */
@Composable
fun MediaViewerScreen(
    viewModel: MediaViewerViewModel,
    okHttpClient: OkHttpClient,
    baseUrl: String,
    openSourceRect: Rect?,
    containerSize: IntSize,
    onHiddenTimelineMediaChanged: (String?) -> Unit,
    onPreSyncScroll: (mediaId: String) -> Unit,
    onDismissFinished: () -> Unit,
    modifier: Modifier = Modifier,
    openSourceCorners: TileCornerRadii = TileCornerRadii.Zero,
    isOnline: Boolean = true,
    onActiveMediaChanged: (String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val items = uiState.items
    val context = LocalContext.current
    val actionScope = rememberCoroutineScope()
    val systemBars = rememberViewerSystemBars()
    val hdrCoordinator = remember(systemBars) { ViewerHdrCoordinator(systemBars) }

    val currentItems by rememberUpdatedState(items)
    val currentActiveId by rememberUpdatedState(uiState.activeMediaId)
    val currentOnHiddenChanged by rememberUpdatedState(onHiddenTimelineMediaChanged)
    val currentOnActiveMediaChanged by rememberUpdatedState(onActiveMediaChanged)

    val pagerState = key(uiState.isProjectionLoading) {
        val targetInitialIndex = if (uiState.isProjectionLoading) {
            0
        } else {
            uiState.initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        }
        rememberPagerState(
            initialPage = targetInitialIndex,
            pageCount = { currentItems.size },
        )
    }

    val activeItem = items.firstOrNull { it.id == uiState.activeMediaId }
        ?: items.getOrNull(pagerState.currentPage)
    val activeDetails = activeItem?.let { item ->
        uiState.detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }
    }
    val activeLocalInfo = activeItem?.let { item -> uiState.localInfoById[item.id] }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(viewModel) {
        onDispose { viewModel.flushPendingRotation() }
    }

    var activePageZoomFraction by remember { mutableFloatStateOf(0f) }
    val isZoomed = activePageZoomFraction > 0.01f

    val videoController = rememberViewerVideoController(
        okHttpClient = okHttpClient,
        isOnline = isOnline,
        preferences = uiState.videoPreferences,
        isChromeVisible = uiState.isChromeVisible,
        onLocalVideoFailed = viewModel::onLocalVideoFailed,
        onCloudFallbackTo480p = viewModel::onCloudVideoFallbackTo480p,
        onCloudVideoError = viewModel::onCloudVideoError,
    )

    val transition = rememberMediaViewerTransitionState(
        pagerState = pagerState,
        openSourceRect = openSourceRect,
        openSourceCorners = openSourceCorners,
        containerSize = containerSize,
        items = items,
        activeMediaId = uiState.activeMediaId,
        isZoomed = isZoomed,
        onHiddenTimelineMediaChanged = onHiddenTimelineMediaChanged,
        onPreSyncScroll = onPreSyncScroll,
        onDismissFinished = onDismissFinished,
        onVerticalDragStart = videoController::pause,
        onClosingStart = viewModel::flushPendingRotation,
        systemBars = systemBars,
    )

    ViewerSystemBarsEffect(
        systemBars = systemBars,
        isChromeVisible = uiState.isChromeVisible,
        isClosing = transition.isClosing,
        isInfoVisible = transition.shouldShowInfoPanel,
        isInfoCoveringStatusBar = transition.isInfoCoveringStatusBar,
        onHiddenTimelineMediaChanged = onHiddenTimelineMediaChanged,
    )

    val isHdrCoordinatorActive = !transition.isOpeningHero && !transition.isClosing
    SideEffect {
        hdrCoordinator.isViewerActive = isHdrCoordinatorActive
        if (isHdrCoordinatorActive) {
            hdrCoordinator.syncWindowColorMode()
        }
    }

    var wasOnline by remember { mutableStateOf(isOnline) }
    LaunchedEffect(isOnline) {
        if (isOnline && !wasOnline) {
            viewModel.retryActiveItemIfNeeded()
        }
        wasOnline = isOnline
    }

    LaunchedEffect(uiState.activeMediaId) {
        currentOnActiveMediaChanged(uiState.activeMediaId)
    }
    LaunchedEffect(transition.hasValidOpenSource) { transition.playOpening() }
    LaunchedEffect(transition.isOpeningHero, transition.openingHeroImageReady, items) {
        if (transition.isOpeningHero && transition.openingHeroImageReady && items.isNotEmpty()) {
            currentOnHiddenChanged(uiState.activeMediaId)
        }
    }
    LaunchedEffect(transition.closingState) {
        if (transition.closingState != null) videoController.stopAndClear()
        transition.playClosing()
    }
    LaunchedEffect(isZoomed, transition.isOpeningHero) { transition.retryPendingInfoRequest() }
    LaunchedEffect(isZoomed) {
        if (isZoomed && transition.isInfoPanelActive) transition.requestCloseInfoPanel()
    }
    LaunchedEffect(uiState.isActiveItemMissing) {
        if (uiState.isActiveItemMissing && !transition.isClosing) {
            transition.resetInfoPanelImmediate()
            transition.startClosing(Offset.Zero, 1f, 1f)
        }
    }

    // Anchor HorizontalPager by mediaId across live Room updates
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

    // Synchronize page changes with ViewModel activeMediaId and stop video playback synchronously
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            activePageZoomFraction = 0f
            val latestItems = currentItems
            if (page in latestItems.indices) {
                val nextId = latestItems[page].id
                if (videoController.activeMediaId != null && videoController.activeMediaId != nextId) {
                    videoController.stopAndClear()
                }
                viewModel.onPageChanged(nextId)
            }
        }
    }

    // Reset per-item sheet scroll overflow once a horizontal swipe finishes settling on a new page
    LaunchedEffect(pagerState) {
        snapshotFlow {
            if (pagerState.isScrollInProgress || currentItems.isEmpty()) null else pagerState.settledPage
        }
            .filterNotNull()
            .collect { page ->
                currentItems.getOrNull(page)?.let { transition.onHorizontalPageSettled(it.id) }
            }
    }

    ViewerPreSyncScrollEffect(
        pagerState = pagerState,
        items = items,
        isClosing = { transition.isClosing },
        onPreSyncScroll = onPreSyncScroll,
    )
    ViewerPrefetchEffect(pagerState = pagerState, items = items, baseUrl = baseUrl)

    LaunchedEffect(pagerState) {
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
                viewModel.onSettledPage(mediaId)
            }
    }

    BackHandler {
        if (transition.isInfoPanelActive) {
            transition.requestCloseInfoPanel()
        } else if (!transition.isClosing) {
            transition.startClosing(Offset.Zero, 1f, transition.backdropAlpha)
        }
    }

    val chromeVisibilityAlpha by animateFloatAsState(
        targetValue = if (uiState.isChromeVisible) 1f else 0f,
        animationSpec = tween(durationMillis = CHROME_FADE_MS),
        label = "chrome_visibility_alpha",
    )
    val infoPanelAlpha by animateFloatAsState(
        targetValue = if (transition.shouldShowInfoPanel) 1f else 0f,
        animationSpec = tween(durationMillis = INFO_PANEL_FADE_MS),
        label = "info_panel_alpha",
    )

    val handlePageTap = {
        if (!transition.isOpeningHero && !transition.isClosing) {
            if (transition.isInfoPanelActive) {
                transition.requestCloseInfoPanel()
            } else {
                viewModel.toggleChrome()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged(transition::onSizeChanged)
            .viewerVerticalGestures(transition),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = transition.backdropAlpha)),
        )

        if (transition.closingState == null && items.isNotEmpty()) {
            MediaViewerPager(
                pagerState = pagerState,
                uiState = uiState,
                baseUrl = baseUrl,
                isOnline = isOnline,
                isZoomed = isZoomed,
                infoPanelAlpha = infoPanelAlpha,
                transition = transition,
                videoController = videoController,
                hdrCoordinator = hdrCoordinator,
                isUnmeteredWithoutDataSaver = viewModel::isUnmeteredWithoutDataSaver,
                onTapPage = handlePageTap,
                onRetryVideo = viewModel::retryVideoPlayback,
                onRequestFullRes = viewModel::requestFullRes,
                onZoomFractionChanged = { page, fraction ->
                    if (page == pagerState.currentPage) activePageZoomFraction = fraction
                },
            )
        }

        if (transition.isOpeningHero && openSourceRect != null) {
            val openingItem = items.firstOrNull { it.id == uiState.activeMediaId }
                ?: items.getOrNull(pagerState.currentPage)
            if (openingItem != null) {
                HeroImageOverlay(
                    item = openingItem,
                    baseUrl = baseUrl,
                    rect = transition.openingRect(openSourceRect, openingItem),
                    alpha = 1f,
                    cornerRadii = transition.openingCornerRadii(),
                    fullResFile = uiState.fullResFiles[openingItem.id],
                    forceCloudSource = openingItem.id in uiState.localOverwriteFailedIds,
                    onImageReady = transition::onHeroImageReady,
                )
            }
        }

        transition.closingState?.let { closing ->
            HeroImageOverlay(
                item = closing.item,
                baseUrl = baseUrl,
                rect = transition.closingRect(closing),
                alpha = transition.closingAlpha(closing),
                cornerRadii = transition.closingCornerRadii(closing),
                fullResFile = uiState.fullResFiles[closing.item.id],
                forceCloudSource = closing.item.id in uiState.localOverwriteFailedIds,
            )
        }

        val chromeAlpha = transition.chromeAlpha(chromeVisibilityAlpha)
        val backButtonAlpha = transition.backButtonAlpha(chromeVisibilityAlpha)
        if (chromeAlpha > 0.01f || backButtonAlpha > 0.01f) {
            val isMutating = activeItem != null && activeItem.id in uiState.mutatingIds
            val isRotateVisible = activeItem != null &&
                MediaMutationPolicy.isRotateVisible(activeItem, activeDetails, activeLocalInfo, isOnline)
            val isReprocessVisible = activeItem != null &&
                MediaMutationPolicy.isReprocessVisible(activeItem, activeDetails)
            val hasLocalOrExistingServer = activeItem != null &&
                (activeItem.localContentUri != null || activeDetails?.isMissing != true)
            val videoChromeState = rememberViewerVideoChromeState(
                activeItem = activeItem,
                activeDetails = activeDetails,
                activeLocalInfo = activeLocalInfo,
                videoPreferences = uiState.videoPreferences,
                unavailableOriginalIds = uiState.videoUnavailableOriginalIds,
                localVideoFallbackIds = uiState.localVideoFallbackIds,
                videoController = videoController,
                onToggleMute = viewModel::toggleVideoMute,
                onSelectQuality = viewModel::selectVideoQuality,
                onSelectSpeed = viewModel::setVideoPlaybackSpeed,
                onToggleLoop = viewModel::toggleVideoLoop,
            )

            ViewerChromeOverlay(
                alpha = chromeAlpha,
                backButtonAlpha = backButtonAlpha,
                isSharing = uiState.isSharing,
                isCopying = uiState.isCopying,
                currentItem = activeItem,
                currentDetails = activeDetails,
                currentLocalInfo = activeLocalInfo,
                isShareEnabled = hasLocalOrExistingServer,
                isCopyEnabled = hasLocalOrExistingServer,
                isRotateVisible = isRotateVisible,
                isRotateEnabled = isRotateVisible && !isMutating,
                isReprocessVisible = isReprocessVisible,
                isReprocessEnabled = activeItem != null && isReprocessVisible && !isMutating &&
                    MediaMutationPolicy.canReprocess(activeItem, activeDetails, isOnline),
                isLocalOverwriteFailed = activeItem != null &&
                    activeItem.id in uiState.localOverwriteFailedIds,
                isRetryingLocalOverwrite = isMutating,
                onRotate = viewModel::rotateActiveItem,
                onReprocess = viewModel::reprocessActiveItem,
                onRetryLocalOverwrite = {
                    activeItem?.let { viewModel.retryLocalOverwrite(it.id) }
                },
                videoChromeState = videoChromeState,
                onBack = {
                    if (transition.isInfoPanelActive) {
                        transition.requestCloseInfoPanel()
                    } else {
                        transition.startClosing(Offset.Zero, 1f, transition.backdropAlpha)
                    }
                },
                onAbout = transition::requestOpenInfoPanel,
                onCopy = {
                    actionScope.launch {
                        if (!viewModel.copyToClipboard()) {
                            Toast.makeText(context, "Can't copy this photo", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onShare = {
                    actionScope.launch {
                        val intent = viewModel.shareIntent()
                        if (intent == null) {
                            Toast.makeText(context, "Can't share this item", Toast.LENGTH_SHORT).show()
                        } else {
                            context.startActivity(Intent.createChooser(intent, "Share"))
                        }
                    }
                },
            )
        }
    }
}

private const val CHROME_FADE_MS = 180
private const val INFO_PANEL_FADE_MS = 90
private const val SETTLED_DETAILS_DELAY_MS = 130L
