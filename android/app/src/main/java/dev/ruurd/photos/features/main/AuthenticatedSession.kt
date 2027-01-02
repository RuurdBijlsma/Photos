package dev.ruurd.photos.features.main

import android.app.Activity
import androidx.activity.BackEventCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.ruurd.photos.core.image.LocalMemoryCacheKeyRegistry
import dev.ruurd.photos.core.image.LocalTimelineTileBoundsRegistry
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.image.TimelineTileBoundsRegistry
import dev.ruurd.photos.core.navigation.AlbumDetailRoute
import dev.ruurd.photos.core.navigation.AlbumsRoute
import dev.ruurd.photos.core.navigation.BackupDeviceFoldersRoute
import dev.ruurd.photos.core.navigation.BackupOptionsRoute
import dev.ruurd.photos.core.navigation.BackupSettingsRoute
import dev.ruurd.photos.core.navigation.BinRoute
import dev.ruurd.photos.core.navigation.CameraDetailRoute
import dev.ruurd.photos.core.navigation.CamerasRoute
import dev.ruurd.photos.core.navigation.DeviceFolderDetailRoute
import dev.ruurd.photos.core.navigation.DeviceFoldersRoute
import dev.ruurd.photos.core.navigation.FreeUpSpaceRoute
import dev.ruurd.photos.core.navigation.LocationDetailRoute
import dev.ruurd.photos.core.navigation.MainRoute
import dev.ruurd.photos.core.navigation.MapRoute
import dev.ruurd.photos.core.navigation.PeopleRoute
import dev.ruurd.photos.core.navigation.PersonDetailRoute
import dev.ruurd.photos.core.navigation.SimilarSearchRoute
import dev.ruurd.photos.core.navigation.UploadActivityRoute
import dev.ruurd.photos.core.navigation.ViewerSource
import dev.ruurd.photos.di.AppContainer
import dev.ruurd.photos.domain.model.MapBounds
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.domain.repository.ExploreRepository
import dev.ruurd.photos.domain.repository.SearchRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumDetailScreen
import dev.ruurd.photos.features.albums.AlbumDetailViewModel
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.albums.AlbumPickerViewModel
import dev.ruurd.photos.features.albums.AlbumsOverviewScreen
import dev.ruurd.photos.features.albums.AlbumsViewModel
import dev.ruurd.photos.features.albums.rememberAlbumPickerActions
import dev.ruurd.photos.features.backup.BackupDeviceFoldersScreen
import dev.ruurd.photos.features.backup.BackupDeviceFoldersViewModel
import dev.ruurd.photos.features.backup.BackupOptionsScreen
import dev.ruurd.photos.features.backup.BackupSettingsScreen
import dev.ruurd.photos.features.backup.BackupSettingsViewModel
import dev.ruurd.photos.features.backup.FreeUpSpaceScreen
import dev.ruurd.photos.features.backup.FreeUpSpaceViewModel
import dev.ruurd.photos.features.backup.UploadActivityScreen
import dev.ruurd.photos.features.backup.UploadActivityViewModel
import dev.ruurd.photos.features.bin.BinScreen
import dev.ruurd.photos.features.bin.BinViewModel
import dev.ruurd.photos.features.cameras.CameraDetailScreen
import dev.ruurd.photos.features.cameras.CameraDetailViewModel
import dev.ruurd.photos.features.cameras.CamerasOverviewScreen
import dev.ruurd.photos.features.cameras.CamerasViewModel
import dev.ruurd.photos.features.explore.ExploreViewModel
import dev.ruurd.photos.features.folders.DeviceFolderDetailScreen
import dev.ruurd.photos.features.folders.DeviceFolderDetailViewModel
import dev.ruurd.photos.features.folders.DeviceFoldersOverviewScreen
import dev.ruurd.photos.features.folders.DeviceFoldersViewModel
import dev.ruurd.photos.features.main.components.MainNavTab
import dev.ruurd.photos.features.map.MapScreen
import dev.ruurd.photos.features.map.MapViewModel
import dev.ruurd.photos.features.map.PendingMapFocusSignal
import dev.ruurd.photos.features.people.PeopleEditActions
import dev.ruurd.photos.features.people.PeopleOverviewScreen
import dev.ruurd.photos.features.people.PeopleViewModel
import dev.ruurd.photos.features.people.PersonDetailScreen
import dev.ruurd.photos.features.people.PersonDetailViewModel
import dev.ruurd.photos.features.places.LocationDetailScreen
import dev.ruurd.photos.features.places.LocationDetailViewModel
import dev.ruurd.photos.features.search.SearchScreen
import dev.ruurd.photos.features.search.SearchViewModel
import dev.ruurd.photos.features.timeline.TimelineViewModel
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.features.viewer.MediaViewerScreen
import dev.ruurd.photos.features.viewer.MediaViewerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AuthenticatedSession(
    container: AppContainer,
    sessionHolder: SessionViewModelStoreHolder,
    user: User,
) {
    val sessionOwner = remember(user.id, sessionHolder) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = sessionHolder.storeForUser(user.id)
        }
    }

    // Hosted above NavHost so dismissing a viewer while MediaStore.createWriteRequest or
    // createDeleteRequest is visible never drops the activity result callback.
    val writeConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        container.mediaWriteConsent.onResult(result.resultCode == Activity.RESULT_OK)
    }
    val writeConsentRequest by container.mediaWriteConsent.requests.collectAsState()
    LaunchedEffect(writeConsentRequest) {
        val request = writeConsentRequest ?: return@LaunchedEffect
        container.mediaWriteConsent.consumeRequest(request)
        try {
            writeConsentLauncher.launch(request)
        } catch (_: Exception) {
            container.mediaWriteConsent.onResult(false)
        }
    }

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        container.mediaDeleteConsent.onResult(result.resultCode == Activity.RESULT_OK)
    }
    val deleteConsentRequest by container.mediaDeleteConsent.requests.collectAsState()
    LaunchedEffect(deleteConsentRequest) {
        val request = deleteConsentRequest ?: return@LaunchedEffect
        container.mediaDeleteConsent.consumeRequest(request)
        try {
            deleteConsentLauncher.launch(request)
        } catch (_: Exception) {
            container.mediaDeleteConsent.onResult(false)
        }
    }

    CompositionLocalProvider(
        LocalViewModelStoreOwner provides sessionOwner,
        LocalMemoryCacheKeyRegistry provides container.memoryCacheKeyRegistry,
    ) {
        val userKey = "user_${user.id}"
        val mainViewModel: MainViewModel = viewModel(
            key = "${userKey}_main",
            factory = container.mainViewModelFactory(),
        )
        val timelineViewModel: TimelineViewModel = viewModel(
            key = "${userKey}_timeline",
            factory = container.timelineViewModelFactory(),
        )
        val deviceFoldersViewModel: DeviceFoldersViewModel = viewModel(
            key = "${userKey}_device_folders",
            factory = container.deviceFoldersViewModelFactory(),
        )
        val albumsViewModel: AlbumsViewModel = viewModel(
            key = "${userKey}_albums",
            factory = container.albumsViewModelFactory(),
        )
        val albumPickerViewModel: AlbumPickerViewModel = viewModel(
            key = "${userKey}_album_picker",
            factory = container.albumPickerViewModelFactory(),
        )
        val peopleViewModel: PeopleViewModel = viewModel(
            key = "${userKey}_people",
            factory = container.peopleViewModelFactory(),
        )
        val searchViewModel: SearchViewModel = viewModel(
            key = "${userKey}_search",
            factory = container.searchViewModelFactory(),
        )
        val exploreViewModel: ExploreViewModel = viewModel(
            key = "${userKey}_explore",
            factory = container.exploreViewModelFactory(),
        )
        val peopleEditActions = remember(peopleViewModel) {
            PeopleEditActions(
                onDraftChanged = peopleViewModel::onDraftChanged,
                onConfirm = peopleViewModel::onConfirmEdit,
                onDismiss = peopleViewModel::onDismissEdit,
                onPickerSelected = peopleViewModel::onPickerSelected,
                onRetryPeopleLoad = peopleViewModel::onRetryPeopleLoad,
            )
        }

        val navController = rememberNavController()
        val timelineListState = rememberTimelineLazyListState()
        val searchListState = rememberTimelineLazyListState()
        val exploreListState = rememberLazyListState()
        val albumPickerActions = rememberAlbumPickerActions(albumPickerViewModel)
        val coroutineScope = rememberCoroutineScope()
        val undoSnackbarHostState = remember { SnackbarHostState() }

        val exploreRepository = container.exploreRepository
        val visitedPlacesState = remember(exploreRepository, coroutineScope) {
            VisitedPlacesLoadState(
                exploreRepository = exploreRepository,
                scope = coroutineScope,
            )
        }

        fun showSessionMessage(message: String) {
            coroutineScope.launch {
                undoSnackbarHostState.showSnackbar(message)
            }
        }

        fun offerUndo(outcome: DeleteMediaUseCase.Outcome) {
            if (outcome.deletedCloudIds.isEmpty()) return
            coroutineScope.launch {
                val count = outcome.deletedCloudIds.size
                val result = undoSnackbarHostState.showSnackbar(
                    message = "$count ${if (count == 1) "item" else "items"} moved to bin",
                    actionLabel = "Undo",
                    withDismissAction = true,
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    val undoResult = container.deleteMediaUseCase.undo(outcome)
                    undoSnackbarHostState.showSnackbar(
                        message = if (undoResult.isSuccess) {
                            "Items restored to your library."
                        } else {
                            "Couldn't undo deletion. Connect to the server and try again."
                        },
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        }

        var rootContainerSize by remember { mutableStateOf(IntSize.Zero) }
        val viewerStack = rememberSaveable(user.id, saver = ViewerStackState.Saver) {
            ViewerStackState()
        }
        val hiddenMediaByEntry = remember { mutableStateMapOf<String, String>() }
        val pendingScrollSignals = remember { HashMap<String, PendingScrollSignal>() }
        val pendingMapFocusSignals = remember { HashMap<String, PendingMapFocusSignal>() }
        var pendingTimelineScrollMediaId by rememberSaveable { mutableStateOf<String?>(null) }

        fun pendingScrollSignalFor(entryId: String): PendingScrollSignal = pendingScrollSignals.getOrPut(entryId) { PendingScrollSignal() }

        fun pendingMapFocusSignalFor(entryId: String): PendingMapFocusSignal = pendingMapFocusSignals.getOrPut(entryId) { PendingMapFocusSignal() }

        fun clearEntryViewerState(entryId: String) {
            hiddenMediaByEntry.remove(entryId)
            pendingScrollSignals.remove(entryId)?.clear()
            viewerStack.remove(entryId)
            sessionHolder.clearViewerStore(entryId)
        }

        val currentBackStackEntry by navController.currentBackStackEntryAsState()
        val currentTopEntryId = currentBackStackEntry?.id
        val isTopEntryAlbumDetail =
            currentBackStackEntry?.destination?.hasRoute<AlbumDetailRoute>() == true

        LaunchedEffect(navController, sessionHolder) {
            navController.viewerPruneEntries().collect { entries ->
                // Ignore the initial empty emission before NavHost attaches its restored graph.
                if (entries.isEmpty()) return@collect
                val activeIds = entries.mapTo(HashSet(entries.size)) { it.id }
                sessionHolder.pruneViewerStores(activeIds)
                viewerStack.prune(activeIds)
                pendingScrollSignals.keys.retainAll(activeIds)
                pendingMapFocusSignals.keys.retainAll(activeIds)
                if (hiddenMediaByEntry.keys.any { it !in activeIds }) {
                    hiddenMediaByEntry.keys.retainAll(activeIds)
                }
            }
        }

        LaunchedEffect(container) {
            container.mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, newId) ->
                if (oldId == newId) return@collect
                val resolvedNewId = container.mediaRefreshCoordinator.resolveRedirect(newId) ?: newId
                viewerStack.redirectMedia(oldId, resolvedNewId)
                pendingScrollSignals.values.forEach { it.replacePending(oldId, resolvedNewId) }
                if (pendingTimelineScrollMediaId == oldId) {
                    pendingTimelineScrollMediaId = resolvedNewId
                }
            }
        }

        fun openViewer(
            entryId: String,
            mediaId: String,
            sourceRect: Rect?,
            sourceCorners: TileCornerRadii,
            source: ViewerSource,
        ) {
            if (navController.currentBackStackEntry?.id != entryId) return
            viewerStack.open(
                entryId = entryId,
                mediaId = mediaId,
                sourceRect = sourceRect,
                sourceCorners = sourceCorners,
                source = source,
            )
        }

        fun openNewAlbum(albumId: String) {
            navController.navigate(AlbumDetailRoute(albumId = albumId, startEditingTitle = true))
        }

        fun openAlbumFromViewer(
            sourceEntryId: String,
            albumId: String,
            startEditingTitle: Boolean = false,
        ) {
            val topEntry = navController.currentBackStackEntry
            if (topEntry == null || topEntry.id != sourceEntryId) return
            val alreadyOnAlbum = topEntry.destination.hasRoute<AlbumDetailRoute>() &&
                topEntry.toRoute<AlbumDetailRoute>().albumId == albumId
            hiddenMediaByEntry.remove(sourceEntryId)
            if (alreadyOnAlbum) {
                pendingScrollSignals[sourceEntryId]?.clear()
                viewerStack.remove(sourceEntryId)
                sessionHolder.clearViewerStore(sourceEntryId)
            } else {
                viewerStack.suspendForPush(sourceEntryId)
                navController.navigate(
                    AlbumDetailRoute(albumId = albumId, startEditingTitle = startEditingTitle),
                )
            }
        }

        fun openPersonFromViewer(sourceEntryId: String, personId: String) {
            val topEntry = navController.currentBackStackEntry
            if (topEntry == null || topEntry.id != sourceEntryId) return
            val alreadyOnPerson = topEntry.destination.hasRoute<PersonDetailRoute>() &&
                topEntry.toRoute<PersonDetailRoute>().personId == personId
            hiddenMediaByEntry.remove(sourceEntryId)
            if (alreadyOnPerson) {
                pendingScrollSignals[sourceEntryId]?.clear()
                viewerStack.remove(sourceEntryId)
                sessionHolder.clearViewerStore(sourceEntryId)
            } else {
                viewerStack.suspendForPush(sourceEntryId)
                navController.navigate(PersonDetailRoute(personId))
            }
        }

        fun openCameraFromViewer(
            sourceEntryId: String,
            make: String,
            model: String,
        ) {
            val topEntry = navController.currentBackStackEntry
            if (topEntry == null || topEntry.id != sourceEntryId) return
            val alreadyOnCamera = topEntry.destination.hasRoute<CameraDetailRoute>() &&
                topEntry.toRoute<CameraDetailRoute>().let { route ->
                    route.make.trim().equals(make.trim(), ignoreCase = true) &&
                        route.model.trim().equals(model.trim(), ignoreCase = true)
                }
            hiddenMediaByEntry.remove(sourceEntryId)
            if (alreadyOnCamera) {
                pendingScrollSignals[sourceEntryId]?.clear()
                viewerStack.remove(sourceEntryId)
                sessionHolder.clearViewerStore(sourceEntryId)
            } else {
                viewerStack.suspendForPush(sourceEntryId)
                navController.navigate(CameraDetailRoute(make = make, model = model))
            }
        }

        fun navigateToSimilarSearch(cloudIds: List<String>) {
            val normalized = cloudIds
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (normalized.isEmpty()) return
            val capped = if (normalized.size > SearchRepository.MAX_SIMILAR_SEED_IDS) {
                showSessionMessage(
                    "Finding similar images for the first ${SearchRepository.MAX_SIMILAR_SEED_IDS} selected items.",
                )
                normalized.take(SearchRepository.MAX_SIMILAR_SEED_IDS)
            } else {
                normalized
            }
            navController.navigate(SimilarSearchRoute(mediaItemIds = capped.joinToString(",")))
        }

        fun openFindSimilarFromViewer(sourceEntryId: String, cloudIds: List<String>) {
            val topEntry = navController.currentBackStackEntry
            if (topEntry == null || topEntry.id != sourceEntryId) return
            val normalized = cloudIds
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            if (normalized.isEmpty()) return
            hiddenMediaByEntry.remove(sourceEntryId)
            viewerStack.suspendForPush(sourceEntryId)
            navigateToSimilarSearch(normalized)
        }

        fun openMapFromViewer(sourceEntryId: String, lat: Double, lon: Double) {
            val topEntry = navController.currentBackStackEntry
            if (topEntry == null || topEntry.id != sourceEntryId) return
            hiddenMediaByEntry.remove(sourceEntryId)
            if (topEntry.destination.hasRoute<MapRoute>()) {
                pendingScrollSignals[sourceEntryId]?.clear()
                viewerStack.remove(sourceEntryId)
                sessionHolder.clearViewerStore(sourceEntryId)
                pendingMapFocusSignalFor(sourceEntryId).request(lat, lon)
            } else {
                viewerStack.suspendForPush(sourceEntryId)
                navController.navigate(MapRoute(focusLat = lat, focusLon = lon))
            }
        }

        fun jumpToTimeline(mediaId: String) {
            val resolvedId = container.mediaRefreshCoordinator.resolveRedirect(mediaId) ?: mediaId
            sessionHolder.clearAllViewerStores()
            viewerStack.clear()
            hiddenMediaByEntry.clear()
            pendingScrollSignals.values.forEach(PendingScrollSignal::clear)
            pendingScrollSignals.clear()
            pendingMapFocusSignals.values.forEach(PendingMapFocusSignal::clear)
            pendingMapFocusSignals.clear()
            timelineViewModel.clearSelection()
            searchViewModel.clearSelection()
            mainViewModel.setAvatarMenuOpen(false)
            mainViewModel.onTabSelected(MainNavTab.PHOTOS)
            navController.popBackStack<MainRoute>(inclusive = false)
            pendingTimelineScrollMediaId = resolvedId
        }

        fun offerAlbumAdded(sourceEntryId: String, albumId: String, message: String) {
            coroutineScope.launch {
                undoSnackbarHostState.currentSnackbarData?.dismiss()
                val result = undoSnackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = "View",
                    duration = SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    openAlbumFromViewer(sourceEntryId, albumId)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { rootContainerSize = it },
        ) {
            NavHost(
                navController = navController,
                startDestination = MainRoute,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Start,
                        animationSpec = tween(NAV_TRANSITION_MS),
                    )
                },
                exitTransition = {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Start,
                        animationSpec = tween(NAV_TRANSITION_MS),
                        targetOffset = { it / 4 },
                    )
                },
                popEnterTransition = {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.End,
                        animationSpec = tween(NAV_TRANSITION_MS),
                        initialOffset = { it / 4 },
                    )
                },
                popExitTransition = {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.End,
                        animationSpec = tween(NAV_TRANSITION_MS),
                    )
                },
                predictivePopEnterTransition = { swipeEdge ->
                    val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) {
                        AnimatedContentTransitionScope.SlideDirection.Left
                    } else {
                        AnimatedContentTransitionScope.SlideDirection.Right
                    }
                    slideIntoContainer(
                        towards = direction,
                        animationSpec = tween(NAV_TRANSITION_MS),
                        initialOffset = { it / 4 },
                    )
                },
                predictivePopExitTransition = { swipeEdge ->
                    val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) {
                        AnimatedContentTransitionScope.SlideDirection.Left
                    } else {
                        AnimatedContentTransitionScope.SlideDirection.Right
                    }
                    slideOutOfContainer(
                        towards = direction,
                        animationSpec = tween(NAV_TRANSITION_MS),
                    )
                },
            ) {
                composable<MainRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val deviceFoldersUiState by deviceFoldersViewModel.uiState.collectAsState()
                    val albumsUiState by albumsViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val peopleUiState by peopleViewModel.uiState.collectAsState()
                    val activeMainLaunch = viewerStack[entryId]
                    val mainViewerSource = activeMainLaunch?.source
                    val isMainSearchViewer = mainViewerSource == ViewerSource.Search
                    val isMainExploreViewer = mainViewerSource == ViewerSource.Explore
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = activeMainLaunch,
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        projectionSourceOverride = when (mainViewerSource) {
                            ViewerSource.Search -> searchViewModel.projectionSource
                            ViewerSource.Explore -> exploreViewModel.projectionSource
                            else -> null
                        },
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { albumId -> openAlbumFromViewer(entryId, albumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { albumId ->
                            openAlbumFromViewer(entryId, albumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { albumId, message ->
                            offerAlbumAdded(entryId, albumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        MainScreen(
                            viewModel = mainViewModel,
                            timelineViewModel = timelineViewModel,
                            timelineListState = timelineListState,
                            searchViewModel = searchViewModel,
                            searchListState = searchListState,
                            exploreViewModel = exploreViewModel,
                            exploreListState = exploreListState,
                            deviceFolders = deviceFoldersUiState.folders,
                            albums = albumsUiState.albums,
                            isAutoBackupEnabled = deviceFoldersUiState.isAutoBackupEnabled,
                            hiddenTimelineMediaId = if (!isMainSearchViewer && !isMainExploreViewer) entryHiddenMediaId else null,
                            hiddenSearchMediaId = if (isMainSearchViewer) entryHiddenMediaId else null,
                            hiddenExploreMediaId = if (isMainExploreViewer) entryHiddenMediaId else null,
                            pendingScrollSignal = if (!isMainSearchViewer && !isMainExploreViewer) pendingScrollSignal else null,
                            searchPendingScrollSignal = if (isMainSearchViewer) pendingScrollSignal else null,
                            explorePendingScrollSignal = if (isMainExploreViewer) pendingScrollSignal else null,
                            pendingTimelineScrollMediaId = pendingTimelineScrollMediaId,
                            mainProjectionStateFlow = container.timelineProjectionStore.state,
                            onPendingTimelineScrollHandled = { pendingTimelineScrollMediaId = null },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Timeline,
                                )
                            },
                            onSearchMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Search,
                                )
                            },
                            onExploreMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Explore,
                                )
                            },
                            onOpenFolder = { bucketId ->
                                navController.navigate(DeviceFolderDetailRoute(bucketId))
                            },
                            onViewAllFoldersClick = {
                                navController.navigate(DeviceFoldersRoute)
                            },
                            onAlbumClick = { albumId ->
                                navController.navigate(AlbumDetailRoute(albumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onViewAllAlbumsClick = { navController.navigate(AlbumsRoute) },
                            onCreateAlbum = albumsViewModel::createAlbum,
                            onOpenBackupSettings = { navController.navigate(BackupSettingsRoute) },
                            onOpenFreeUpSpace = { navController.navigate(FreeUpSpaceRoute) },
                            onOpenMap = { navController.navigate(MapRoute()) },
                            onOpenCameras = { navController.navigate(CamerasRoute) },
                            onOpenBin = { navController.navigate(BinRoute) },
                            onFindSimilar = ::navigateToSimilarSearch,
                            onUndoAvailable = ::offerUndo,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            people = peopleUiState.carouselPeople,
                            peopleLoading = peopleUiState.isLoading || peopleUiState.isRefreshing,
                            peopleError = peopleUiState.errorMessage != null,
                            onPersonClick = { personId ->
                                navController.navigate(PersonDetailRoute(personId))
                            },
                            onViewAllPeopleClick = { navController.navigate(PeopleRoute) },
                            onRefreshPeople = peopleViewModel::refreshPeople,
                            onEnsurePeopleLoaded = peopleViewModel::ensureLoaded,
                            visitedPlaces = exploreRepository.visitedPlaces.collectAsState().value,
                            visitedPlacesLoading = visitedPlacesState.isLoading,
                            visitedPlacesError = visitedPlacesState.hasError,
                            onOpenLocation = { locationKey ->
                                navController.navigate(LocationDetailRoute(locationKey)) {
                                    launchSingleTop = true
                                }
                            },
                            onRefreshVisitedPlaces = { visitedPlacesState.load(force = true) },
                            onEnsureVisitedPlacesLoaded = { visitedPlacesState.load(force = false) },
                        )
                    }
                }
                composable<DeviceFoldersRoute> {
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val deviceFoldersUiState by deviceFoldersViewModel.uiState.collectAsState()
                    DeviceFoldersOverviewScreen(
                        uiState = deviceFoldersUiState,
                        baseUrl = mainUiState.serverUrl,
                        onBack = { navController.popBackStack() },
                        onFolderClick = { bucketId ->
                            navController.navigate(DeviceFolderDetailRoute(bucketId))
                        },
                        onSortSelected = deviceFoldersViewModel::setSort,
                        onToggleViewMode = deviceFoldersViewModel::toggleViewMode,
                        onOpenSearch = deviceFoldersViewModel::openSearch,
                        onSearchQueryChanged = deviceFoldersViewModel::onSearchQueryChanged,
                        onCloseSearch = deviceFoldersViewModel::closeSearch,
                    )
                }
                composable<AlbumsRoute> {
                    AlbumsOverviewScreen(
                        viewModel = albumsViewModel,
                        onBack = { navController.popBackStack() },
                        onAlbumClick = { albumId ->
                            navController.navigate(AlbumDetailRoute(albumId))
                        },
                        onAlbumCreated = ::openNewAlbum,
                    )
                }
                composable<DeviceFolderDetailRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val bucketId = backStackEntry.toRoute<DeviceFolderDetailRoute>().bucketId
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val detailViewModel: DeviceFolderDetailViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_folder_$bucketId",
                        factory = container.deviceFolderDetailViewModelFactory(bucketId),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { albumId -> openAlbumFromViewer(entryId, albumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { albumId ->
                            openAlbumFromViewer(entryId, albumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { albumId, message ->
                            offerAlbumAdded(entryId, albumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        DeviceFolderDetailScreen(
                            viewModel = detailViewModel,
                            baseUrl = mainUiState.serverUrl,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            isOnline = mainUiState.isOnline,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                            onOpenAlbum = { albumId ->
                                navController.navigate(AlbumDetailRoute(albumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.DeviceFolder(bucketId),
                                )
                            },
                        )
                    }
                }
                composable<AlbumDetailRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val route = backStackEntry.toRoute<AlbumDetailRoute>()
                    val albumId = route.albumId
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val isTopEntryViewerOpen by remember(currentTopEntryId, viewerStack) {
                        derivedStateOf { currentTopEntryId != null && currentTopEntryId in viewerStack }
                    }
                    val albumDetailViewModel: AlbumDetailViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_album_$albumId",
                        factory = container.albumDetailViewModelFactory(
                            albumId = albumId,
                            startEditingTitle = route.startEditingTitle,
                        ),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                    ) { isEntryViewerOpen, entryHiddenMediaId, pendingScrollSignal ->
                        AlbumDetailScreen(
                            viewModel = albumDetailViewModel,
                            albumId = albumId,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            isTopEntry = entryId == currentTopEntryId,
                            isViewerOpen = isEntryViewerOpen,
                            isTopEntryViewerOpen = isTopEntryViewerOpen,
                            skipStatusBarRestoreOnDispose = currentTopEntryId != null &&
                                currentTopEntryId != entryId &&
                                isTopEntryAlbumDetail,
                            onShowMessage = ::showSessionMessage,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                            onOpenAlbum = { targetAlbumId ->
                                if (targetAlbumId != albumId) {
                                    navController.navigate(AlbumDetailRoute(targetAlbumId))
                                }
                            },
                            onAlbumCreated = ::openNewAlbum,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Album(albumId),
                                )
                            },
                        )
                    }
                }
                composable<CamerasRoute> { backStackEntry ->
                    val camerasViewModel: CamerasViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_cameras",
                        factory = container.camerasViewModelFactory(),
                    )
                    CamerasOverviewScreen(
                        viewModel = camerasViewModel,
                        onBack = { navController.popBackStack() },
                        onCameraClick = { make, model ->
                            navController.navigate(CameraDetailRoute(make = make, model = model))
                        },
                    )
                }
                composable<CameraDetailRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val route = backStackEntry.toRoute<CameraDetailRoute>()
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val cameraDetailViewModel: CameraDetailViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_camera_${route.make.length}:${route.make}:${route.model}",
                        factory = container.cameraDetailViewModelFactory(
                            make = route.make,
                            model = route.model,
                        ),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        // No onOpenCamera here: the viewer's camera chip must not navigate to the
                        // camera page the viewer was already opened from.
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = cameraDetailViewModel.projectionSource,
                        allowJumpToTimeline = true,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        CameraDetailScreen(
                            viewModel = cameraDetailViewModel,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                            onOpenAlbum = { targetAlbumId ->
                                navController.navigate(AlbumDetailRoute(targetAlbumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Camera(route.make, route.model),
                                )
                            },
                        )
                    }
                }
                composable<BinRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val binViewModel: BinViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_bin",
                        factory = container.binViewModelFactory(),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = binViewModel.projectionSource,
                        allowJumpToTimeline = false,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        BinScreen(
                            viewModel = binViewModel,
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Bin,
                                )
                            },
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                        )
                    }
                }
                composable<BackupSettingsRoute> {
                    val backupSettingsViewModel: BackupSettingsViewModel = viewModel(
                        key = "${userKey}_backup_settings",
                        factory = container.backupSettingsViewModelFactory(),
                    )
                    BackupSettingsScreen(
                        viewModel = backupSettingsViewModel,
                        onBack = { navController.popBackStack() },
                        onOpenBackupOptions = { navController.navigate(BackupOptionsRoute) },
                        onOpenUploadActivity = { navController.navigate(UploadActivityRoute) },
                        onOpenFreeUpSpace = { navController.navigate(FreeUpSpaceRoute) },
                    )
                }
                composable<BackupOptionsRoute> {
                    val backupSettingsViewModel: BackupSettingsViewModel = viewModel(
                        key = "${userKey}_backup_options",
                        factory = container.backupSettingsViewModelFactory(),
                    )
                    BackupOptionsScreen(
                        viewModel = backupSettingsViewModel,
                        onBack = { navController.popBackStack() },
                        onOpenDeviceFolders = {
                            navController.navigate(BackupDeviceFoldersRoute)
                        },
                    )
                }
                composable<BackupDeviceFoldersRoute> { backStackEntry ->
                    val backupDeviceFoldersViewModel: BackupDeviceFoldersViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        factory = container.backupDeviceFoldersViewModelFactory(),
                    )
                    BackupDeviceFoldersScreen(
                        viewModel = backupDeviceFoldersViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<UploadActivityRoute> { backStackEntry ->
                    val uploadActivityViewModel: UploadActivityViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        factory = container.uploadActivityViewModelFactory(),
                    )
                    UploadActivityScreen(
                        viewModel = uploadActivityViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<PeopleRoute> {
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val peopleUiState by peopleViewModel.uiState.collectAsState()
                    val peopleEditState by peopleViewModel.editState.collectAsState()
                    PeopleOverviewScreen(
                        uiState = peopleUiState,
                        editState = peopleEditState,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        editActions = peopleEditActions,
                        messages = peopleViewModel.messages,
                        onBack = { navController.popBackStack() },
                        onPersonClick = { personId ->
                            navController.navigate(PersonDetailRoute(personId))
                        },
                        onRenameClick = peopleViewModel::onRequestRename,
                        onAccessibilityMerge = { personId ->
                            peopleViewModel.onAccessibilityMerge(personId, mainUiState.isOnline)
                        },
                        onRefresh = peopleViewModel::refreshPeople,
                        onEnsureLoaded = peopleViewModel::ensureLoaded,
                        canStartDrag = { peopleViewModel.canStartDrag(mainUiState.isOnline) },
                        onDragBlocked = { peopleViewModel.notifyDragBlocked(mainUiState.isOnline) },
                        onPersonDropped = peopleViewModel::onPersonDropped,
                    )
                }
                composable<PersonDetailRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val personId = backStackEntry.toRoute<PersonDetailRoute>().personId
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val personDetailViewModel: PersonDetailViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_person_$personId",
                        factory = container.personDetailViewModelFactory(personId),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { targetPersonId -> openPersonFromViewer(entryId, targetPersonId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = personDetailViewModel.projectionSource,
                        allowJumpToTimeline = true,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        PersonDetailScreen(
                            viewModel = personDetailViewModel,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                            onOpenAlbum = { targetAlbumId ->
                                navController.navigate(AlbumDetailRoute(targetAlbumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onBack = { navController.popBackStack() },
                            onRedirectToPerson = { survivorId ->
                                if (navController.currentBackStackEntry?.id != entryId) {
                                    return@PersonDetailScreen
                                }
                                clearEntryViewerState(entryId)
                                // Pop only this back stack entry; popUpTo(destination.id) would
                                // drop every stacked PersonDetailRoute underneath.
                                navController.popBackStack()
                                val newTop = navController.currentBackStackEntry
                                val alreadyOnSurvivor =
                                    newTop?.destination?.hasRoute<PersonDetailRoute>() == true &&
                                        newTop.toRoute<PersonDetailRoute>().personId == survivorId
                                if (!alreadyOnSurvivor) {
                                    navController.navigate(PersonDetailRoute(survivorId))
                                }
                            },
                            onNavigateToPeople = {
                                if (navController.currentBackStackEntry?.id != entryId) {
                                    return@PersonDetailScreen
                                }
                                clearEntryViewerState(entryId)
                                navController.popBackStack()
                                if (navController.currentBackStackEntry?.destination?.hasRoute<PeopleRoute>() != true) {
                                    navController.navigate(PeopleRoute)
                                }
                            },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Person(personId),
                                )
                            },
                        )
                    }
                }
                composable<LocationDetailRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val route = backStackEntry.toRoute<LocationDetailRoute>()
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val locationDetailViewModel: LocationDetailViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_location_$entryId",
                        factory = container.locationDetailViewModelFactory(route.locationKey),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = locationDetailViewModel.projectionSource,
                        allowJumpToTimeline = true,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        LocationDetailScreen(
                            viewModel = locationDetailViewModel,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                            onOpenAlbum = { targetAlbumId ->
                                navController.navigate(AlbumDetailRoute(targetAlbumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onOpenLocation = { targetKey ->
                                if (targetKey != route.locationKey &&
                                    navController.currentBackStackEntry?.id == entryId
                                ) {
                                    navController.navigate(LocationDetailRoute(targetKey))
                                }
                            },
                            onOpenMap = { bounds ->
                                if (navController.currentBackStackEntry?.id == entryId) {
                                    navController.navigate(
                                        MapRoute(
                                            focusWest = bounds.west,
                                            focusSouth = bounds.south,
                                            focusEast = bounds.east,
                                            focusNorth = bounds.north,
                                        ),
                                    )
                                }
                            },
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Location(route.locationKey),
                                )
                            },
                        )
                    }
                }
                composable<SimilarSearchRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val route = backStackEntry.toRoute<SimilarSearchRoute>()
                    val seedIds = remember(route.mediaItemIds) {
                        route.mediaItemIds.split(',').filter(String::isNotBlank)
                    }
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val similarSearchViewModel: SearchViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_similar_$entryId",
                        factory = container.searchViewModelFactory(initialSimilarIds = seedIds),
                    )
                    val similarListState = rememberTimelineLazyListState()
                    val similarSelectionState = similarSearchViewModel.selection.state.collectAsState()
                    val isSimilarSelectionMode by remember(similarSelectionState) {
                        derivedStateOf { similarSelectionState.value.isSelectionMode }
                    }
                    val similarStatusBarHeight = WindowInsets.statusBarsIgnoringVisibility
                        .asPaddingValues()
                        .calculateTopPadding()
                    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val similarBottomInset = if (isSimilarSelectionMode) {
                        SelectionBottomSheetPeekHeight + navBarBottom
                    } else {
                        navBarBottom
                    }
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = similarSearchViewModel.projectionSource,
                        allowJumpToTimeline = true,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        val similarUiState by similarSearchViewModel.uiState.collectAsState()
                        val similarLayout by rememberUpdatedState(similarUiState.layout)
                        LaunchedEffect(pendingScrollSignal, similarUiState.isLoading) {
                            if (similarUiState.isLoading) return@LaunchedEffect
                            pendingScrollSignal.requests.collect { mediaId ->
                                similarListState.scrollToMediaIfNeeded(
                                    mediaId = mediaId,
                                    layout = similarLayout,
                                )
                                pendingScrollSignal.clear()
                            }
                        }
                        SearchScreen(
                            viewModel = similarSearchViewModel,
                            listState = similarListState,
                            statusBarHeight = similarStatusBarHeight,
                            bottomInset = similarBottomInset,
                            selectionState = similarSelectionState,
                            isSelectionMode = isSimilarSelectionMode,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            snackbarHostState = undoSnackbarHostState,
                            hiddenMediaId = entryHiddenMediaId,
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Search,
                                )
                            },
                            onOpenAlbum = { targetAlbumId ->
                                navController.navigate(AlbumDetailRoute(targetAlbumId))
                            },
                            onOpenPerson = { personId ->
                                navController.navigate(PersonDetailRoute(personId))
                            },
                            onOpenLocation = { locationKey ->
                                navController.navigate(LocationDetailRoute(locationKey)) {
                                    launchSingleTop = true
                                }
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onUndoAvailable = ::offerUndo,
                            onFindSimilar = ::navigateToSimilarSearch,
                        )
                    }
                }
                composable<MapRoute> { backStackEntry ->
                    val entryId = backStackEntry.id
                    val route = backStackEntry.toRoute<MapRoute>()
                    val mainUiState by mainViewModel.uiState.collectAsState()
                    val albumPickerState by albumPickerViewModel.uiState.collectAsState()
                    val focusBounds = remember(
                        route.focusWest,
                        route.focusSouth,
                        route.focusEast,
                        route.focusNorth,
                    ) {
                        val west = route.focusWest
                        val south = route.focusSouth
                        val east = route.focusEast
                        val north = route.focusNorth
                        if (west != null && south != null && east != null && north != null) {
                            MapBounds(west = west, south = south, east = east, north = north)
                        } else {
                            null
                        }
                    }
                    val mapViewModel: MapViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        key = "${userKey}_map_$entryId",
                        factory = container.mapViewModelFactory(
                            focusLat = route.focusLat,
                            focusLon = route.focusLon,
                            focusBounds = focusBounds,
                        ),
                    )
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollSignal = pendingScrollSignalFor(entryId),
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = user.id,
                        userKey = userKey,
                        baseUrl = mainUiState.serverUrl,
                        isOnline = mainUiState.isOnline,
                        containerSize = rootContainerSize,
                        deleteScope = coroutineScope,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onHiddenMediaChanged = { mediaId ->
                            if (mediaId != null) {
                                hiddenMediaByEntry[entryId] = mediaId
                            } else {
                                hiddenMediaByEntry.remove(entryId)
                            }
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack.updateActiveMediaId(entryId, activeId)
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry.remove(entryId)
                            viewerStack.remove(entryId)
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenPerson = { personId -> openPersonFromViewer(entryId, personId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onOpenCamera = { make, model ->
                            openCameraFromViewer(entryId, make, model)
                        },
                        onOpenMap = { lat, lon -> openMapFromViewer(entryId, lat, lon) },
                        onFindSimilar = { cloudIds ->
                            openFindSimilarFromViewer(entryId, cloudIds)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                        onJumpToTimeline = ::jumpToTimeline,
                        projectionSourceOverride = mapViewModel.projectionSource,
                        allowJumpToTimeline = true,
                    ) { _, entryHiddenMediaId, pendingScrollSignal ->
                        MapScreen(
                            viewModel = mapViewModel,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollSignal = pendingScrollSignal,
                            pendingFocusSignal = pendingMapFocusSignalFor(entryId),
                            onBack = { navController.popBackStack() },
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Map,
                                )
                            },
                            onUndoAvailable = ::offerUndo,
                            onOpenAlbum = { targetAlbumId ->
                                navController.navigate(AlbumDetailRoute(targetAlbumId))
                            },
                            onAlbumCreated = ::openNewAlbum,
                            onFindSimilar = ::navigateToSimilarSearch,
                        )
                    }
                }
                composable<FreeUpSpaceRoute> { backStackEntry ->
                    val freeUpSpaceViewModel: FreeUpSpaceViewModel = viewModel(
                        viewModelStoreOwner = backStackEntry,
                        factory = container.freeUpSpaceViewModelFactory(),
                    )
                    FreeUpSpaceScreen(
                        viewModel = freeUpSpaceViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }

            SnackbarHost(
                hostState = undoSnackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 140.dp, start = 16.dp, end = 16.dp),
            )
        }
    }
}

