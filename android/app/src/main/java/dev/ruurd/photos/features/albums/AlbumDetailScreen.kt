package dev.ruurd.photos.features.albums

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import dev.ruurd.photos.features.timeline.components.SelectionBottomSheetPeekHeight
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import dev.ruurd.photos.features.timeline.components.rememberTimelineLazyListState
import dev.ruurd.photos.features.timeline.components.scrollToMediaIfNeeded
import dev.ruurd.photos.ui.theme.GoogleSansFlexTitleFontFamily
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val AlbumDetailTopBarHeight = 64.dp
private val AlbumActionPillHeight = 64.dp
private val AlbumActionPillBottomGap = 16.dp
private val AlbumDetailStatusScrimTail = 24.dp
private val AlbumOverlayColor = Color.Black.copy(alpha = 0.45f)

/** height / width of the cover hero, roughly matching a portrait photo crop. */
private const val ALBUM_HERO_ASPECT_RATIO = 0.78f
private const val ALBUM_HERO_MAX_VIEWPORT_FRACTION = 0.62f
private const val ALBUM_HERO_THUMB_HEIGHT_PX = 1440

/** Title size/weight ramp: at or below the short length it is biggest and boldest, at or above the long length smallest and lightest. */
private const val ALBUM_TITLE_SHORT_CHARS = 4f
private const val ALBUM_TITLE_LONG_CHARS = 18f
private const val ALBUM_TITLE_SHORT_SP = 104f
private const val ALBUM_TITLE_LONG_SP = 76f
private const val ALBUM_TITLE_LINE_HEIGHT_RATIO = 1.0f

