package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.VideoPlaybackPolicy
import dev.ruurd.photos.features.viewer.MediaViewerUiState
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun MediaViewerPager(
    pagerState: PagerState,
    uiState: MediaViewerUiState,
    baseUrl: String,
    isOnline: Boolean,
    isZoomed: Boolean,
    infoPanelAlpha: Float,
    transition: MediaViewerTransitionState,
    videoController: ViewerVideoController,
    motionPhotoController: MotionPhotoController,
    hdrCoordinator: ViewerHdrCoordinator,
    isUnmeteredWithoutDataSaver: () -> Boolean,
    onTapPage: () -> Unit,
    onRetryVideo: (String) -> Unit,
    onRequestFullRes: (TimelineMediaProjection) -> Unit,
    onZoomFractionChanged: (page: Int, fraction: Float) -> Unit,
    modifier: Modifier = Modifier,
    isTopEntry: Boolean = true,
    onEditDateTime: (mediaId: String, focusTimezone: Boolean) -> Unit = { _, _ -> },
    onEditCaption: (mediaId: String) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onOpenPerson: (personId: String) -> Unit = {},
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
    hasLocationPermission: Boolean = true,
    onEditLocation: (mediaId: String) -> Unit = {},
    onRequestLocationPermission: () -> Unit = {},
) {
    val items = uiState.items
    val isPagerScrollEnabled = !isZoomed && !transition.isDragging &&
        !transition.isDraggingInfo && !transition.isOpeningHero && !transition.isPredictiveBacking

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = transition.dragOffset.x
                translationY = transition.dragOffset.y
                scaleX = transition.viewerScale
                scaleY = transition.viewerScale
                alpha = transition.pagerAlpha
            },
    ) {
        HorizontalPager(
            state = pagerState,
            key = { page -> if (page in items.indices) items[page].id else page },
            beyondViewportPageCount = 1,
            userScrollEnabled = isPagerScrollEnabled,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items.getOrNull(page)
            if (item != null) {
                key(item.id) {
                    val isCurrentPage = pagerState.currentPage == page
                    val isSettledPage = pagerState.settledPage == page
                    val isOffscreen by remember(pagerState, page) {
                        derivedStateOf {
                            (!pagerState.isScrollInProgress && pagerState.settledPage != page) ||
                                abs(
                                    (page - pagerState.currentPage) -
                                        pagerState.currentPageOffsetFraction,
                                ) >= 1f
                        }
                    }

                    MediaViewerPageContent(
                        item = item,
                        page = page,
                        uiState = uiState,
                        baseUrl = baseUrl,
                        isOnline = isOnline,
                        isTopEntry = isTopEntry,
                        isCurrentPage = isCurrentPage,
                        isSettledPage = isSettledPage,
                        isOffscreen = isOffscreen,
                        infoPanelAlpha = infoPanelAlpha,
                        isZoomed = isZoomed,
                        transition = transition,
                        videoController = videoController,
                        motionPhotoController = motionPhotoController,
                        hdrCoordinator = hdrCoordinator,
                        isUnmeteredWithoutDataSaver = isUnmeteredWithoutDataSaver,
                        onTapPage = onTapPage,
                        onRetryVideo = onRetryVideo,
                        onRequestFullRes = onRequestFullRes,
                        onZoomFractionChanged = onZoomFractionChanged,
                        onEditDateTime = onEditDateTime,
                        onEditCaption = onEditCaption,
                        onOpenAlbum = onOpenAlbum,
                        onOpenPerson = onOpenPerson,
                        onOpenCamera = onOpenCamera,
                        onOpenMap = onOpenMap,
                        hasLocationPermission = hasLocationPermission,
                        onEditLocation = onEditLocation,
                        onRequestLocationPermission = onRequestLocationPermission,
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaViewerPageContent(
    item: TimelineMediaProjection,
    page: Int,
    uiState: MediaViewerUiState,
    baseUrl: String,
    isOnline: Boolean,
    isTopEntry: Boolean,
    isCurrentPage: Boolean,
    isSettledPage: Boolean,
    isOffscreen: Boolean,
    infoPanelAlpha: Float,
    isZoomed: Boolean,
    transition: MediaViewerTransitionState,
    videoController: ViewerVideoController,
    motionPhotoController: MotionPhotoController,
    hdrCoordinator: ViewerHdrCoordinator,
    isUnmeteredWithoutDataSaver: () -> Boolean,
    onTapPage: () -> Unit,
    onRetryVideo: (String) -> Unit,
    onRequestFullRes: (TimelineMediaProjection) -> Unit,
    onZoomFractionChanged: (page: Int, fraction: Float) -> Unit,
    onEditDateTime: (mediaId: String, focusTimezone: Boolean) -> Unit,
    onEditCaption: (mediaId: String) -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenPerson: (personId: String) -> Unit,
    onOpenCamera: ((make: String, model: String) -> Unit)?,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)?,
    hasLocationPermission: Boolean,
    onEditLocation: (mediaId: String) -> Unit,
    onRequestLocationPermission: () -> Unit,
) {
    val itemDetails = uiState.detailsById[item.id]?.takeIf { it.cloudId == item.cloudId }
    val itemLocalInfo = uiState.localInfoById[item.id]
    val pendingRotationDegrees = uiState.pendingRotationById[item.id] ?: 0
    val itemRevision = uiState.imageRevisionById[item.id] ?: 0
    val isLocalOverwriteFailed = item.id in uiState.localOverwriteFailedIds
    val isMutating = item.id in uiState.mutatingIds || pendingRotationDegrees != 0
    val isTransferring = item.id in uiState.activeTransferIds
    val isOwned = uiState.isOwned(item.id)
    val canEditDateTime = !uiState.isBinMode && !isMutating &&
        MediaMutationPolicy.canEditDateTime(
            item,
            itemDetails,
            itemLocalInfo,
            isOnline,
            isTransferring = isTransferring,
            isOwned = isOwned,
        )
    val canEditTimezone = !uiState.isBinMode && !isMutating &&
        MediaMutationPolicy.canEditTimezone(
            item,
            itemDetails,
            itemLocalInfo,
            isOnline,
            isTransferring = isTransferring,
            isOwned = isOwned,
        )
    val canEditCaption = !uiState.isBinMode &&
        MediaMutationPolicy.canEditCaption(
            item = item,
            details = itemDetails,
            isOnline = isOnline,
            isOwned = isOwned,
        )
    val canEditLocation = !uiState.isBinMode && !isMutating &&
        MediaMutationPolicy.canEditLocation(
            item = item,
            details = itemDetails,
            localInfo = itemLocalInfo,
            isOnline = isOnline,
            hasLocationPermission = hasLocationPermission,
            isTransferring = isTransferring,
            isOwned = isOwned,
        )
    val needsLocationPermission = !uiState.isBinMode &&
        MediaMutationPolicy.needsLocationPermission(item, hasLocationPermission)
    val isLocalLocationWritable = MediaMutationPolicy.isLocalLocationWritable(item, itemLocalInfo)

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = -transition.pagePhotoTravelPx(item)
                    if (pendingRotationDegrees != 0) {
                        rotationZ = pendingRotationDegrees.toFloat()
                        val scale = MediaMutationPolicy.optimisticRotationScale(
                            containerWidth = size.width,
                            containerHeight = size.height,
                            ratio = item.ratio,
                            degrees = pendingRotationDegrees,
                        )
                        scaleX = scale
                        scaleY = scale
                    }
                },
        ) {
            if (item.isVideo) {
                VideoPageSlot(
                    item = item,
                    uiState = uiState,
                    itemDetails = itemDetails,
                    baseUrl = baseUrl,
                    isOnline = isOnline,
                    isTopEntry = isTopEntry,
                    isCurrentPage = isCurrentPage,
                    isSettledPage = isSettledPage,
                    transition = transition,
                    videoController = videoController,
                    isUnmeteredWithoutDataSaver = isUnmeteredWithoutDataSaver,
                    onTapPage = onTapPage,
                    onRetryVideo = onRetryVideo,
                )
            } else {
                key(itemRevision) {
                    ZoomablePhotoPage(
                        item = item,
                        baseUrl = baseUrl,
                        isActivePage = isCurrentPage,
                        isSettledPage = isSettledPage,
                        isOffscreen = isOffscreen,
                        isOpeningTransition = transition.isOpeningHero,
                        onTap = onTapPage,
                        imageRevision = itemRevision,
                        fullResFile = uiState.fullResFiles[item.id],
                        forceCloudSource = isLocalOverwriteFailed,
                        isInfoPanelRequested = isCurrentPage && transition.isInfoPanelRequested,
                        isTopEntry = isTopEntry,
                        onFullResRequested = { onRequestFullRes(item) },
                        onZoomFractionChanged = { fraction -> onZoomFractionChanged(page, fraction) },
                        onHdrStateChanged = { hasPreviewGainmap, hasSubSamplingLayer ->
                            hdrCoordinator.updatePage(
                                mediaId = item.id,
                                isVisible = !isOffscreen,
                                previewHasGainmap = hasPreviewGainmap,
                                hasSubSamplingLayer = hasSubSamplingLayer,
                            )
                        },
                        onSyncWindowColorMode = hdrCoordinator::syncWindowColorMode,
                        onPageDisposed = { hdrCoordinator.removePage(item.id) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (isCurrentPage && isSettledPage) {
                    MotionPhotoOverlay(
                        item = item,
                        controller = motionPhotoController,
                        isFailed = item.id in uiState.failedMotionIds,
                        isZoomed = isZoomed,
                        transition = transition,
                        isTopEntry = isTopEntry,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        if (transition.shouldShowInfoPanel || infoPanelAlpha > 0.005f) {
            InlineMediaInfoPanelLayout(
                item = item,
                details = itemDetails,
                localInfo = itemLocalInfo,
                isOnline = isOnline,
                isDetailsLoading = item.id in uiState.loadingDetailsIds,
                hasDetailsFailed = item.id in uiState.failedDetailsIds,
                canEditDateTime = canEditDateTime,
                canEditTimezone = canEditTimezone,
                onEditDateTime = { focusTimezone -> onEditDateTime(item.id, focusTimezone) },
                canEditCaption = canEditCaption,
                onEditCaption = { onEditCaption(item.id) },
                canEditLocation = canEditLocation,
                needsLocationPermission = needsLocationPermission,
                isLocalLocationWritable = isLocalLocationWritable,
                onEditLocation = { onEditLocation(item.id) },
                onRequestLocationPermission = onRequestLocationPermission,
                baseUrl = baseUrl,
                onOpenAlbum = onOpenAlbum,
                onOpenPerson = onOpenPerson,
                onOpenCamera = onOpenCamera.takeIf { isOwned && !uiState.isBinMode },
                onOpenMap = onOpenMap.takeIf { !uiState.isBinMode },
                isMiniMapActive = isSettledPage && transition.isInfoPanelActive && isTopEntry,
                infoPanelAlpha = infoPanelAlpha,
                transition = transition,
                isBinMode = uiState.isBinMode,
                sourceAlbumId = uiState.sourceAlbumId,
                sourcePersonId = uiState.sourcePersonId,
            )
        }
    }
}

@Composable
private fun VideoPageSlot(
    item: TimelineMediaProjection,
    uiState: MediaViewerUiState,
    itemDetails: MediaDetails?,
    baseUrl: String,
    isOnline: Boolean,
    isTopEntry: Boolean,
    isCurrentPage: Boolean,
    isSettledPage: Boolean,
    transition: MediaViewerTransitionState,
    videoController: ViewerVideoController,
    isUnmeteredWithoutDataSaver: () -> Boolean,
    onTapPage: () -> Unit,
    onRetryVideo: (String) -> Unit,
) {
    val isUnmetered = remember(
        item.id,
        uiState.videoPreferences.preferredQuality,
        isOnline,
    ) {
        isUnmeteredWithoutDataSaver()
    }
    val transientQuality = uiState.transientVideoQualityById[item.id]
    val localFailed = item.id in uiState.localVideoFallbackIds
    val isOriginalMissing = itemDetails?.isMissing == true ||
        item.id in uiState.videoUnavailableOriginalIds
    val resolvedSource = remember(
        item.localContentUri,
        localFailed,
        item.cloudId,
        baseUrl,
        item.hasThumbnails,
        isOriginalMissing,
        uiState.videoPreferences.preferredQuality,
        transientQuality,
        isUnmetered,
    ) {
        VideoPlaybackPolicy.resolveSource(
            localContentUri = item.localContentUri,
            localFailed = localFailed,
            cloudId = item.cloudId,
            baseUrl = baseUrl,
            hasThumbnails = item.hasThumbnails,
            isOriginalMissing = isOriginalMissing,
            savedQuality = uiState.videoPreferences.preferredQuality,
            transientQualityOverride = transientQuality,
            isUnmeteredWithoutDataSaver = isUnmetered,
        )
    }

    VideoPlayerPage(
        item = item,
        baseUrl = baseUrl,
        isTopEntry = isTopEntry,
        isCurrentPage = isCurrentPage,
        isSettledPage = isSettledPage,
        isClosing = transition.isClosing,
        isInfoPanelActive = transition.isInfoPanelActive,
        isDragging = transition.isDragging || transition.isDraggingInfo ||
            transition.isPredictiveBacking,
        videoController = videoController,
        resolvedSource = resolvedSource,
        errorReason = uiState.videoErrorById[item.id],
        onTap = onTapPage,
        onRetry = { onRetryVideo(item.id) },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun InlineMediaInfoPanelLayout(
    item: TimelineMediaProjection,
    details: MediaDetails?,
    localInfo: LocalMediaInfo?,
    isOnline: Boolean,
    isDetailsLoading: Boolean,
    hasDetailsFailed: Boolean,
    canEditDateTime: Boolean,
    canEditTimezone: Boolean,
    onEditDateTime: (focusTimezone: Boolean) -> Unit,
    canEditCaption: Boolean,
    onEditCaption: () -> Unit,
    canEditLocation: Boolean,
    needsLocationPermission: Boolean,
    isLocalLocationWritable: Boolean,
    onEditLocation: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    baseUrl: String,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenPerson: (personId: String) -> Unit,
    onOpenCamera: ((make: String, model: String) -> Unit)?,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)?,
    isMiniMapActive: Boolean,
    infoPanelAlpha: Float,
    transition: MediaViewerTransitionState,
    isBinMode: Boolean,
    sourceAlbumId: String?,
    sourcePersonId: String?,
) {
    Layout(
        content = {
            MediaInfoPanel(
                details = details,
                localInfo = localInfo,
                item = item,
                isOnline = isOnline,
                isDetailsLoading = isDetailsLoading,
                hasDetailsFailed = hasDetailsFailed,
                canEditDateTime = canEditDateTime,
                canEditTimezone = canEditTimezone,
                onEditDateTime = onEditDateTime,
                canEditCaption = canEditCaption,
                onEditCaption = onEditCaption,
                canEditLocation = canEditLocation,
                needsLocationPermission = needsLocationPermission,
                isLocalLocationWritable = isLocalLocationWritable,
                onEditLocation = onEditLocation,
                onRequestLocationPermission = onRequestLocationPermission,
                baseUrl = baseUrl,
                onOpenAlbum = onOpenAlbum,
                onOpenPerson = onOpenPerson,
                onOpenCamera = onOpenCamera,
                onOpenMap = onOpenMap,
                isMiniMapActive = isMiniMapActive,
                modifier = Modifier
                    .onSizeChanged { transition.onInfoContentHeightChanged(item.id, it.height) }
                    .graphicsLayer { alpha = infoPanelAlpha },
                isBinMode = isBinMode,
                sourceAlbumId = sourceAlbumId,
                sourcePersonId = sourcePersonId,
            )
        },
    ) { measurables, constraints ->
        val minSheetHeight = (constraints.maxHeight - transition.sheetRestTopPx.roundToInt())
            .coerceAtLeast(0)
        val childConstraints = constraints.copy(
            minHeight = minSheetHeight,
            maxHeight = Constraints.Infinity,
        )
        val placeable = measurables.first().measure(childConstraints)
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(0, transition.pageInfoPanelTopPx(item).roundToInt())
        }
    }
}