private const val NAV_TRANSITION_MS = 300

/**
 * The full back stack, including entries whose viewer is suspended under a pushed route.
 * Navigation 2.10 only exposes it as a `@RestrictTo` API; [NavController.visibleEntries] would drop
 * suspended entries and clear their viewer state.
 */
@Suppress("RestrictedApi")
private fun NavController.viewerPruneEntries(): StateFlow<List<NavBackStackEntry>> = currentBackStack

/**
 * Hosts a viewer-capable destination alongside its own [TimelineTileBoundsRegistry] and per-entry
 * [SessionMediaViewer], so outward navigation suspends the viewer inside its NavBackStackEntry
 * and predictive back reveals it together with its underlying grid.
 */
@Composable
private fun ViewerHost(
    entryId: String,
    isTopEntry: Boolean,
    viewerLaunch: ViewerLaunchRequest?,
    hiddenMediaId: String?,
    pendingScrollSignal: PendingScrollSignal,
    container: AppContainer,
    sessionHolder: SessionViewModelStoreHolder,
    userId: Int,
    userKey: String,
    baseUrl: String,
    isOnline: Boolean,
    containerSize: IntSize,
    deleteScope: CoroutineScope,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onHiddenMediaChanged: (String?) -> Unit,
    onActiveMediaChanged: (String) -> Unit,
    onDismissFinished: () -> Unit,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenPerson: (personId: String) -> Unit,
    onOpenNewAlbum: (albumId: String) -> Unit,
    onAlbumAdded: (albumId: String, message: String) -> Unit,
    onJumpToTimeline: (mediaId: String) -> Unit,
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
    projectionSourceOverride: TimelineProjectionSource? = null,
    allowJumpToTimeline: Boolean = true,
    content: @Composable (
        isViewerOpen: Boolean,
        hiddenMediaId: String?,
        pendingScrollSignal: PendingScrollSignal,
    ) -> Unit,
) {
    val boundsRegistry = remember(entryId) { TimelineTileBoundsRegistry() }
    var opaqueViewerCheck by remember(entryId) { mutableStateOf<(() -> Boolean)?>(null) }
    val isViewerOpen = viewerLaunch != null

    CompositionLocalProvider(LocalTimelineTileBoundsRegistry provides boundsRegistry) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (opaqueViewerCheck?.invoke() != true) {
                            drawContent()
                        }
                    }
                    .then(
                        if (isViewerOpen) {
                            Modifier
                                .semantics { hideFromAccessibility() }
                                .focusProperties { canFocus = false }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                content(isViewerOpen, hiddenMediaId, pendingScrollSignal)
            }

            if (viewerLaunch != null) {
                key(entryId) {
                    SessionMediaViewer(
                        entryId = entryId,
                        isTopEntry = isTopEntry,
                        container = container,
                        sessionHolder = sessionHolder,
                        userId = userId,
                        userKey = userKey,
                        viewerMediaId = viewerLaunch.mediaId,
                        source = viewerLaunch.source,
                        animateOnAppear = viewerLaunch.animateOnAppear,
                        baseUrl = baseUrl,
                        isOnline = isOnline,
                        openSourceRect = viewerLaunch.sourceRect,
                        openSourceCorners = viewerLaunch.sourceCorners,
                        containerSize = containerSize,
                        deleteScope = deleteScope,
                        onHiddenMediaChanged = onHiddenMediaChanged,
                        onPreSyncScroll = pendingScrollSignal::request,
                        onActiveMediaChanged = onActiveMediaChanged,
                        onDismissFinished = onDismissFinished,
                        onUndoAvailable = onUndoAvailable,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onOpenAlbum = onOpenAlbum,
                        onOpenPerson = onOpenPerson,
                        onOpenNewAlbum = onOpenNewAlbum,
                        onOpenCamera = onOpenCamera,
                        onOpenMap = onOpenMap,
                        onFindSimilar = onFindSimilar,
                        onAlbumAdded = onAlbumAdded,
                        onRegisterOpaqueCheck = { check -> opaqueViewerCheck = check },
                        onJumpToTimeline = onJumpToTimeline,
                        projectionSourceOverride = projectionSourceOverride,
                        allowJumpToTimeline = allowJumpToTimeline,
                    )
                }
            }
        }
    }
}