private fun albumTitleStyle(name: String, compactHero: Boolean = false): TextStyle {
    val ramp =
        (
            (name.trim().length - ALBUM_TITLE_SHORT_CHARS) /
                (ALBUM_TITLE_LONG_CHARS - ALBUM_TITLE_SHORT_CHARS)
            ).coerceIn(0f, 1f)
    val baseSize = ALBUM_TITLE_SHORT_SP + (ALBUM_TITLE_LONG_SP - ALBUM_TITLE_SHORT_SP) * ramp
    val fontSize = if (compactHero) baseSize * 0.65f else baseSize
    return TextStyle(
        fontFamily = GoogleSansFlexTitleFontFamily,
        fontWeight = FontWeight((700 - 350 * ramp).roundToInt()),
        fontSize = fontSize.sp,
        lineHeight = (fontSize * ALBUM_TITLE_LINE_HEIGHT_RATIO).sp,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlbumDetailScreen(
    viewModel: AlbumDetailViewModel,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    albumId: String,
    onBack: () -> Unit,
    onMediaClick: (mediaId: String, sourceRect: Rect?, sourceCorners: TileCornerRadii) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    pendingScrollSignal: PendingScrollSignal? = null,
    isTopEntry: Boolean = true,
    isViewerOpen: Boolean = false,
    isTopEntryViewerOpen: Boolean = false,
    skipStatusBarRestoreOnDispose: Boolean = false,
    onShowMessage: (String) -> Unit = {},
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit = {},
    onOpenAlbum: (albumId: String) -> Unit = {},
    onAlbumCreated: (albumId: String) -> Unit = {},
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val titleEditState by viewModel.titleEditState.collectAsState()
    val reorderState by viewModel.reorderState.collectAsState()
    val collaboratorSheetState by viewModel.collaboratorSheetState.collectAsState()
    val libraryProjectionState by viewModel.libraryProjectionState.collectAsState()
    val isChangingSort by viewModel.isChangingSort.collectAsState()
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
    val collaboratorSnackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val currentOnShowMessage by rememberUpdatedState(onShowMessage)
    val currentOnBack by rememberUpdatedState(onBack)

    var showCollaborators by rememberSaveable { mutableStateOf(false) }
    var showAddPeopleMode by rememberSaveable { mutableStateOf(false) }
    var showAddMedia by rememberSaveable { mutableStateOf(false) }
    var showEditDescription by rememberSaveable { mutableStateOf(false) }
    var showCoverPicker by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirmation by rememberSaveable { mutableStateOf(false) }
    var showPublicizeConfirmation by rememberSaveable { mutableStateOf(false) }

    val currentShowCollaborators by rememberUpdatedState(showCollaborators)

    val album = uiState.album
    val isEditingTitle = titleEditState.isEditing && !isSelectionMode && !reorderState.isReordering
    val canSaveTitle = titleEditState.draftTitle.trim().isNotEmpty() && !titleEditState.isSaving
    val canShareLink = album?.isOwner == true
    val canAddPhotos = album?.canEdit == true
    val canReorder = album?.canEdit == true && uiState.serverItemCount >= 2
    val showActionPill = !isSelectionMode && !reorderState.isReordering && !isEditingTitle &&
        (canShareLink || canAddPhotos || canReorder)
    val listContentPadding = PaddingValues(
        // The cover hero draws under the status bar, so the list itself starts at the top edge.
        top = 0.dp,
        bottom = navBarBottom + when {
            isSelectionMode -> SelectionBottomSheetPeekHeight
            showActionPill -> AlbumActionPillHeight + AlbumActionPillBottomGap + 12.dp
            else -> 0.dp
        },
    )
    val reorderContentPadding = PaddingValues(
        top = statusBarHeight + AlbumDetailTopBarHeight + 4.dp,
        bottom = navBarBottom,
    )
    // No pull-to-refresh here: translating the list would expose the theme background as a black
    // bar above the full-bleed cover. Refresh lives in the overflow menu instead.
    val isHeroScrolledAway by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }

    val window = LocalActivity.current?.window
    val isDarkTheme = isSystemInDarkTheme()
    val hasHeroBehindStatusBar = album != null &&
        !isHeroScrolledAway &&
        !reorderState.isReordering

    val currentIsViewerOpen by rememberUpdatedState(isViewerOpen)
    val currentIsTopEntryViewerOpen by rememberUpdatedState(isTopEntryViewerOpen)
    val currentSkipStatusBarRestoreOnDispose by rememberUpdatedState(skipStatusBarRestoreOnDispose)

    LaunchedEffect(
        window,
        isDarkTheme,
        hasHeroBehindStatusBar,
        isTopEntry,
        isViewerOpen,
        isTopEntryViewerOpen,
    ) {
        if (window != null && isTopEntry && !isViewerOpen && !isTopEntryViewerOpen) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !isDarkTheme && !hasHeroBehindStatusBar
        }
    }

    DisposableEffect(window, isDarkTheme) {
        onDispose {
            if (window != null &&
                !currentIsViewerOpen &&
                !currentIsTopEntryViewerOpen &&
                !currentSkipStatusBarRestoreOnDispose
            ) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !isDarkTheme
            }
        }
    }

    LaunchedEffect(showCollaborators) {
        if (!showCollaborators) {
            collaboratorSnackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is AlbumDetailEvent.ShowMessage -> {
                    val hostState = if (currentShowCollaborators) {
                        collaboratorSnackbarHostState
                    } else {
                        snackbarHostState
                    }
                    // showSnackbar suspends until the snackbar is dismissed; launching it keeps
                    // NavigateBack/ShareLink events flowing while a message is on screen.
                    coroutineScope.launch { hostState.showSnackbar(event.message) }
                }

                is AlbumDetailEvent.NavigateBack -> {
                    event.message?.let(currentOnShowMessage)
                    currentOnBack()
                }

                AlbumDetailEvent.ConfirmSharePublicLink -> showPublicizeConfirmation = true

                is AlbumDetailEvent.ShareLink -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, event.url)
                        putExtra(Intent.EXTRA_SUBJECT, event.title)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, null))
                }
            }
        }
    }

    if (pendingScrollSignal != null) {
        val latestLayout by rememberUpdatedState(uiState.layout)
        LaunchedEffect(pendingScrollSignal, uiState.isLoading) {
            if (uiState.isLoading) return@LaunchedEffect
            pendingScrollSignal.requests.collect { mediaId ->
                listState.scrollToMediaIfNeeded(
                    mediaId = mediaId,
                    layout = latestLayout,
                    leadingItemCount = ALBUM_DETAIL_LEADING_ITEM_COUNT,
                )
                pendingScrollSignal.clear()
            }
        }
    }

    BackHandler(enabled = reorderState.isReordering || isEditingTitle || isSelectionMode) {
        when {
            reorderState.isReordering -> viewModel.cancelReorder()

            isEditingTitle -> {
                focusManager.clearFocus()
                keyboardController?.hide()
                viewModel.cancelTitleEdit()
            }

            else -> viewModel.clearSelection()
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
                gridScale = uiState.layout.gridScale,
                onGridScaleChange = viewModel::previewGridScale,
                onGridScaleCommit = viewModel::commitGridScale,
                contentPadding = listContentPadding,
                topBarHeight = AlbumDetailTopBarHeight,
                topBarVisible = !isSelectionMode,
                datePillTopPadding = statusBarHeight + AlbumDetailTopBarHeight,
                isSyncing = uiState.isRefreshing,
                isOnline = uiState.isOnline,
                hiddenMediaId = hiddenMediaId,
                leadingContent = {
                    if (isEditingTitle) {
                        AlbumTitleEditorHeader(
                            album = album,
                            baseUrl = uiState.serverUrl,
                            titleEditState = titleEditState,
                            statusBarHeight = statusBarHeight,
                            isOnline = uiState.isOnline,
                            isOfflineNotice = uiState.isOfflineNotice,
                            onTitleChanged = viewModel::onTitleDraftChanged,
                            onSubmit = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                viewModel.submitTitleEdit()
                            },
                        )
                    } else {
                        album?.let {
                            AlbumHeroHeader(
                                album = it,
                                collaborators = uiState.collaborators,
                                baseUrl = uiState.serverUrl,
                                statusBarHeight = statusBarHeight,
                                isOnline = uiState.isOnline,
                                isOfflineNotice = uiState.isOfflineNotice,
                                onTitleClick = viewModel::startTitleEdit,
                                onOpenPeople = {
                                    showAddPeopleMode = false
                                    showCollaborators = true
                                },
                                onAddPeople = {
                                    showAddPeopleMode = true
                                    showCollaborators = true
                                },
                            )
                        }
                    }
                },
                emptyContent = {
                    if (album == null && !isEditingTitle) {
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
                    } else if (
                        album != null &&
                        !uiState.isOnline &&
                        uiState.hydratedItems.isEmpty() &&
                        album.mediaCount > 0
                    ) {
                        Text(
                            text = "Connect to the internet to load this album's items.",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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

        if (isHeroScrolledAway || reorderState.isReordering || (isEditingTitle && album == null)) {
            AlbumTopScrim(
                statusBarHeight = statusBarHeight,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        AnimatedVisibility(
            visible = !isSelectionMode && !reorderState.isReordering,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            AlbumTopBar(
                album = album,
                statusBarHeight = statusBarHeight,
                isOnline = uiState.isOnline,
                isRefreshing = uiState.isRefreshing,
                isChangingSort = isChangingSort,
                isEditingTitle = isEditingTitle,
                canSaveTitle = canSaveTitle,
                isSavingTitle = titleEditState.isSaving,
                onBack = onBack,
                onSaveTitle = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.submitTitleEdit()
                },
                onCancelTitleEdit = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.cancelTitleEdit()
                },
                onRefresh = viewModel::refresh,
                onSortSelected = viewModel::changeSortMode,
                onEditDescription = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    showEditDescription = true
                },
                onChangeCover = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    showCoverPicker = true
                },
                onTogglePublic = { album?.let { viewModel.togglePublic(!it.isPublic) } },
                onDelete = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    showDeleteConfirmation = true
                },
                onLeave = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    showAddPeopleMode = false
                    showCollaborators = true
                },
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

        if (showActionPill) {
            AlbumActionPill(
                showShare = canShareLink,
                showAddPhotos = canAddPhotos,
                showReorder = canReorder,
                onShare = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.sharePublicLink()
                },
                onAddPhotos = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.ensureLibraryLoadedForPicker()
                    showAddMedia = true
                },
                onReorder = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.enterReorderMode()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(bottom = AlbumActionPillBottomGap),
            )
        }

        if (isSelectionMode && album != null) {
            SelectionChrome(
                selection = selectionState,
                summary = viewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                albumPickerState = albumPickerState,
                albumPickerActions = albumPickerActions,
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
                onFindSimilar = onFindSimilar?.let { callback ->
                    {
                        val cloudIds = viewModel.selectedAnalyzedCloudIds()
                        if (cloudIds.isNotEmpty()) {
                            viewModel.clearSelection()
                            callback(cloudIds)
                        }
                    }
                },
                onOpenAlbum = onOpenAlbum,
                onAlbumCreated = onAlbumCreated,
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(
                    bottom = when {
                        isSelectionMode -> SelectionBottomSheetPeekHeight + 4.dp
                        showActionPill -> AlbumActionPillHeight + AlbumActionPillBottomGap + 12.dp
                        else -> 4.dp
                    },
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
            startInAddMode = showAddPeopleMode && album.isOwner,
            snackbarHostState = collaboratorSnackbarHostState,
            onDismiss = {
                showCollaborators = false
                showAddPeopleMode = false
            },
            onLoadCandidates = viewModel::loadCandidateUsers,
            onAddCollaborator = viewModel::addCollaborator,
            onUpdateRole = viewModel::updateCollaboratorRole,
            onRemoveCollaborator = viewModel::removeCollaborator,
        )
    }

    if (showEditDescription && album?.isOwner == true) {
        EditAlbumDescriptionDialog(
            initialDescription = album.description,
            onDismiss = { showEditDescription = false },
            onSave = viewModel::updateAlbumDescription,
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

    if (showPublicizeConfirmation) {
        AlertDialog(
            onDismissRequest = { showPublicizeConfirmation = false },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text("Make album public?") },
            text = {
                Text("Anyone with the link will be able to view this album. You'll get the link to share.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPublicizeConfirmation = false
                        viewModel.sharePublicLink(confirmedMakePublic = true)
                    },
                ) {
                    Text("Make public and share")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPublicizeConfirmation = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun AlbumTitleEditorHeader(
    album: AlbumSummary?,
    baseUrl: String,
    titleEditState: AlbumTitleEditUiState,
    statusBarHeight: Dp,
    isOnline: Boolean,
    isOfflineNotice: Boolean,
    onTitleChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(
            TextFieldValue(
                text = titleEditState.draftTitle,
                selection = TextRange(titleEditState.draftTitle.length),
            ),
        )
    }

    LaunchedEffect(titleEditState.draftTitle) {
        if (titleEditState.draftTitle != textFieldValue.text) {
            textFieldValue = TextFieldValue(
                text = titleEditState.draftTitle,
                selection = TextRange(titleEditState.draftTitle.length),
            )
        }
    }

    LaunchedEffect(album != null) {
        withFrameNanos { }
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    val titleInputStyle = MaterialTheme.typography.headlineMedium.copy(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.SemiBold,
    )

    Column(modifier = modifier.fillMaxWidth()) {
        if (album != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(
                        RoundedCornerShape(
                            bottomStart = PhotosRadii.Card,
                            bottomEnd = PhotosRadii.Card,
                        ),
                    ),
            ) {
                AlbumCoverImage(
                    album = album,
                    baseUrl = baseUrl,
                    heightPx = ALBUM_HERO_THUMB_HEIGHT_PX,
                    placeholderIconSize = 64.dp,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.55f),
                                0.45f to Color.Black.copy(alpha = 0.35f),
                                1f to Color.Black.copy(alpha = 0.72f),
                            ),
                        ),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 24.dp,
                            end = 24.dp,
                            top = statusBarHeight + AlbumDetailTopBarHeight + 8.dp,
                            bottom = 16.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = textFieldValue,
                        onValueChange = { next ->
                            textFieldValue = next
                            onTitleChanged(next.text)
                        },
                        placeholder = {
                            Text(
                                text = "Add a title",
                                style = titleInputStyle,
                                color = Color.White.copy(alpha = 0.7f),
                            )
                        },
                        textStyle = titleInputStyle.copy(color = Color.White),
                        singleLine = true,
                        enabled = !titleEditState.isSaving,
                        isError = titleEditState.errorMessage != null,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            disabledTextColor = Color.White.copy(alpha = 0.7f),
                            cursorColor = Color.White,
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.65f),
                            focusedContainerColor = Color.Black.copy(alpha = 0.22f),
                            unfocusedContainerColor = Color.Black.copy(alpha = 0.16f),
                            disabledContainerColor = Color.Black.copy(alpha = 0.16f),
                            focusedPlaceholderColor = Color.White.copy(alpha = 0.7f),
                            unfocusedPlaceholderColor = Color.White.copy(alpha = 0.7f),
                        ),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (titleEditState.draftTitle.trim().isNotEmpty()) {
                                    onSubmit()
                                }
                            },
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                    )
                    formatAlbumDateRange(album.earliestTimestampMs, album.latestTimestampMs)?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.9f),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            val hasDetails = titleEditState.errorMessage != null ||
                album.description?.isNotBlank() == true ||
                album.pendingCount > 0 ||
                isOfflineNotice ||
                !isOnline
            if (hasDetails) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    titleEditState.errorMessage?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    album.description?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
                            text = "Offline — connect to the internet to save changes.",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = statusBarHeight + AlbumDetailTopBarHeight + 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = textFieldValue,
                    onValueChange = { next ->
                        textFieldValue = next
                        onTitleChanged(next.text)
                    },
                    placeholder = {
                        Text(
                            text = "Add a title",
                            style = titleInputStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    textStyle = titleInputStyle.copy(color = MaterialTheme.colorScheme.onBackground),
                    singleLine = true,
                    enabled = !titleEditState.isSaving,
                    isError = titleEditState.errorMessage != null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (titleEditState.draftTitle.trim().isNotEmpty()) {
                                onSubmit()
                            }
                        },
                    ),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .focusRequester(focusRequester),
                )

                titleEditState.errorMessage?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }

                if (isOfflineNotice || !isOnline) {
                    AlbumInlineNotice(
                        text = "Offline — connect to the internet to save changes.",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumHeroHeader(
    album: AlbumSummary,
    collaborators: ImmutableList<AlbumCollaboratorInfo>,
    baseUrl: String,
    statusBarHeight: Dp,
    isOnline: Boolean,
    isOfflineNotice: Boolean,
    onTitleClick: () -> Unit,
    onOpenPeople: () -> Unit,
    onAddPeople: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val maxHeroHeight = remember(windowSize, density) {
        if (windowSize.height > 0) {
            with(density) { (windowSize.height * ALBUM_HERO_MAX_VIEWPORT_FRACTION).toDp() }
        } else {
            Dp.Unspecified
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = PhotosRadii.Card, bottomEnd = PhotosRadii.Card)),
        ) {
            val widthBasedHeight = maxWidth / ALBUM_HERO_ASPECT_RATIO
            val heroHeight = if (maxHeroHeight.isSpecified) {
                widthBasedHeight.coerceAtMost(maxHeroHeight)
            } else {
                widthBasedHeight
            }
            val compactHero = heroHeight < 340.dp
            val isSharedWithOthers = album.isPublic ||
                !album.isOwner ||
                collaborators.any { it.role != AlbumRole.Owner }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heroHeight),
            ) {
                AlbumCoverImage(
                    album = album,
                    baseUrl = baseUrl,
                    heightPx = ALBUM_HERO_THUMB_HEIGHT_PX,
                    placeholderIconSize = 64.dp,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.5f),
                                0.22f to Color.Transparent,
                                0.3f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.78f),
                            ),
                        ),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            start = 24.dp,
                            end = 24.dp,
                            top = statusBarHeight + AlbumDetailTopBarHeight,
                            bottom = 16.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = album.name.uppercase(),
                        style = albumTitleStyle(album.name, compactHero = compactHero),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = if (compactHero) 2 else 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (album.isOwner) {
                                    Modifier.clickable(onClick = onTitleClick)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                    formatAlbumDateRange(album.earliestTimestampMs, album.latestTimestampMs)?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.9f),
                            textAlign = TextAlign.Center,
                        )
                    }
                    AlbumPeoplePill(
                        collaborators = collaborators,
                        baseUrl = baseUrl,
                        isSharedWithOthers = isSharedWithOthers,
                        canAdd = album.isOwner,
                        onOpenPeople = onOpenPeople,
                        onAddPeople = onAddPeople,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }

        val hasDetails = album.description?.isNotBlank() == true ||
            album.pendingCount > 0 ||
            isOfflineNotice ||
            !isOnline
        if (hasDetails) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                album.description?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
            }
        } else {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/** Split pill: collaborator status/avatars on the left and add-collaborator on the right. */
@Composable
private fun AlbumPeoplePill(
    collaborators: ImmutableList<AlbumCollaboratorInfo>,
    baseUrl: String,
    isSharedWithOthers: Boolean,
    canAdd: Boolean,
    onOpenPeople: () -> Unit,
    onAddPeople: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.80f)
    val pillContentColor = MaterialTheme.colorScheme.onSurface
    val avatarRingColor = MaterialTheme.colorScheme.surfaceContainerHigh

    val mainShape = if (canAdd) {
        RoundedCornerShape(
            topStart = 22.dp,
            bottomStart = 22.dp,
            topEnd = 8.dp,
            bottomEnd = 8.dp,
        )
    } else {
        CircleShape
    }
    val addShape = RoundedCornerShape(
        topStart = 8.dp,
        bottomStart = 8.dp,
        topEnd = 22.dp,
        bottomEnd = 22.dp,
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = mainShape,
            color = pillContainerColor,
            modifier = Modifier.height(42.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(mainShape)
                    .clickable(onClick = onOpenPeople)
                    .padding(
                        start = if (collaborators.isEmpty()) 14.dp else 8.dp,
                        end = 14.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (collaborators.isEmpty()) {
                    Icon(
                        imageVector = Icons.Outlined.Group,
                        contentDescription = null,
                        tint = pillContentColor,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    val visible = collaborators.take(3)
                    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                        visible.forEachIndexed { index, collaborator ->
                            Box(
                                modifier = Modifier
                                    .zIndex((visible.size - index).toFloat())
                                    .border(1.5.dp, avatarRingColor, CircleShape),
                            ) {
                                CollaboratorAvatar(
                                    name = collaborator.name,
                                    avatarId = collaborator.avatarId,
                                    baseUrl = baseUrl,
                                    size = 28.dp,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = if (isSharedWithOthers) "Shared" else "Share",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = pillContentColor,
                )
            }
        }

        if (canAdd) {
            Surface(
                shape = addShape,
                color = pillContainerColor,
                modifier = Modifier.height(42.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(addShape)
                        .clickable(onClick = onAddPeople)
                        .padding(start = 12.dp, end = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = "Add collaborator",
                        tint = pillContentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumTopBar(
    album: AlbumSummary?,
    statusBarHeight: Dp,
    isOnline: Boolean,
    isRefreshing: Boolean,
    isChangingSort: Boolean,
    isEditingTitle: Boolean,
    canSaveTitle: Boolean,
    isSavingTitle: Boolean,
    onBack: () -> Unit,
    onSaveTitle: () -> Unit,
    onCancelTitleEdit: () -> Unit,
    onRefresh: () -> Unit,
    onSortSelected: (AlbumSort) -> Unit,
    onEditDescription: () -> Unit,
    onChangeCover: () -> Unit,
    onTogglePublic: () -> Unit,
    onDelete: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var optionsMenuExpanded by remember { mutableStateOf(false) }

    val useOverlayStyle = !isEditingTitle || album != null
    val circleContainerColor = if (useOverlayStyle) {
        AlbumOverlayColor
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val circleContentColor = if (useOverlayStyle) {
        Color.White
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = modifier
            .padding(top = statusBarHeight)
            .height(AlbumDetailTopBarHeight)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isEditingTitle) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AlbumCircleAction(
                    icon = Icons.Default.Close,
                    contentDescription = "Cancel title edit",
                    onClick = onCancelTitleEdit,
                    containerColor = circleContainerColor,
                    contentColor = circleContentColor,
                )
                Surface(
                    shape = CircleShape,
                    color = circleContainerColor,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .clickable(enabled = canSaveTitle, onClick = onSaveTitle),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSavingTitle) {
                            CircularProgressIndicator(
                                color = circleContentColor,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Save title",
                                tint = if (canSaveTitle) {
                                    circleContentColor
                                } else {
                                    circleContentColor.copy(alpha = 0.38f)
                                },
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        } else {
            AlbumCircleAction(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
                containerColor = circleContainerColor,
                contentColor = circleContentColor,
            )
        }
        Spacer(modifier = Modifier.weight(1f))

        if (album != null) {
            if (album.canEdit && !isEditingTitle) {
                Box {
                    if (isChangingSort) {
                        Surface(
                            shape = CircleShape,
                            color = circleContainerColor,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(
                                    color = circleContentColor,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    } else {
                        AlbumCircleAction(
                            icon = album.sortMode.menuIcon(),
                            contentDescription = "Sort: ${album.sortMode.displayLabel()}",
                            onClick = { sortMenuExpanded = true },
                            containerColor = circleContainerColor,
                            contentColor = circleContentColor,
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                    ) {
                        // Custom order is the result of reordering, not something to switch to.
                        AlbumSort.entries.filter { it != AlbumSort.None }.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.displayLabel()) },
                                leadingIcon = {
                                    Icon(option.menuIcon(), contentDescription = null)
                                },
                                trailingIcon = if (option == album.sortMode) {
                                    { Icon(Icons.Default.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                onClick = {
                                    sortMenuExpanded = false
                                    onSortSelected(option)
                                },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
            }

            Box {
                AlbumCircleAction(
                    icon = Icons.Default.MoreVert,
                    contentDescription = "Album options",
                    onClick = { optionsMenuExpanded = true },
                    containerColor = circleContainerColor,
                    contentColor = circleContentColor,
                )
                DropdownMenu(
                    expanded = optionsMenuExpanded,
                    onDismissRequest = { optionsMenuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Refresh") },
                        leadingIcon = {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                            }
                        },
                        enabled = isOnline && !isRefreshing,
                        onClick = {
                            optionsMenuExpanded = false
                            onRefresh()
                        },
                    )
                    if (album.isOwner) {
                        DropdownMenuItem(
                            text = { Text("Edit description") },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            enabled = isOnline,
                            onClick = {
                                optionsMenuExpanded = false
                                onEditDescription()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Change cover") },
                            leadingIcon = {
                                Icon(Icons.Outlined.PhotoLibrary, contentDescription = null)
                            },
                            enabled = isOnline,
                            onClick = {
                                optionsMenuExpanded = false
                                onChangeCover()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (album.isPublic) {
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
                                optionsMenuExpanded = false
                                onTogglePublic()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete album") },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                            enabled = isOnline,
                            onClick = {
                                optionsMenuExpanded = false
                                onDelete()
                            },
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text("Leave album") },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                            },
                            enabled = isOnline,
                            onClick = {
                                optionsMenuExpanded = false
                                onLeave()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumActionPill(
    showShare: Boolean,
    showAddPhotos: Boolean,
    showReorder: Boolean,
    onShare: () -> Unit,
    onAddPhotos: () -> Unit,
    onReorder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f),
        shadowElevation = 8.dp,
        modifier = modifier.height(AlbumActionPillHeight),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showShare) {
                AlbumPillAction(
                    icon = Icons.Default.Share,
                    contentDescription = "Share public link",
                    onClick = onShare,
                )
            }
            if (showAddPhotos) {
                AlbumPillAction(
                    icon = Icons.Default.AddPhotoAlternate,
                    contentDescription = "Add photos",
                    onClick = onAddPhotos,
                )
            }
            if (showReorder) {
                AlbumPillAction(
                    icon = Icons.Outlined.DragIndicator,
                    contentDescription = "Reorder items",
                    onClick = onReorder,
                )
            }
        }
    }
}

@Composable
private fun AlbumCircleAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = size * 0.55f,
    containerColor: Color = AlbumOverlayColor,
    contentColor: Color = Color.White,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = modifier.size(size),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
private fun AlbumPillAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    AlbumCircleAction(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        size = 52.dp,
        iconSize = 24.dp,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    )
}

private fun AlbumSort.menuIcon(): ImageVector = when (this) {
    AlbumSort.DateAsc, AlbumSort.DateDesc -> Icons.Outlined.DateRange
    AlbumSort.AddedAsc, AlbumSort.AddedDesc -> Icons.Outlined.Schedule
    AlbumSort.None -> Icons.AutoMirrored.Outlined.Sort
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
private fun AlbumTopScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    val scrimColor = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + AlbumDetailStatusScrimTail)
            .background(
                Brush.verticalGradient(
                    0.0f to scrimColor.copy(alpha = 0.95f),
                    0.65f to scrimColor.copy(alpha = 0.55f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

private const val ALBUM_DETAIL_LEADING_ITEM_COUNT = 1
