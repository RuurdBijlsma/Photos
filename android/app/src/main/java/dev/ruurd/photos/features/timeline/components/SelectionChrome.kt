package dev.ruurd.photos.features.timeline.components

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.DeleteOfflineException
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerBottomSheet
import dev.ruurd.photos.features.albums.AlbumPickerStrip
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.albums.albumAddedMessage
import dev.ruurd.photos.features.deletion.DeleteMediaSheet
import dev.ruurd.photos.ui.theme.MontserratFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Height of the collapsed sheet; grids pad their bottom with it while selecting. */
val SelectionBottomSheetPeekHeight = 132.dp

private val SelectionBottomSheetExpandedHeight = 264.dp
private val SelectionSheetCorner = 30.dp
private const val SHEET_FLING_VELOCITY_DP_PER_SEC = 500f

/**
 * Selection chrome shared by the timeline, device-folder, and album grids: floating count pill,
 * overflow menu, and the peekable action sheet that replaces `FloatingBottomNav`.
 */
@Composable
fun SelectionChrome(
    selection: State<MediaSelectionState>,
    summary: () -> SelectionSummary,
    snackbarHostState: SnackbarHostState,
    snackbarScope: CoroutineScope,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    onShare: suspend () -> Intent?,
    onBackUp: () -> Unit,
    onDelete: suspend (DeleteMode) -> Result<DeleteMediaUseCase.Outcome>?,
    isOnline: Boolean,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onRemoveFromAlbum: (() -> Unit)? = null,
    isRemovingFromAlbum: Boolean = false,
    onFindSimilar: (() -> Unit)? = null,
    onOpenAlbum: ((albumId: String) -> Unit)? = null,
    onAlbumCreated: (albumId: String) -> Unit = {},
) {
    val state = selection.value
    if (!state.isSelectionMode) return
    // Read lazily: the chrome recomposes per toggle, the grid owner does not.
    val selectionSummary = summary()

    val context = LocalContext.current
    val shareScope = rememberCoroutineScope()
    var isPreparingShare by remember { mutableStateOf(false) }
    var showDeleteSheet by remember { mutableStateOf(false) }
    var showAlbumPicker by remember { mutableStateOf(false) }
    var deleteOnlyMode by remember { mutableStateOf<DeleteMode?>(null) }

    fun startShare() {
        if (isPreparingShare) return
        isPreparingShare = true
        shareScope.launch {
            val intent = try {
                onShare()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                isPreparingShare = false
            }
            if (intent == null) {
                snackbarScope.launch {
                    snackbarHostState.showSnackbar("Couldn't prepare these files for sharing.")
                }
            } else {
                context.startActivity(Intent.createChooser(intent, null))
            }
        }
    }

    fun runDelete(mode: DeleteMode) {
        snackbarScope.launch {
            val message = try {
                val result = onDelete(mode) ?: return@launch
                if (result.isFailure) {
                    if (result.exceptionOrNull() is DeleteOfflineException) {
                        "You're offline. Nothing was deleted."
                    } else {
                        "Couldn't delete these items."
                    }
                } else {
                    val outcome = result.getOrThrow()
                    if (mode == DeleteMode.SERVER_ONLY && outcome.deletedCloudIds.isNotEmpty()) {
                        onUndoAvailable(outcome)
                        return@launch
                    }
                    val nothingDeleted = outcome.deletedCloudIds.isEmpty() &&
                        outcome.removedMediaIds.isEmpty() &&
                        outcome.deviceDeletedMediaIds.isEmpty()
                    when {
                        outcome.cancelled -> "Deletion was cancelled."

                        nothingDeleted && outcome.skippedMediaIds.isNotEmpty() ->
                            "Nothing was deleted. Items are still uploading or being edited."

                        nothingDeleted -> "Nothing was deleted."

                        mode == DeleteMode.DEVICE_ONLY -> "Deleted from this device."

                        else -> "Moved to bin."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Couldn't delete these items."
            }
            snackbarHostState.showSnackbar(message)
        }
    }

    fun showAddedMessage(albumId: String, message: String) {
        onClear()
        snackbarScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = if (onOpenAlbum != null) "View" else null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                onOpenAlbum?.invoke(albumId)
            }
        }
    }

    fun addToAlbum(album: AlbumSummary) {
        val mediaIds = state.selectedIds.toList()
        if (mediaIds.isEmpty()) return
        snackbarScope.launch {
            albumPickerActions.addToAlbum(album.id, mediaIds).fold(
                onSuccess = { outcome -> showAddedMessage(album.id, albumAddedMessage(outcome)) },
                onFailure = { snackbarHostState.showSnackbar("Couldn't add to album.") },
            )
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        SelectionTopChrome(
            selectedCount = state.selectedIds.size,
            onSelectAll = onSelectAll,
            onClear = onClear,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        SelectionActionSheet(
            summary = selectionSummary,
            isOnline = isOnline,
            isPreparingShare = isPreparingShare,
            isRemovingFromAlbum = isRemovingFromAlbum,
            albumPickerState = albumPickerState,
            onShare = ::startShare,
            onAddToAlbum = { showAlbumPicker = true },
            onViewAlbums = { showAlbumPicker = true },
            onAlbumClick = ::addToAlbum,
            onRemoveFromAlbum = onRemoveFromAlbum,
            onFindSimilar = onFindSimilar,
            onBackUp = {
                onBackUp()
                snackbarScope.launch { snackbarHostState.showSnackbar("Backup queued.") }
            },
            onBin = {
                deleteOnlyMode = null
                showDeleteSheet = true
            },
            onDeleteFromDevice = {
                deleteOnlyMode = DeleteMode.DEVICE_ONLY
                showDeleteSheet = true
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showAlbumPicker) {
        AlbumPickerBottomSheet(
            state = albumPickerState,
            actions = albumPickerActions,
            baseUrl = albumPickerState.serverUrl,
            mediaIds = state.selectedIds.toList(),
            onDismiss = { showAlbumPicker = false },
            onAdded = ::showAddedMessage,
            onAlbumCreated = { outcome ->
                if (outcome.queuedLocalCount > 0) {
                    val noun = if (outcome.queuedLocalCount == 1) "local item" else "local items"
                    snackbarScope.launch {
                        snackbarHostState.showSnackbar("Backing up ${outcome.queuedLocalCount} $noun")
                    }
                }
                onClear()
                onAlbumCreated(outcome.albumId)
            },
        )
    }

    if (showDeleteSheet) {
        DeleteMediaSheet(
            summary = selectionSummary,
            selectedCount = state.selectedIds.size,
            isOnline = isOnline,
            onlyMode = deleteOnlyMode,
            onDismiss = { showDeleteSheet = false },
            onDelete = { mode ->
                showDeleteSheet = false
                runDelete(mode)
            },
        )
    }
}

/**
 * Selection chrome for Bin: same top chrome and peek-height bottom surface, but only Restore and
 * (when allowed) Delete permanently, without the expand drag gesture or album strip.
 */
@Composable
fun BinSelectionChrome(
    selection: State<MediaSelectionState>,
    isOnline: Boolean,
    isBusy: Boolean,
    allowFileDeletion: Boolean,
    onRestore: () -> Unit,
    onDeletePermanently: () -> Unit,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = selection.value
    if (!state.isSelectionMode) return
    Box(modifier = modifier.fillMaxSize()) {
        SelectionTopChrome(
            selectedCount = state.selectedIds.size,
            onSelectAll = onSelectAll,
            onClear = onClear,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        BinSelectionActionSheet(
            isOnline = isOnline,
            isBusy = isBusy,
            allowFileDeletion = allowFileDeletion,
            onRestore = onRestore,
            onDeletePermanently = onDeletePermanently,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun BinSelectionActionSheet(
    isOnline: Boolean,
    isBusy: Boolean,
    allowFileDeletion: Boolean,
    onRestore: () -> Unit,
    onDeletePermanently: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val enabled = isOnline && !isBusy
    Surface(
        shape = RoundedCornerShape(topStart = SelectionSheetCorner, topEnd = SelectionSheetCorner),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(SelectionBottomSheetPeekHeight + navBottom)
            // Absorb taps on blank areas so they never toggle tiles behind the sheet.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 8.dp, top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SelectionAction(
                icon = Icons.Default.RestoreFromTrash,
                label = "Restore",
                enabled = enabled,
                onClick = onRestore,
            )
            if (allowFileDeletion) {
                SelectionAction(
                    icon = Icons.Default.DeleteForever,
                    label = "Delete permanently",
                    enabled = enabled,
                    onClick = onDeletePermanently,
                )
            }
        }
    }
}

@Composable
internal fun SelectionTopChrome(
    selectedCount: Int,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            modifier = Modifier.height(44.dp),
        ) {
            Row(
                modifier = Modifier.padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClear),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear selection",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = selectedCount.toString(),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontFamily = MontserratFontFamily,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        Box {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.size(44.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .clickable { menuExpanded = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Selection options",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("Select all") },
                    onClick = {
                        menuExpanded = false
                        onSelectAll()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Clear selection") },
                    onClick = {
                        menuExpanded = false
                        onClear()
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectionActionSheet(
    summary: SelectionSummary,
    isOnline: Boolean,
    isPreparingShare: Boolean,
    isRemovingFromAlbum: Boolean,
    albumPickerState: AlbumPickerUiState,
    onShare: () -> Unit,
    onAddToAlbum: () -> Unit,
    onViewAlbums: () -> Unit,
    onAlbumClick: (AlbumSummary) -> Unit,
    onRemoveFromAlbum: (() -> Unit)?,
    onFindSimilar: (() -> Unit)?,
    onBackUp: () -> Unit,
    onBin: () -> Unit,
    onDeleteFromDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val density = LocalDensity.current
    val thresholdPx = with(density) { 32.dp.toPx() }
    val flingVelocityPx = with(density) { SHEET_FLING_VELOCITY_DP_PER_SEC.dp.toPx() }
    val dragAccum = remember { floatArrayOf(0f) }
    var expanded by remember { mutableStateOf(false) }
    val sheetHeight by animateDpAsState(
        targetValue = if (expanded) {
            SelectionBottomSheetExpandedHeight
        } else {
            SelectionBottomSheetPeekHeight
        } + navBottom,
        label = "selection_sheet_height",
    )

    Surface(
        shape = RoundedCornerShape(topStart = SelectionSheetCorner, topEnd = SelectionSheetCorner),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(sheetHeight)
            // Absorb taps on blank areas so they never toggle tiles behind the sheet.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> dragAccum[0] += delta },
                onDragStarted = { dragAccum[0] = 0f },
                onDragStopped = { velocity ->
                    when {
                        dragAccum[0] < -thresholdPx || velocity < -flingVelocityPx -> expanded = true
                        dragAccum[0] > thresholdPx || velocity > flingVelocityPx -> expanded = false
                    }
                    dragAccum[0] = 0f
                },
            ),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(32.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SelectionAction(
                    icon = Icons.Default.Share,
                    label = "Share",
                    isBusy = isPreparingShare,
                    onClick = onShare,
                )
                SelectionAction(
                    icon = Icons.Default.AddPhotoAlternate,
                    label = "Add to album",
                    onClick = onAddToAlbum,
                )
                if (onRemoveFromAlbum != null) {
                    SelectionAction(
                        icon = Icons.Outlined.RemoveCircleOutline,
                        label = "Remove from album",
                        isBusy = isRemovingFromAlbum,
                        onClick = onRemoveFromAlbum,
                    )
                }
                if (onFindSimilar != null && summary.hasAnalyzedCloud) {
                    SelectionAction(
                        icon = Icons.Outlined.ImageSearch,
                        label = "Find similar",
                        enabled = isOnline,
                        onClick = onFindSimilar,
                    )
                }
                if (summary.hasOwnedCloud) {
                    SelectionAction(
                        icon = Icons.Default.Delete,
                        label = "Bin",
                        onClick = onBin,
                    )
                }
                if (summary.hasLocalOnly) {
                    SelectionAction(
                        icon = Icons.Default.CloudUpload,
                        label = "Back up",
                        onClick = onBackUp,
                    )
                }
                if (summary.hasLocal) {
                    SelectionAction(
                        icon = Icons.Default.DeleteForever,
                        label = "Delete from device",
                        onClick = onDeleteFromDevice,
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                AlbumPickerStrip(
                    albums = albumPickerState.editableAlbums,
                    baseUrl = albumPickerState.serverUrl,
                    enabled = albumPickerState.isOnline,
                    onViewAll = onViewAlbums,
                    onAlbumClick = onAlbumClick,
                )
            }
        }
    }
}

@Composable
internal fun SelectionAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isBusy: Boolean = false,
) {
    val isActionEnabled = enabled && !isBusy
    val contentAlpha = if (isActionEnabled || isBusy) 1f else 0.38f
    Column(
        modifier = modifier
            .width(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = isActionEnabled, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (isBusy) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