/**
 * The item the viewer was opened from, plus the timeline tile it flew out of. The bounds only
 * describe this composition's tiles, so only the entry id, media id, and source are saved: after
 * configuration changes or process death the viewer reopens directly without replaying a fade-in.
 */
internal data class ViewerLaunchRequest(
    val mediaId: String,
    val sourceRect: Rect? = null,
    val sourceCorners: TileCornerRadii = TileCornerRadii.Zero,
    val source: ViewerSource = ViewerSource.Timeline,
    val animateOnAppear: Boolean = true,
)

@Stable
internal class ViewerStackState(
    initialEntries: Map<String, ViewerLaunchRequest> = emptyMap(),
) {
    private val requests = mutableStateMapOf<String, ViewerLaunchRequest>().apply {
        putAll(initialEntries)
    }
    private val latestMediaIds = HashMap<String, String>(initialEntries.size).apply {
        initialEntries.forEach { (entryId, req) -> put(entryId, req.mediaId) }
    }

    operator fun get(entryId: String): ViewerLaunchRequest? = requests[entryId]

    operator fun contains(entryId: String): Boolean = entryId in requests

    fun open(
        entryId: String,
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
        source: ViewerSource,
    ) {
        if (entryId !in requests) {
            latestMediaIds[entryId] = mediaId
            requests[entryId] = ViewerLaunchRequest(
                mediaId = mediaId,
                sourceRect = sourceRect,
                sourceCorners = sourceCorners,
                source = source,
                animateOnAppear = true,
            )
        }
    }

    fun updateActiveMediaId(entryId: String, activeId: String) {
        latestMediaIds[entryId] = activeId
    }

    fun suspendForPush(entryId: String) {
        val current = requests[entryId] ?: return
        val latestId = latestMediaIds[entryId] ?: current.mediaId
        requests[entryId] = current.copy(
            mediaId = latestId,
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            animateOnAppear = false,
        )
    }

    fun remove(entryId: String) {
        latestMediaIds.remove(entryId)
        requests.remove(entryId)
    }

    fun clear() {
        latestMediaIds.clear()
        requests.clear()
    }

    fun prune(activeIds: Set<String>) {
        val idsToRemove = requests.keys.filter { it !in activeIds }
        for (id in idsToRemove) {
            requests.remove(id)
            latestMediaIds.remove(id)
        }
    }

    fun redirectMedia(oldId: String, resolvedNewId: String) {
        latestMediaIds.replaceAll { _, id -> if (id == oldId) resolvedNewId else id }
        val matchingEntries = requests.entries
            .filter { (_, req) -> req.mediaId == oldId }
            .map { it.key to it.value }
        for ((entryId, req) in matchingEntries) {
            requests[entryId] = req.copy(mediaId = resolvedNewId)
        }
    }

    fun encodeForSave(): List<String> = ArrayList<String>(requests.size * 3).apply {
        requests.forEach { (entryId, request) ->
            add(entryId)
            add(latestMediaIds[entryId] ?: request.mediaId)
            add(request.source.encode())
        }
    }

    companion object {
        val Saver: Saver<ViewerStackState, List<String>> = Saver(
            save = { it.encodeForSave() },
            restore = { saved ->
                val restored = buildMap {
                    var i = 0
                    while (i + 2 < saved.size) {
                        val entryId = saved[i]
                        val mediaId = saved[i + 1]
                        val source = decodeViewerSource(saved[i + 2])
                        if (source != null) {
                            put(
                                entryId,
                                ViewerLaunchRequest(
                                    mediaId = mediaId,
                                    source = source,
                                    animateOnAppear = false,
                                ),
                            )
                        }
                        i += 3
                    }
                }
                ViewerStackState(restored)
            },
        )
    }
}

