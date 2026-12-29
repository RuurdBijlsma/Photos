package dev.ruurd.photos.features.viewer

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.DeleteOfflineException
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerBottomSheet
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.deletion.DeleteMediaSheet
import dev.ruurd.photos.features.deletion.PermanentDeleteConfirmDialog
import dev.ruurd.photos.features.deletion.permanentDeleteFailureMessage
import dev.ruurd.photos.features.deletion.permanentDeleteMessage
import dev.ruurd.photos.features.deletion.permanentDeleteTitle
import dev.ruurd.photos.features.deletion.restoreFailureMessage
import dev.ruurd.photos.features.viewer.components.CaptionEditDialog
import dev.ruurd.photos.features.viewer.components.DateTimeEditDialog
import dev.ruurd.photos.features.viewer.components.HeroImageOverlay
import dev.ruurd.photos.features.viewer.components.LocationPickerDialog
import dev.ruurd.photos.features.viewer.components.MediaViewerPager
import dev.ruurd.photos.features.viewer.components.MotionPhotoCacheStore
import dev.ruurd.photos.features.viewer.components.MotionPhotoSourceResolver
import dev.ruurd.photos.features.viewer.components.ViewerChromeOverlay
import dev.ruurd.photos.features.viewer.components.ViewerHdrCoordinator
import dev.ruurd.photos.features.viewer.components.ViewerPagerBindingEffects
import dev.ruurd.photos.features.viewer.components.ViewerPreSyncScrollEffect
import dev.ruurd.photos.features.viewer.components.ViewerPrefetchEffect
import dev.ruurd.photos.features.viewer.components.ViewerSystemBarsEffect
import dev.ruurd.photos.features.viewer.components.ViewerTransitionEffects
import dev.ruurd.photos.features.viewer.components.playMotionSource
import dev.ruurd.photos.features.viewer.components.rememberMediaViewerTransitionState
import dev.ruurd.photos.features.viewer.components.rememberMotionPhotoController
import dev.ruurd.photos.features.viewer.components.rememberViewerSystemBars
import dev.ruurd.photos.features.viewer.components.rememberViewerVideoChromeState
import dev.ruurd.photos.features.viewer.components.rememberViewerVideoController
import dev.ruurd.photos.features.viewer.components.viewerVerticalGestures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    motionPhotoCache: MotionPhotoCacheStore,
    openSourceRect: Rect?,
    containerSize: IntSize,
    onHiddenTimelineMediaChanged: (String?) -> Unit,
    onPreSyncScroll: (mediaId: String) -> Unit,
    onDismissFinished: () -> Unit,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    modifier: Modifier = Modifier,
    entryId: String = "",
    isTopEntry: Boolean = true,
    animateOnAppear: Boolean = true,
    openSourceCorners: TileCornerRadii = TileCornerRadii.Zero,
    isOnline: Boolean = true,
    onActiveMediaChanged: (String) -> Unit = {},
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    deleteScope: CoroutineScope? = null,
    onOpenAlbum: (albumId: String) -> Unit = {},
    onOpenPerson: (personId: String) -> Unit = {},
    onOpenNewAlbum: (albumId: String) -> Unit = onOpenAlbum,
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
    onAlbumAdded: ((albumId: String, message: String) -> Unit)? = null,
    onRegisterOpaqueCheck: ((() -> Boolean)?) -> Unit = {},
    onJumpToTimeline: (mediaId: String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val items = uiState.items
    val context = LocalContext.current
    val appContext = context.applicationContext
    val actionScope = rememberCoroutineScope()
    val effectiveDeleteScope = deleteScope ?: actionScope
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasLocationPermission by remember { mutableStateOf(MediaPermissions.hasLocationAccess(context)) }
    var locationPermissionRequested by rememberSaveable { mutableStateOf(false) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        locationPermissionRequested = true
        MediaPermissions.markLocationAccessPrompted(context)
        val grantedNow = MediaPermissions.hasLocationAccess(context)
        hasLocationPermission = grantedNow
        if (granted || grantedNow) {
            viewModel.onLocationPermissionGranted()
        }
    }
    val requestLocationPermission: () -> Unit = {
        val permanentlyDenied = locationPermissionRequested &&
            activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
        if (permanentlyDenied) {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = MediaPermissions.hasLocationAccess(context)
                if (granted != hasLocationPermission) {
                    hasLocationPermission = granted
                    if (granted) viewModel.onLocationPermissionGranted()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val localSnackbarHostState = remember { SnackbarHostState() }
    val systemBars = rememberViewerSystemBars()
    val hdrCoordinator = remember(systemBars) { ViewerHdrCoordinator(systemBars) }
    val currentItems by rememberUpdatedState(items)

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
    var showDeleteSheet by remember { mutableStateOf(false) }
    var showPermanentDeleteDialog by remember { mutableStateOf(false) }
    var showAlbumPicker by remember { mutableStateOf(false) }
    val isActiveOwned = activeItem != null && uiState.isOwned(activeItem.id)
    val deleteSummary = remember(activeItem, isActiveOwned) {
        activeItem?.let { item ->
            SelectionSummary(
                hasLocal = item.localContentUri != null,
                hasLocalOnly = item.syncStatus == SyncStatus.LOCAL_ONLY,
                hasCloud = item.cloudId != null && isActiveOwned,
                hasOwnedCloud = item.cloudId != null && isActiveOwned,
                hasUnownedCloud = item.cloudId != null && !isActiveOwned,
            )
        } ?: SelectionSummary()
    }
    val canDeleteActive = deleteSummary.hasLocal || deleteSummary.hasOwnedCloud

    fun deleteActiveItem(mode: DeleteMode) {
        effectiveDeleteScope.launch {
            val result = viewModel.deleteActiveItem(mode) ?: return@launch
            val outcome = result.getOrNull()
            if (outcome != null && mode == DeleteMode.SERVER_ONLY && outcome.deletedCloudIds.isNotEmpty()) {
                onUndoAvailable(outcome)
                return@launch
            }
            val message = when {
                result.exceptionOrNull() is DeleteOfflineException -> "You're offline. Nothing was deleted."

                result.isFailure -> "Couldn't delete this item."

                outcome == null -> "Nothing was deleted."

                outcome.deletedCloudIds.isEmpty() &&
                    outcome.removedMediaIds.isEmpty() &&
                    outcome.deviceDeletedMediaIds.isEmpty() ->
                    if (outcome.skippedMediaIds.isNotEmpty()) {
                        "Nothing was deleted. It's still uploading or being edited."
                    } else {
                        "Nothing was deleted."
                    }

                outcome.cancelled -> "Deletion was cancelled."

                mode == DeleteMode.DEVICE_ONLY -> "Deleted from this device."

                mode == DeleteMode.EVERYWHERE -> "Deleted from this device and moved to bin."

                else -> "Moved to bin."
            }
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun restoreActiveItem() {
        effectiveDeleteScope.launch {
            val result = viewModel.restoreActiveItem() ?: return@launch
            val message = result.fold(
                onSuccess = { "Restored 1 item." },
                onFailure = { restoreFailureMessage(it) },
            )
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(viewModel) {
        viewModel.setActive(true)
        onDispose {
            viewModel.flushPendingRotation()
            viewModel.setActive(false)
        }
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

    val motionPhotoController = rememberMotionPhotoController(
        okHttpClient = okHttpClient,
        onMotionFailed = viewModel::markMotionFailed,
    )

    var manualMotionJob by remember { mutableStateOf<Job?>(null) }
    var preparingMotionMediaId by remember { mutableStateOf<String?>(null) }
    val cancelManualMotion = remember(motionPhotoController) {
        {
            manualMotionJob?.cancel()
            manualMotionJob = null
            preparingMotionMediaId = null
        }
    }
    val stopMotion = remember(motionPhotoController, cancelManualMotion) {
        {
            cancelManualMotion()
            motionPhotoController.stop()
        }
    }

    LaunchedEffect(isTopEntry, videoController, motionPhotoController) {
        if (!isTopEntry) {
            cancelManualMotion()
            videoController.stopAndClear()
            motionPhotoController.stopAndRelease()
        }
    }

    // The bottom Motion pill mirrors the page's source resolution for the active item; the XMP
    // probe itself lives in the ViewModel's metadata loader.
    val activeLocalMotionVideo = activeItem?.let { uiState.motionVideosById[it.id] }
    val activeMotionSource = remember(activeItem, activeDetails, activeLocalMotionVideo, baseUrl, isOnline) {
        activeItem?.let { item ->
            MotionPhotoSourceResolver.resolve(
                details = activeDetails,
                localContentUri = item.localContentUri,
                localMotionVideo = activeLocalMotionVideo,
                cloudId = item.cloudId,
                baseUrl = baseUrl,
                isOnline = isOnline,
                timelineHasThumbnails = item.hasThumbnails,
                timelineIsMotionPhoto = item.isMotionPhoto,
                timelinePresentationTimestampUs = item.motionPhotoPresentationTimestampUs,
            )
        }
    }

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
        entryId = entryId,
        animateOnAppear = animateOnAppear,
        onVerticalDragStart = {
            videoController.pause()
            stopMotion()
        },
        onClosingStart = viewModel::flushPendingRotation,
        systemBars = systemBars,
    )

    val canMotionPlay = isTopEntry && !isZoomed && !transition.isInfoPanelActive &&
        !transition.isDragging && !transition.isPredictiveBacking &&
        !transition.isOpeningHero && !transition.isClosing
    val currentActiveMediaId by rememberUpdatedState(uiState.activeMediaId)
    val currentCanMotionPlay by rememberUpdatedState(canMotionPlay)
    val currentFailedMotionIds by rememberUpdatedState(uiState.failedMotionIds)

    // Motion playback stops whenever the still photo is obscured, transformed, or scrolled away.
    LaunchedEffect(canMotionPlay, pagerState.isScrollInProgress) {
        if (!canMotionPlay || pagerState.isScrollInProgress) {
            stopMotion()
        }
    }

    // A rotation or edit mutation replaces the file; any playing motion video is now stale.
    LaunchedEffect(uiState.activeMediaId, uiState.imageRevisionById[uiState.activeMediaId]) {
        stopMotion()
    }

    ViewerSystemBarsEffect(
        systemBars = systemBars,
        isTopEntry = isTopEntry,
        isChromeVisible = uiState.isChromeVisible,
        isClosing = transition.isClosing,
        isInfoVisible = transition.shouldShowInfoPanel,
        isInfoCoveringStatusBar = transition.isInfoCoveringStatusBar,
        onHiddenTimelineMediaChanged = onHiddenTimelineMediaChanged,
    )

    val isHdrCoordinatorActive = isTopEntry && !transition.isOpeningHero && !transition.isClosing
    SideEffect {
        hdrCoordinator.isViewerActive = isHdrCoordinatorActive
        if (isHdrCoordinatorActive) {
            hdrCoordinator.syncWindowColorMode()
        }
    }

    ViewerTransitionEffects(
        transition = transition,
        items = items,
        activeMediaId = uiState.activeMediaId,
        isZoomed = isZoomed,
        isActiveItemMissing = uiState.isActiveItemMissing,
        videoController = videoController,
        motionPhotoController = motionPhotoController,
        onHiddenTimelineMediaChanged = onHiddenTimelineMediaChanged,
        onActiveMediaChanged = onActiveMediaChanged,
        isTopEntry = isTopEntry,
    )

    val isOpaqueBackdrop = remember(transition) {
        derivedStateOf {
            transition.closingState == null &&
                !transition.isOpeningHero &&
                !transition.isDragging &&
                transition.backdropAlpha >= OPAQUE_BACKDROP_THRESHOLD
        }
    }
    DisposableEffect(isOpaqueBackdrop, onRegisterOpaqueCheck) {
        onRegisterOpaqueCheck { isOpaqueBackdrop.value }
        onDispose { onRegisterOpaqueCheck(null) }
    }

    ViewerPagerBindingEffects(
        pagerState = pagerState,
        items = items,
        activeMediaId = uiState.activeMediaId,
        isOnline = isOnline,
        videoController = videoController,
        motionPhotoController = motionPhotoController,
        transition = transition,
        onPageChanged = viewModel::onPageChanged,
        onSettledPage = viewModel::onSettledPage,
        onPageZoomReset = { activePageZoomFraction = 0f },
        onReconnectRetry = viewModel::retryActiveItemIfNeeded,
        isTopEntry = isTopEntry,
    )

    ViewerPreSyncScrollEffect(
        pagerState = pagerState,
        items = items,
        isClosing = { transition.isClosing },
        onPreSyncScroll = onPreSyncScroll,
        isTopEntry = isTopEntry,
    )
    ViewerPrefetchEffect(
        pagerState = pagerState,
        items = items,
        baseUrl = baseUrl,
        isTopEntry = isTopEntry,
    )

    // Back precedence: date/time or caption dialog, then the inline info panel, then the viewer.
    BackHandler(enabled = isTopEntry && uiState.dateTimeEditState != null) {
        viewModel.dismissDateTimeEditor()
    }
    BackHandler(enabled = isTopEntry && uiState.captionEditState != null) {
        viewModel.dismissCaptionEditor()
    }
    BackHandler(
        enabled = isTopEntry && transition.isInfoPanelActive &&
            uiState.dateTimeEditState == null && uiState.captionEditState == null &&
            uiState.locationEditState == null &&
            !transition.isClosing,
    ) {
        transition.requestCloseInfoPanel()
    }
    PredictiveBackHandler(
        enabled = isTopEntry && !transition.isOpeningHero && !transition.isInfoPanelActive &&
            uiState.dateTimeEditState == null && uiState.captionEditState == null &&
            uiState.locationEditState == null &&
            !transition.isClosing,
    ) { progress ->
        try {
            progress.collect { event ->
                if (!transition.isPredictiveBacking) {
                    val shiftSign =
                        if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    transition.beginPredictiveBack(shiftSign)
                }
                transition.updatePredictiveBack(event.progress)
            }
            transition.commitPredictiveBack()
        } catch (e: CancellationException) {
            transition.cancelPredictiveBack()
            throw e
        }
    }
    // The hero is flying in and owns the surface; a plain handler keeps the system gesture out.
    BackHandler(
        enabled = isTopEntry && transition.isOpeningHero &&
            uiState.dateTimeEditState == null && uiState.captionEditState == null &&
            uiState.locationEditState == null &&
            !transition.isInfoPanelActive,
    ) {
        transition.startClosing(Offset.Zero, 1f, transition.backdropAlpha)
    }
    // Ignore back presses while the closing hero flight is already finishing.
    BackHandler(enabled = isTopEntry && transition.isClosing) {}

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
            .then(
                if (isTopEntry) {
                    Modifier.viewerVerticalGestures(transition)
                } else {
                    Modifier
                },
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = transition.backdropAlpha) },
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
                motionPhotoController = motionPhotoController,
                hdrCoordinator = hdrCoordinator,
                isUnmeteredWithoutDataSaver = viewModel::isUnmeteredWithoutDataSaver,
                onTapPage = handlePageTap,
                onRetryVideo = viewModel::retryVideoPlayback,
                onRequestFullRes = viewModel::requestFullRes,
                onZoomFractionChanged = { page, fraction ->
                    if (page == pagerState.currentPage) activePageZoomFraction = fraction
                },
                isTopEntry = isTopEntry,
                onEditDateTime = viewModel::openDateTimeEditor,
                onEditCaption = { mediaId -> viewModel.openCaptionEditor(mediaId) },
                hasLocationPermission = hasLocationPermission,
                onEditLocation = { mediaId -> viewModel.openLocationEditor(mediaId) },
                onRequestLocationPermission = requestLocationPermission,
                onOpenAlbum = onOpenAlbum,
                onOpenPerson = onOpenPerson,
                onOpenCamera = onOpenCamera,
                onOpenMap = onOpenMap,
            )
        }

        val openingRect = transition.openSourceRect
        if (transition.isOpeningHero && openingRect != null) {
            val openingItem = items.firstOrNull { it.id == uiState.activeMediaId }
                ?: items.getOrNull(pagerState.currentPage)
            if (openingItem != null) {
                HeroImageOverlay(
                    item = openingItem,
                    baseUrl = baseUrl,
                    rect = transition.openingRect(openingRect, openingItem),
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
            val hasPendingRotation = activeItem != null &&
                (uiState.pendingRotationById[activeItem.id] ?: 0) != 0
            val isTransferring = activeItem != null && activeItem.id in uiState.activeTransferIds
            val isRotateVisible = activeItem != null &&
                MediaMutationPolicy.isRotateVisible(
                    activeItem,
                    activeDetails,
                    activeLocalInfo,
                    isOnline,
                    isTransferring = isTransferring,
                    isOwned = isActiveOwned,
                )
            val isReprocessVisible = activeItem != null &&
                MediaMutationPolicy.isReprocessVisible(
                    activeItem,
                    activeDetails,
                    isOwned = isActiveOwned,
                )
            val isFindSimilarVisible = !uiState.isBinMode &&
                onFindSimilar != null &&
                MediaMutationPolicy.isFindSimilarVisible(activeItem, isActiveOwned)
            val isFindSimilarEnabled = MediaMutationPolicy.isFindSimilarEnabled(isOnline, activeDetails)
            val isBackUpVisible = activeItem != null &&
                MediaMutationPolicy.isBackUpVisible(
                    activeItem,
                    activeItem.id in uiState.queuedOrActiveIds,
                )
            val hasLocalOrExistingServer = activeItem != null &&
                (activeItem.localContentUri != null || activeDetails?.isMissing != true)
            val isWallpaperVisible = activeItem != null &&
                MediaMutationPolicy.isWallpaperVisible(activeItem, activeDetails)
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

            val isMotionPlaying = activeItem != null &&
                (motionPhotoController.activeMediaId == activeItem.id || preparingMotionMediaId == activeItem.id)
            val isMotionAvailable = activeItem != null && !activeItem.isVideo && !isZoomed &&
                activeMotionSource != null && activeItem.id !in uiState.failedMotionIds
            val playActiveMotion = {
                val item = activeItem
                val source = activeMotionSource
                if (item != null && source != null && canMotionPlay) {
                    val targetId = item.id
                    manualMotionJob?.cancel()
                    preparingMotionMediaId = targetId
                    manualMotionJob = actionScope.launch {
                        try {
                            playMotionSource(
                                source = source,
                                mediaId = targetId,
                                controller = motionPhotoController,
                                motionPhotoCache = motionPhotoCache,
                                contentResolver = context.contentResolver,
                                onFailed = viewModel::markMotionFailed,
                                canStillPlay = {
                                    currentActiveMediaId == targetId &&
                                        currentCanMotionPlay &&
                                        targetId !in currentFailedMotionIds
                                },
                            )
                        } finally {
                            if (preparingMotionMediaId == targetId) {
                                preparingMotionMediaId = null
                            }
                        }
                    }
                }
            }

            ViewerChromeOverlay(
                alpha = chromeAlpha,
                backButtonAlpha = backButtonAlpha,
                isSharing = uiState.isSharing,
                isDeleteVisible = canDeleteActive,
                isDeleteEnabled = canDeleteActive && !isMutating && !isTransferring,
                isCopying = uiState.isCopying,
                currentItem = activeItem,
                currentDetails = activeDetails,
                currentLocalInfo = activeLocalInfo,
                isShareEnabled = hasLocalOrExistingServer,
                isCopyEnabled = hasLocalOrExistingServer,
                isAddToEnabled = isOnline && activeDetails?.isMissing != true,
                isRotateVisible = isRotateVisible,
                isRotateEnabled = isRotateVisible && !isMutating,
                isReprocessVisible = isReprocessVisible,
                isReprocessEnabled = activeItem != null && isReprocessVisible &&
                    !isMutating && !hasPendingRotation &&
                    MediaMutationPolicy.canReprocess(
                        activeItem,
                        activeDetails,
                        isOnline,
                        isOwned = isActiveOwned,
                    ),
                isFindSimilarVisible = isFindSimilarVisible,
                isFindSimilarEnabled = isFindSimilarEnabled,
                onFindSimilar = {
                    val cloudId = activeItem?.cloudId ?: return@ViewerChromeOverlay
                    if (isFindSimilarVisible && isFindSimilarEnabled) {
                        onFindSimilar?.invoke(listOf(cloudId))
                    }
                },
                isLocalOverwriteFailed = activeItem != null &&
                    activeItem.id in uiState.localOverwriteFailedIds,
                isRetryingLocalOverwrite = isMutating,
                isBackUpVisible = isBackUpVisible,
                isWallpaperVisible = isWallpaperVisible,
                isSettingWallpaper = uiState.isSettingWallpaper,
                isMotionVisible = isMotionAvailable,
                isMotionPlaying = isMotionPlaying,
                onToggleMotion = {
                    if (isMotionPlaying) stopMotion() else playActiveMotion()
                },
                onRotate = viewModel::rotateActiveItem,
                onReprocess = viewModel::reprocessActiveItem,
                onBackUp = viewModel::backUpActiveItem,
                onSetWallpaper = {
                    if (!viewModel.uiState.value.isSettingWallpaper) {
                        actionScope.launch {
                            val intent = viewModel.wallpaperIntent()
                            if (intent == null) {
                                Toast.makeText(
                                    context,
                                    "Can't set this item as wallpaper",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } else {
                                try {
                                    context.startActivity(intent)
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(
                                        context,
                                        "No app found to set wallpaper",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } catch (_: SecurityException) {
                                    Toast.makeText(
                                        context,
                                        "Can't set this item as wallpaper",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        }
                    }
                },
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
                onDelete = {
                    activeItem?.let { item ->
                        if ((uiState.pendingRotationById[item.id] ?: 0) != 0) {
                            viewModel.cancelPendingRotation(item.id)
                        }
                    }
                    showDeleteSheet = activeItem != null
                },
                onAddTo = { showAlbumPicker = true },
                canJumpToTimeline = uiState.canJumpToTimeline,
                onJumpToTimeline = { activeItem?.let { onJumpToTimeline(it.id) } },
                isBinMode = uiState.isBinMode,
                isBinActionEnabled = isOnline && !(
                    activeItem != null &&
                        activeItem.id in uiState.mutatingIds
                    ),
                isPermanentDeleteVisible = uiState.allowPermanentDelete,
                onRestore = ::restoreActiveItem,
                onDeletePermanently = { showPermanentDeleteDialog = true },
            )
        }

        if (onAlbumAdded == null) {
            SnackbarHost(
                hostState = localSnackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 140.dp, start = 16.dp, end = 16.dp),
            )
        }

        uiState.dateTimeEditState?.let { editState ->
            DateTimeEditDialog(
                state = editState,
                onDismiss = viewModel::dismissDateTimeEditor,
                onSave = viewModel::saveDateTimeEdit,
            )
        }

        uiState.captionEditState?.let { editState ->
            CaptionEditDialog(
                state = editState,
                onDismiss = viewModel::dismissCaptionEditor,
                onSave = viewModel::saveCaptionEdit,
            )
        }

        uiState.locationEditState?.let { editState ->
            LocationPickerDialog(
                state = editState,
                onDismiss = viewModel::dismissLocationEditor,
                onSave = viewModel::saveLocationEdit,
            )
        }

        if (showDeleteSheet && activeItem != null) {
            DeleteMediaSheet(
                summary = deleteSummary,
                selectedCount = 1,
                isOnline = isOnline,
                onDismiss = { showDeleteSheet = false },
                onDelete = { mode ->
                    showDeleteSheet = false
                    deleteActiveItem(mode)
                },
            )
        }

        val binActiveItem = activeItem
        if (showPermanentDeleteDialog && binActiveItem != null) {
            val isBinBusy = binActiveItem.id in uiState.mutatingIds
            PermanentDeleteConfirmDialog(
                title = permanentDeleteTitle(1),
                message = permanentDeleteMessage(1),
                confirmLabel = "Delete permanently",
                isBusy = isBinBusy,
                onDismiss = { if (!isBinBusy) showPermanentDeleteDialog = false },
                onConfirm = {
                    if (!isBinBusy) {
                        effectiveDeleteScope.launch {
                            val result = viewModel.hardDeleteActiveItem()
                            showPermanentDeleteDialog = false
                            if (result != null) {
                                val message = result.fold(
                                    onSuccess = { "Deleted 1 item permanently." },
                                    onFailure = { permanentDeleteFailureMessage(it) },
                                )
                                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            )
        }

        val albumPickerItem = activeItem
        if (showAlbumPicker && albumPickerItem != null) {
            AlbumPickerBottomSheet(
                state = albumPickerState,
                actions = albumPickerActions,
                baseUrl = baseUrl,
                mediaIds = listOf(albumPickerItem.id),
                onDismiss = { showAlbumPicker = false },
                onAdded = { albumId, message ->
                    if (onAlbumAdded != null) {
                        onAlbumAdded(albumId, message)
                    } else {
                        actionScope.launch {
                            localSnackbarHostState.currentSnackbarData?.dismiss()
                            val result = localSnackbarHostState.showSnackbar(
                                message = message,
                                actionLabel = "View",
                                duration = SnackbarDuration.Short,
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                onOpenAlbum(albumId)
                            }
                        }
                    }
                },
                onAlbumCreated = { outcome ->
                    if (outcome.queuedLocalCount > 0) {
                        val noun = if (outcome.queuedLocalCount == 1) "local item" else "local items"
                        Toast.makeText(
                            appContext,
                            "Backing up ${outcome.queuedLocalCount} $noun",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    onOpenNewAlbum(outcome.albumId)
                },
            )
        }
    }
}

private const val CHROME_FADE_MS = 180
private const val INFO_PANEL_FADE_MS = 90
private const val OPAQUE_BACKDROP_THRESHOLD = 0.999f
