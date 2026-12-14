package dev.ruurd.photos.features.main

import android.app.Activity
import androidx.activity.BackEventCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import dev.ruurd.photos.core.navigation.DeviceFolderDetailRoute
import dev.ruurd.photos.core.navigation.DeviceFoldersRoute
import dev.ruurd.photos.core.navigation.FreeUpSpaceRoute
import dev.ruurd.photos.core.navigation.MainRoute
import dev.ruurd.photos.core.navigation.UploadActivityRoute
import dev.ruurd.photos.core.navigation.ViewerSource
import dev.ruurd.photos.di.AppContainer
import dev.ruurd.photos.domain.model.User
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
import dev.ruurd.photos.features.folders.DeviceFolderDetailScreen
import dev.ruurd.photos.features.folders.DeviceFolderDetailViewModel
import dev.ruurd.photos.features.folders.DeviceFoldersOverviewScreen
import dev.ruurd.photos.features.folders.DeviceFoldersViewModel
import dev.ruurd.photos.features.timeline.TimelineViewModel
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.features.viewer.MediaViewerScreen
import dev.ruurd.photos.features.viewer.MediaViewerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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

        val navController = rememberNavController()
        val timelineListState = rememberTimelineLazyListState()
        val timelineUiState by timelineViewModel.uiState.collectAsState()
        val mainUiState by mainViewModel.uiState.collectAsState()
        val deviceFoldersUiState by deviceFoldersViewModel.uiState.collectAsState()
        val albumsUiState by albumsViewModel.uiState.collectAsState()
        val albumPickerState by albumPickerViewModel.uiState.collectAsState()
        val albumPickerActions = rememberAlbumPickerActions(albumPickerViewModel)
        val currentLayout by rememberUpdatedState(timelineUiState.layout)
        val coroutineScope = rememberCoroutineScope()
        val undoSnackbarHostState = remember { SnackbarHostState() }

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
        var viewerStack by rememberSaveable(user.id, stateSaver = ViewerLaunchStackSaver) {
            mutableStateOf<Map<String, ViewerLaunchRequest>>(emptyMap())
        }
        var hiddenMediaByEntry by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        var pendingScrollByEntry by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

        val currentBackStackEntry by navController.currentBackStackEntryAsState()
        val currentTopEntryId = currentBackStackEntry?.id
        val isTopEntryViewerOpen = currentTopEntryId != null && currentTopEntryId in viewerStack
        val isTopEntryAlbumDetail =
            currentBackStackEntry?.destination?.hasRoute<AlbumDetailRoute>() == true

        LaunchedEffect(navController, sessionHolder) {
            navController.currentBackStack.collect { entries ->
                // Ignore the initial empty emission before NavHost attaches its restored graph.
                if (entries.isEmpty()) return@collect
                val activeIds = entries.mapTo(HashSet(entries.size)) { it.id }
                sessionHolder.pruneViewerStores(activeIds)
                viewerStack = viewerStack.filterKeys { it in activeIds }
                hiddenMediaByEntry = hiddenMediaByEntry.filterKeys { it in activeIds }
                pendingScrollByEntry = pendingScrollByEntry.filterKeys { it in activeIds }
            }
        }

        LaunchedEffect(container) {
            container.mediaRefreshCoordinator.redirectedMediaIds.collect { (oldId, newId) ->
                if (oldId == newId) return@collect
                val resolvedNewId = container.mediaRefreshCoordinator.resolveRedirect(newId) ?: newId
                viewerStack = viewerStack.mapValues { (_, req) ->
                    if (req.mediaId == oldId) req.copy(mediaId = resolvedNewId) else req
                }
                pendingScrollByEntry = pendingScrollByEntry.mapValues { (_, id) ->
                    if (id == oldId) resolvedNewId else id
                }
            }
        }

        fun syncTimelineToMedia(mediaId: String) {
            coroutineScope.launch {
                timelineListState.scrollToMediaIfNeeded(mediaId, currentLayout)
            }
        }

        fun openViewer(
            entryId: String,
            mediaId: String,
            sourceRect: Rect?,
            sourceCorners: TileCornerRadii,
            source: ViewerSource,
        ) {
            if (entryId !in viewerStack) {
                viewerStack = viewerStack + (
                    entryId to ViewerLaunchRequest(
                        mediaId = mediaId,
                        sourceRect = sourceRect,
                        sourceCorners = sourceCorners,
                        source = source,
                        animateOnAppear = true,
                    )
                )
            }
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
            hiddenMediaByEntry = hiddenMediaByEntry - sourceEntryId
            if (alreadyOnAlbum) {
                pendingScrollByEntry = pendingScrollByEntry - sourceEntryId
                viewerStack = viewerStack - sourceEntryId
                sessionHolder.clearViewerStore(sourceEntryId)
            } else {
                viewerStack[sourceEntryId]?.let { currentLaunch ->
                    viewerStack = viewerStack + (
                        sourceEntryId to currentLaunch.copy(
                            sourceRect = null,
                            sourceCorners = TileCornerRadii.Zero,
                            animateOnAppear = false,
                        )
                    )
                }
                navController.navigate(
                    AlbumDetailRoute(albumId = albumId, startEditingTitle = startEditingTitle),
                )
            }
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
                    ViewerHost(
                        entryId = entryId,
                        isTopEntry = entryId == currentTopEntryId,
                        viewerLaunch = viewerStack[entryId],
                        hiddenMediaId = hiddenMediaByEntry[entryId],
                        pendingScrollMediaId = pendingScrollByEntry[entryId],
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
                            hiddenMediaByEntry = if (mediaId != null) {
                                hiddenMediaByEntry + (entryId to mediaId)
                            } else {
                                hiddenMediaByEntry - entryId
                            }
                        },
                        onPreSyncScroll = { mediaId -> syncTimelineToMedia(mediaId) },
                        onActiveMediaChanged = { activeId ->
                            viewerStack[entryId]?.let { current ->
                                if (current.mediaId != activeId) {
                                    viewerStack = viewerStack + (
                                        entryId to current.copy(mediaId = activeId)
                                    )
                                }
                            }
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry = hiddenMediaByEntry - entryId
                            pendingScrollByEntry = pendingScrollByEntry - entryId
                            viewerStack = viewerStack - entryId
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { albumId -> openAlbumFromViewer(entryId, albumId) },
                        onOpenNewAlbum = { albumId ->
                            openAlbumFromViewer(entryId, albumId, startEditingTitle = true)
                        },
                        onAlbumAdded = { albumId, message ->
                            offerAlbumAdded(entryId, albumId, message)
                        },
                    ) { _, entryHiddenMediaId, _ ->
                        MainScreen(
                            viewModel = mainViewModel,
                            timelineViewModel = timelineViewModel,
                            timelineListState = timelineListState,
                            deviceFolders = deviceFoldersUiState.folders,
                            albums = albumsUiState.albums,
                            isAutoBackupEnabled = deviceFoldersUiState.isAutoBackupEnabled,
                            hiddenTimelineMediaId = entryHiddenMediaId,
                            onMediaClick = { mediaId, sourceRect, sourceCorners ->
                                openViewer(
                                    entryId,
                                    mediaId,
                                    sourceRect,
                                    sourceCorners,
                                    ViewerSource.Timeline,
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
                            onUndoAvailable = ::offerUndo,
                            albumPickerState = albumPickerState,
                            albumPickerActions = albumPickerActions,
                        )
                    }
                }
                composable<DeviceFoldersRoute> {
                    DeviceFoldersOverviewScreen(
                        uiState = deviceFoldersUiState,
                        baseUrl = mainUiState.serverUrl,
                        onBack = { navController.popBackStack() },
                        onFolderClick = { bucketId ->
                            navController.navigate(DeviceFolderDetailRoute(bucketId))
                        },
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
                        pendingScrollMediaId = pendingScrollByEntry[entryId],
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
                            hiddenMediaByEntry = if (mediaId != null) {
                                hiddenMediaByEntry + (entryId to mediaId)
                            } else {
                                hiddenMediaByEntry - entryId
                            }
                        },
                        onPreSyncScroll = { mediaId ->
                            pendingScrollByEntry = pendingScrollByEntry + (entryId to mediaId)
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack[entryId]?.let { current ->
                                if (current.mediaId != activeId) {
                                    viewerStack = viewerStack + (
                                        entryId to current.copy(mediaId = activeId)
                                    )
                                }
                            }
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry = hiddenMediaByEntry - entryId
                            pendingScrollByEntry = pendingScrollByEntry - entryId
                            viewerStack = viewerStack - entryId
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { albumId -> openAlbumFromViewer(entryId, albumId) },
                        onOpenNewAlbum = { albumId ->
                            openAlbumFromViewer(entryId, albumId, startEditingTitle = true)
                        },
                        onAlbumAdded = { albumId, message ->
                            offerAlbumAdded(entryId, albumId, message)
                        },
                    ) { _, entryHiddenMediaId, entryPendingScrollMediaId ->
                        DeviceFolderDetailScreen(
                            viewModel = detailViewModel,
                            baseUrl = mainUiState.serverUrl,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollMediaId = entryPendingScrollMediaId,
                            onPendingScrollHandled = {
                                pendingScrollByEntry = pendingScrollByEntry - entryId
                            },
                            isOnline = mainUiState.isOnline,
                            onUndoAvailable = ::offerUndo,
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
                        pendingScrollMediaId = pendingScrollByEntry[entryId],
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
                            hiddenMediaByEntry = if (mediaId != null) {
                                hiddenMediaByEntry + (entryId to mediaId)
                            } else {
                                hiddenMediaByEntry - entryId
                            }
                        },
                        onPreSyncScroll = { mediaId ->
                            pendingScrollByEntry = pendingScrollByEntry + (entryId to mediaId)
                        },
                        onActiveMediaChanged = { activeId ->
                            viewerStack[entryId]?.let { current ->
                                if (current.mediaId != activeId) {
                                    viewerStack = viewerStack + (
                                        entryId to current.copy(mediaId = activeId)
                                    )
                                }
                            }
                        },
                        onDismissFinished = {
                            hiddenMediaByEntry = hiddenMediaByEntry - entryId
                            pendingScrollByEntry = pendingScrollByEntry - entryId
                            viewerStack = viewerStack - entryId
                            sessionHolder.clearViewerStore(entryId)
                        },
                        onUndoAvailable = ::offerUndo,
                        onOpenAlbum = { targetAlbumId -> openAlbumFromViewer(entryId, targetAlbumId) },
                        onOpenNewAlbum = { targetAlbumId ->
                            openAlbumFromViewer(entryId, targetAlbumId, startEditingTitle = true)
                        },
                        onAlbumAdded = { targetAlbumId, message ->
                            offerAlbumAdded(entryId, targetAlbumId, message)
                        },
                    ) { isEntryViewerOpen, entryHiddenMediaId, entryPendingScrollMediaId ->
                        AlbumDetailScreen(
                            viewModel = albumDetailViewModel,
                            albumId = albumId,
                            hiddenMediaId = entryHiddenMediaId,
                            pendingScrollMediaId = entryPendingScrollMediaId,
                            onPendingScrollHandled = {
                                pendingScrollByEntry = pendingScrollByEntry - entryId
                            },
                            isViewerOpen = isEntryViewerOpen,
                            isTopEntryViewerOpen = isTopEntryViewerOpen,
                            skipStatusBarRestoreOnDispose = currentTopEntryId != null &&
                                currentTopEntryId != entryId &&
                                isTopEntryAlbumDetail,
                            onShowMessage = ::showSessionMessage,
                            onUndoAvailable = ::offerUndo,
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
    pendingScrollMediaId: String?,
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
    onPreSyncScroll: (mediaId: String) -> Unit,
    onActiveMediaChanged: (String) -> Unit,
    onDismissFinished: () -> Unit,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenNewAlbum: (albumId: String) -> Unit,
    onAlbumAdded: (albumId: String, message: String) -> Unit,
    content: @Composable (
        isViewerOpen: Boolean,
        hiddenMediaId: String?,
        pendingScrollMediaId: String?,
    ) -> Unit,
) {
    val boundsRegistry = remember(entryId) { TimelineTileBoundsRegistry() }
    val isViewerOpen = viewerLaunch != null

    CompositionLocalProvider(LocalTimelineTileBoundsRegistry provides boundsRegistry) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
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
                content(isViewerOpen, hiddenMediaId, pendingScrollMediaId)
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
                        onPreSyncScroll = onPreSyncScroll,
                        onActiveMediaChanged = onActiveMediaChanged,
                        onDismissFinished = onDismissFinished,
                        onUndoAvailable = onUndoAvailable,
                        albumPickerState = albumPickerState,
                        albumPickerActions = albumPickerActions,
                        onOpenAlbum = onOpenAlbum,
                        onOpenNewAlbum = onOpenNewAlbum,
                        onAlbumAdded = onAlbumAdded,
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
private data class ViewerLaunchRequest(
    val mediaId: String,
    val sourceRect: Rect? = null,
    val sourceCorners: TileCornerRadii = TileCornerRadii.Zero,
    val source: ViewerSource = ViewerSource.Timeline,
    val animateOnAppear: Boolean = true,
)

private val ViewerLaunchStackSaver: Saver<Map<String, ViewerLaunchRequest>, List<String>> = Saver(
    save = { stack ->
        ArrayList<String>(stack.size * 3).apply {
            stack.forEach { (entryId, request) ->
                add(entryId)
                add(request.mediaId)
                add(request.source.encode())
            }
        }
    },
    restore = { saved ->
        buildMap {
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
    },
)

private fun ViewerSource.encode(): String = when (this) {
    ViewerSource.Timeline -> "timeline"
    is ViewerSource.DeviceFolder -> "folder:$bucketId"
    is ViewerSource.Album -> "album:$albumId"
}

private fun decodeViewerSource(encoded: String): ViewerSource? = when {
    encoded == "timeline" -> ViewerSource.Timeline
    encoded.startsWith("folder:") -> ViewerSource.DeviceFolder(encoded.removePrefix("folder:"))
    encoded.startsWith("album:") -> ViewerSource.Album(encoded.removePrefix("album:"))
    else -> null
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
    onOpenNewAlbum: (albumId: String) -> Unit,
    onAlbumAdded: (albumId: String, message: String) -> Unit,
) {
    val viewerOwner = remember(userId, entryId, sessionHolder) {
        object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore =
                sessionHolder.viewerStoreForEntry(userId, entryId)
        }
    }
    val viewerViewModel: MediaViewerViewModel = viewModel(
        viewModelStoreOwner = viewerOwner,
        key = "${userKey}_viewer_$entryId",
        factory = container.mediaViewerViewModelFactory(viewerMediaId, source),
    )

    MediaViewerScreen(
        viewModel = viewerViewModel,
        okHttpClient = container.okHttpClient,
        baseUrl = baseUrl,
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
        onOpenNewAlbum = onOpenNewAlbum,
        onAlbumAdded = onAlbumAdded,
    )
}
