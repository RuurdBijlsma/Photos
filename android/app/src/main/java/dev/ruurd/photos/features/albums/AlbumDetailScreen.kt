package dev.ruurd.photos.features.albums

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.launch

private val AlbumDetailTopBarHeight = 64.dp
private val AlbumDetailStatusScrimTail = 30.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlbumDetailScreen(
    viewModel: AlbumDetailViewModel,
    albumId: String,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollMediaId: String? = null,
    onPendingScrollHandled: () -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val reorderState by viewModel.reorderState.collectAsState()
    val collaboratorSheetState by viewModel.collaboratorSheetState.collectAsState()
    val libraryProjectionState by viewModel.libraryProjectionState.collectAsState()
    val selectionState = viewModel.selection.state.collectAsState()
    val isSelectionMode by remember(selectionState) {
        derivedStateOf { selectionState.value.isSelectionMode }
    }

    val listState = rememberTimelineLazyListState()
    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val currentOnPendingScrollHandled by rememberUpdatedState(onPendingScrollHandled)
    val currentOnShowMessage by rememberUpdatedState(onShowMessage)
    val currentOnBack by rememberUpdatedState(onBack)

    var showCollaborators by rememberSaveable { mutableStateOf(false) }
    var showAddMedia by rememberSaveable { mutableStateOf(false) }
    var showEditAlbum by rememberSaveable { mutableStateOf(false) }
    var showCoverPicker by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirmation by rememberSaveable { mutableStateOf(false) }

    val album = uiState.album
    val listContentPadding = PaddingValues(
        top = statusBarHeight + AlbumDetailTopBarHeight + 4.dp,
        bottom = navBarBottom + if (isSelectionMode) SelectionBottomSheetPeekHeight else 0.dp,
    )
    val reorderContentPadding = PaddingValues(
        top = statusBarHeight + AlbumDetailTopBarHeight + 4.dp,
        bottom = navBarBottom,
    )
    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        onOfflineRefresh = viewModel::refresh,
    )

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is AlbumDetailEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)

                is AlbumDetailEvent.NavigateBack -> {
                    event.message?.let(currentOnShowMessage)
                    currentOnBack()
                }
            }
        }
    }

    LaunchedEffect(pendingScrollMediaId, uiState.layout, uiState.isLoading) {
        val mediaId = pendingScrollMediaId ?: return@LaunchedEffect
        if (uiState.isLoading) return@LaunchedEffect
        if (listState.scrollToMediaIfNeeded(
                mediaId = mediaId,
                layout = uiState.layout,
                leadingItemCount = ALBUM_DETAIL_LEADING_ITEM_COUNT,
            )
        ) {
            currentOnPendingScrollHandled()
        }
    }

    BackHandler(enabled = reorderState.isReordering || isSelectionMode) {
        if (reorderState.isReordering) {
            viewModel.cancelReorder()
        } else {
            viewModel.clearSelection()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (reorderState.isReordering) {
            AlbumReorderGrid(
                items = reorderState.draftItems,
                excludedPendingCount = reorderState.excludedPendingCount,
                baseUrl = uiState.serverUrl,
                contentPadding = reorderContentPadding,
                onMoveItem = viewModel::moveReorderItem,
            )
        } else {
            JustifiedMediaGrid(
                layout = uiState.layout,
                listState = listState,
                baseUrl = uiState.serverUrl,
                isLoading = uiState.isLoading,
                imageRevisions = imageRevisions,
                uploadStates = uploadStates,
                onViewportChanged = viewModel::onViewportChanged,
                onMediaClick = onMediaClick,
                contentPadding = listContentPadding,
                topBarHeight = AlbumDetailTopBarHeight,
                topBarVisible = !isSelectionMode,
                isSyncing = uiState.isRefreshing,
                hiddenMediaId = hiddenMediaId,
                pullToRefreshState = pullToRefreshState,
                leadingContent = {
                    album?.let {
                        AlbumDetailHeader(
                            album = it,
                            collaborators = uiState.collaborators,
                            serverItemCount = uiState.serverItemCount,
                            baseUrl = uiState.serverUrl,
                            isOnline = uiState.isOnline,
                            isOfflineNotice = uiState.isOfflineNotice,
                            onOpenPeople = { showCollaborators = true },
                            onAddMedia = {
                                viewModel.ensureLibraryLoadedForPicker()
                                showAddMedia = true
                            },
                            onChangeSort = viewModel::changeSortMode,
                            onReorder = viewModel::enterReorderMode,
                            onCopyPublicLink = {
                                val link = publicAlbumLink(uiState.serverUrl, it.id)
                                if (link != null) {
                                    clipboard.setText(AnnotatedString(link))
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Public album link copied.")
                                    }
                                } else {
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar("Server address is unavailable.")
                                    }
                                }
                            },
                        )
                    }
                },
                emptyContent = {
                    if (album == null) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = if (uiState.isOnline) {
                                    "Couldn't load this album."
                                } else {
                                    "Offline — this album isn't cached on your device."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (uiState.isOnline) {
                                OutlinedButton(onClick = viewModel::refresh) {
                                    Text("Retry")
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "This album has no items yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                selection = selectionState,
                isSelectionMode = isSelectionMode,
                onSelectionStart = viewModel::startSelection,
                onSelectionExtend = viewModel::extendSelectionTo,
                onToggleSelection = viewModel::toggleSelection,
                modifier = Modifier.fillMaxSize(),
            )
        }

        AlbumStatusBarScrim(
            statusBarHeight = statusBarHeight,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        AnimatedVisibility(
            visible = !isSelectionMode && !reorderState.isReordering,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            AlbumDetailTopBar(
                title = album?.name ?: "Album",
                hasAlbum = album != null,
                isRefreshing = uiState.isRefreshing,
                isOnline = uiState.isOnline,
                isOwner = album?.isOwner == true,
                canEdit = album?.canEdit == true,
                isPublic = album?.isPublic == true,
                canReorder = (album?.canEdit == true) && uiState.serverItemCount >= 2,
                onBack = onBack,
                onRefresh = viewModel::refresh,
                onEdit = { showEditAlbum = true },
                onChangeCover = { showCoverPicker = true },
                onTogglePublic = { album?.let { viewModel.togglePublic(!it.isPublic) } },
                onCopyPublicLink = {
                    album?.let {
                        val link = publicAlbumLink(uiState.serverUrl, it.id)
                        if (link != null) {
                            clipboard.setText(AnnotatedString(link))
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Public album link copied.")
                            }
                        } else {
                            coroutineScope.launch {
                                snackbarHostState.showSnackbar("Server address is unavailable.")
                            }
                        }
                    }
                },
                onPeople = { showCollaborators = true },
                onAddMedia = {
                    viewModel.ensureLibraryLoadedForPicker()
                    showAddMedia = true
                },
                onReorder = viewModel::enterReorderMode,
                onDelete = { showDeleteConfirmation = true },
                onLeave = { showCollaborators = true },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (reorderState.isReordering) {
            AlbumReorderTopBar(
                statusBarHeight = statusBarHeight,
                isSaving = reorderState.isSaving,
                onCancel = viewModel::cancelReorder,
                onSave = viewModel::saveReorder,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        if (isSelectionMode && album != null) {
            SelectionChrome(
                selection = selectionState,
                summary = viewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                onShare = viewModel::shareSelection,
                onBackUp = viewModel::backUpSelection,
                onDelete = viewModel::deleteSelection,
                isOnline = uiState.isOnline,
                onUndoAvailable = onUndoAvailable,
                onSelectAll = viewModel::selectAll,
                onClear = viewModel::clearSelection,
                onRemoveFromAlbum = if (album.canEdit) {
                    viewModel::removeSelectedFromAlbum
                } else {
                    null
                },
                isRemovingFromAlbum = uiState.isRemovingFromAlbum,
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (isSelectionMode) SelectionBottomSheetPeekHeight + 4.dp else 4.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
        )
    }

    if (showAddMedia && album?.canEdit == true) {
        val existingMediaIds = remember(uiState.hydratedItems) {
            uiState.hydratedItems.map { it.id }.toImmutableSet()
        }
        val existingCloudIds = remember(uiState.hydratedItems) {
            uiState.hydratedItems.mapNotNull { it.cloudId }.toImmutableSet()
        }
        AddMediaToAlbumSheet(
            projectionState = libraryProjectionState,
            existingMediaIds = existingMediaIds,
            existingCloudIds = existingCloudIds,
            baseUrl = uiState.serverUrl,
            isOnline = uiState.isOnline,
            onDismiss = { showAddMedia = false },
            onAddSelected = viewModel::addMediaToAlbum,
        )
    }

    if (showCollaborators && album != null) {
        CollaboratorSheet(
            isOwner = album.isOwner,
            currentUserId = uiState.currentUserId,
            isOnline = uiState.isOnline,
            baseUrl = uiState.serverUrl,
            collaborators = uiState.collaborators,
            sheetState = collaboratorSheetState,
            onDismiss = { showCollaborators = false },
            onLoadCandidates = viewModel::loadCandidateUsers,
            onAddCollaborator = viewModel::addCollaborator,
            onUpdateRole = viewModel::updateCollaboratorRole,
            onRemoveCollaborator = viewModel::removeCollaborator,
        )
    }

    if (showEditAlbum && album?.isOwner == true) {
        EditAlbumDialog(
            initialName = album.name,
            initialDescription = album.description,
            onDismiss = { showEditAlbum = false },
            onSave = viewModel::updateAlbumDetails,
        )
    }

    if (showCoverPicker && album?.isOwner == true) {
        val candidates = remember(uiState.hydratedItems, uiState.pendingMediaIds) {
            uiState.hydratedItems.filter {
                it.cloudId != null && it.id !in uiState.pendingMediaIds
            }.toImmutableList()
        }
        AlbumCoverPickerSheet(
            candidates = candidates,
            currentThumbnailId = album.thumbnailId,
            baseUrl = uiState.serverUrl,
            onDismiss = { showCoverPicker = false },
            onSelectCover = viewModel::setCover,
        )
    }

    if (showDeleteConfirmation && album?.isOwner == true) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text("Delete album?") },
            text = {
                Text("The album will be deleted. Photos and videos will remain in your library.")
            },
            confirmButton = {
                TextButton(
                    enabled = uiState.isOnline,
                    onClick = {
                        showDeleteConfirmation = false
                        viewModel.deleteAlbum()
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AlbumDetailTopBar(
    title: String,
    hasAlbum: Boolean,
    isRefreshing: Boolean,
    isOnline: Boolean,
    isOwner: Boolean,
    canEdit: Boolean,
    isPublic: Boolean,
    canReorder: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onChangeCover: () -> Unit,
    onTogglePublic: () -> Unit,
    onCopyPublicLink: () -> Unit,
    onPeople: () -> Unit,
    onAddMedia: () -> Unit,
    onReorder: () -> Unit,
    onDelete: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    TopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        },
        actions = {
            IconButton(onClick = onRefresh, enabled = isOnline && !isRefreshing) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh album")
            }
            if (hasAlbum) {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Album options")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (isOwner) {
                            DropdownMenuItem(
                                text = { Text("Edit title & description") },
                                leadingIcon = {
                                    Icon(Icons.Default.Edit, contentDescription = null)
                                },
                                enabled = isOnline,
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Change cover") },
                                enabled = isOnline,
                                onClick = {
                                    menuExpanded = false
                                    onChangeCover()
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isPublic) {
                                            "Disable public link"
                                        } else {
                                            "Enable public link"
                                        },
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Public, contentDescription = null)
                                },
                                enabled = isOnline,
                                onClick = {
                                    menuExpanded = false
                                    onTogglePublic()
                                },
                            )
                            if (isPublic) {
                                DropdownMenuItem(
                                    text = { Text("Copy share link") },
                                    leadingIcon = {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onCopyPublicLink()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Add photos") },
                                leadingIcon = {
                                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onAddMedia()
                                },
                            )
                            if (canReorder) {
                                DropdownMenuItem(
                                    text = { Text("Reorder items") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.DragIndicator,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onReorder()
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Manage people") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Group, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onPeople()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete album") },
                                leadingIcon = {
                                    Icon(Icons.Default.Delete, contentDescription = null)
                                },
                                enabled = isOnline,
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        } else {
                            if (canEdit) {
                                DropdownMenuItem(
                                    text = { Text("Add photos") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.AddPhotoAlternate,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onAddMedia()
                                    },
                                )
                                if (canReorder) {
                                    DropdownMenuItem(
                                        text = { Text("Reorder items") },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.DragIndicator,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onReorder()
                                        },
                                    )
                                }
                            }
                            DropdownMenuItem(
                                text = { Text("People") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Group, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onPeople()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Leave album") },
                                enabled = isOnline,
                                onClick = {
                                    menuExpanded = false
                                    onLeave()
                                },
                            )
                        }
                    }
                }
            }
        },
        windowInsets = WindowInsets.statusBarsIgnoringVisibility,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
        ),
        modifier = modifier,
    )
}

@Composable
private fun AlbumDetailHeader(
    album: AlbumSummary,
    collaborators: List<AlbumCollaboratorInfo>,
    serverItemCount: Int,
    baseUrl: String,
    isOnline: Boolean,
    isOfflineNotice: Boolean,
    onOpenPeople: () -> Unit,
    onAddMedia: () -> Unit,
    onChangeSort: (AlbumSort) -> Unit,
    onReorder: () -> Unit,
    onCopyPublicLink: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = album.name,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        album.description?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val count = album.effectiveMediaCount
            Text(
                text = "$count ${if (count == 1) "item" else "items"}",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            formatAlbumDateRange(album.earliestTimestampMs, album.latestTimestampMs)?.let {
                Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (album.pendingCount > 0) {
            Text(
                text = "${album.pendingCount} uploading ${
                    if (album.pendingCount == 1) "item" else "items"
                }",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (isOfflineNotice || !isOnline) {
            AlbumInlineNotice(
                text = "Offline — showing the cached album.",
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (album.isOwner || collaborators.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onOpenPeople)
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                collaborators.take(4).forEach { collaborator ->
                    CollaboratorAvatar(
                        name = collaborator.name,
                        avatarId = collaborator.avatarId,
                        baseUrl = baseUrl,
                        size = 30.dp,
                    )
                }
                Icon(
                    imageVector = Icons.Outlined.Group,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = when {
                        album.isOwner && collaborators.isEmpty() -> "Share / collaborators"
                        collaborators.size == 1 -> "1 collaborator"
                        else -> "${collaborators.size} people"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (album.isPublic) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onCopyPublicLink),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Public,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Public link",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy public link",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }

        if (album.canEdit) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onAddMedia) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add photos")
                }
                AlbumSortMenu(sortMode = album.sortMode, onSortSelected = onChangeSort)
                if (serverItemCount >= 2) {
                    OutlinedButton(onClick = onReorder) {
                        Icon(Icons.Outlined.DragIndicator, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Reorder")
                    }
                }
            }
        }

        if (album.userRole != null && !album.isOwner) {
            Text(
                text = "Shared with you",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AlbumSortMenu(
    sortMode: AlbumSort,
    onSortSelected: (AlbumSort) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text("Sort: ${sortMode.displayLabel()}", maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            AlbumSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.displayLabel()) },
                    trailingIcon = if (option == sortMode) {
                        { Icon(Icons.Default.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSortSelected(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun AlbumReorderTopBar(
    statusBarHeight: Dp,
    isSaving: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = statusBarHeight)
            .height(AlbumDetailTopBarHeight)
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.97f))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onCancel, enabled = !isSaving) { Text("Cancel") }
        Text(
            text = "Reorder album",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Button(onClick = onSave, enabled = !isSaving) {
            Text(if (isSaving) "Saving…" else "Save")
        }
    }
}

@Composable
private fun AlbumInlineNotice(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun AlbumStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val background = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + AlbumDetailStatusScrimTail)
            .background(
                Brush.verticalGradient(
                    0f to background.copy(alpha = 0.96f),
                    0.64f to background.copy(alpha = 0.55f),
                    1f to Color.Transparent,
                ),
            ),
    )
}

private fun publicAlbumLink(baseUrl: String, albumId: String): String? {
    val base = baseUrl.trim().trimEnd('/')
    if (base.isBlank()) return null
    return "$base/album/$albumId"
}

private const val ALBUM_DETAIL_LEADING_ITEM_COUNT = 1