internal fun ViewerSource.encode(): String = when (this) {
    ViewerSource.Timeline -> "timeline"
    is ViewerSource.DeviceFolder -> "folder:$bucketId"
    is ViewerSource.Album -> "album:$albumId"
    is ViewerSource.Camera -> "camera:${make.length}:$make:$model"
    ViewerSource.Bin -> "bin"
    is ViewerSource.Person -> "person:$personId"
    is ViewerSource.Location -> "location:$locationKey"
    ViewerSource.Search -> "search"
    ViewerSource.Map -> "map"
    ViewerSource.Explore -> "explore"
}

internal fun decodeViewerSource(encoded: String): ViewerSource? = when {
    encoded == "timeline" -> ViewerSource.Timeline
    encoded.startsWith("folder:") -> ViewerSource.DeviceFolder(encoded.removePrefix("folder:"))
    encoded.startsWith("album:") -> ViewerSource.Album(encoded.removePrefix("album:"))
    encoded.startsWith("camera:") -> decodeCameraSource(encoded.removePrefix("camera:"))
    encoded == "bin" -> ViewerSource.Bin
    encoded.startsWith("person:") -> encoded.removePrefix("person:").takeIf { it.isNotBlank() }?.let(ViewerSource::Person)
    encoded.startsWith("location:") -> encoded.removePrefix("location:").takeIf { it.isNotBlank() }?.let(ViewerSource::Location)
    encoded == "search" || encoded == "map" || encoded == "explore" -> null
    else -> null
}

private fun decodeCameraSource(payload: String): ViewerSource.Camera? {
    val sep = payload.indexOf(':')
    if (sep <= 0) return null
    val makeLen = payload.substring(0, sep).toIntOrNull() ?: return null
    val modelSep = sep + 1 + makeLen
    if (makeLen < 0 || payload.length <= modelSep || payload[modelSep] != ':') return null
    return ViewerSource.Camera(
        make = payload.substring(sep + 1, modelSep),
        model = payload.substring(modelSep + 1),
    )
}

/** Each NavBackStackEntry gets its own viewer store so multi-hop stacks keep independent state. */
@Composable
private fun SessionMediaViewer(
    entryId: String,
    isTopEntry: Boolean,
    container: AppContainer,
    sessionHolder: SessionViewModelStoreHolder,
    userId: Int,
    userKey: String,
    viewerMediaId: String,
    source: ViewerSource,
    animateOnAppear: Boolean,
    baseUrl: String,
    isOnline: Boolean,
    openSourceRect: Rect?,
    openSourceCorners: TileCornerRadii,
    containerSize: IntSize,
    deleteScope: CoroutineScope,
    onHiddenMediaChanged: (String?) -> Unit,
    onPreSyncScroll: (mediaId: String) -> Unit,
    onActiveMediaChanged: (String) -> Unit,
    onDismissFinished: () -> Unit,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenPerson: (personId: String) -> Unit,
    onOpenNewAlbum: (albumId: String) -> Unit,
    onAlbumAdded: (albumId: String, message: String) -> Unit,
    onRegisterOpaqueCheck: ((() -> Boolean)?) -> Unit,
    onJumpToTimeline: (mediaId: String) -> Unit,
    onOpenCamera: ((make: String, model: String) -> Unit)? = null,
    onOpenMap: ((latitude: Double, longitude: Double) -> Unit)? = null,
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
    projectionSourceOverride: TimelineProjectionSource? = null,
    allowJumpToTimeline: Boolean = true,
) {
    val viewerOwner = remember(userId, entryId, sessionHolder) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore =
                sessionHolder.viewerStoreForEntry(userId, entryId)
        }
    }
    val effectiveAllowJump =
        allowJumpToTimeline && source != ViewerSource.Timeline && source != ViewerSource.Bin
    val viewerViewModel: MediaViewerViewModel = viewModel(
        viewModelStoreOwner = viewerOwner,
        key = "${userKey}_viewer_$entryId",
        factory = container.mediaViewerViewModelFactory(
            initialMediaId = viewerMediaId,
            source = source,
            projectionSourceOverride = projectionSourceOverride,
            allowJumpToTimeline = effectiveAllowJump,
        ),
    )

    MediaViewerScreen(
        viewModel = viewerViewModel,
        okHttpClient = container.okHttpClient,
        baseUrl = baseUrl,
        motionPhotoCache = container.motionPhotoCache,
        isOnline = isOnline,
        openSourceRect = openSourceRect,
        openSourceCorners = openSourceCorners,
        containerSize = containerSize,
        onHiddenTimelineMediaChanged = onHiddenMediaChanged,
        onPreSyncScroll = onPreSyncScroll,
        onDismissFinished = onDismissFinished,
        entryId = entryId,
        isTopEntry = isTopEntry,
        animateOnAppear = animateOnAppear,
        onActiveMediaChanged = onActiveMediaChanged,
        onUndoAvailable = onUndoAvailable,
        deleteScope = deleteScope,
        albumPickerState = albumPickerState,
        albumPickerActions = albumPickerActions,
        onOpenAlbum = onOpenAlbum,
        onOpenPerson = onOpenPerson,
        onOpenNewAlbum = onOpenNewAlbum,
        onOpenCamera = onOpenCamera.takeIf { source != ViewerSource.Bin },
        onOpenMap = onOpenMap.takeIf { source != ViewerSource.Bin },
        onFindSimilar = onFindSimilar.takeIf { source != ViewerSource.Bin },
        onAlbumAdded = onAlbumAdded,
        onRegisterOpaqueCheck = onRegisterOpaqueCheck,
        onJumpToTimeline = onJumpToTimeline,
    )
}

/** Isolates visited-places load/error state from the root [AuthenticatedSession] recomposition scope. */
@Stable
private class VisitedPlacesLoadState(
    private val exploreRepository: ExploreRepository,
    private val scope: CoroutineScope,
) {
    private var activeLoads by mutableIntStateOf(0)
    val isLoading: Boolean get() = activeLoads > 0
    var hasError by mutableStateOf(false)
        private set

    fun load(force: Boolean) {
        if (isLoading && !force) return
        activeLoads++
        hasError = false
        scope.launch {
            try {
                exploreRepository.ensureVisitedPlacesLoaded(force = force).onFailure { error ->
                    if (error is CancellationException) throw error
                    hasError = true
                }
            } finally {
                activeLoads = (activeLoads - 1).coerceAtLeast(0)
            }
        }
    }
}
