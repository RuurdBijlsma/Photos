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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.DeleteOfflineException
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
 * Selection chrome shared by the timeline and device-folder grids: floating count pill, overflow
 * menu, and the peekable action sheet that replaces `FloatingBottomNav`. Owner composes it on top of
 * its grid and supplies the actions; the temporary single-choice Bin/device dialogs here are
 * replaced by 4C's `DeleteMediaSheet`.
 */
@Composable
fun SelectionChrome(
    selection: State<MediaSelectionState>,
    summary: () -> SelectionSummary,
    snackbarHostState: SnackbarHostState,
    snackbarScope: CoroutineScope,
    onShare: suspend () -> Intent?,
    onBackUp: () -> Unit,
    onDelete: suspend (DeleteMode) -> Result<DeleteMediaUseCase.Outcome>?,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = selection.value
    if (!state.isSelectionMode) return
    // Read lazily: the chrome recomposes per toggle, the grid owner does not.
    val selectionSummary = summary()

    val context = LocalContext.current
    val shareScope = rememberCoroutineScope()
    var isPreparingShare by remember { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<ConfirmKind?>(null) }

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
                    when {
                        outcome.cancelled -> "Deletion was cancelled."

                        outcome.deletedCloudIds.isEmpty() && outcome.removedMediaIds.isEmpty() ->
                            "Nothing was deleted."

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

    Box(modifier = modifier.fillMaxSize()) {
        SelectionTopChrome(
            selectedCount = state.selectedIds.size,
            onSelectAll = onSelectAll,
            onClear = onClear,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        SelectionActionSheet(
            summary = selectionSummary,
            isPreparingShare = isPreparingShare,
            onShare = ::startShare,
            onBackUp = {
                onBackUp()
                snackbarScope.launch { snackbarHostState.showSnackbar("Backup queued.") }
            },
            onBin = {
                pendingConfirm = if (!selectionSummary.hasCloud && selectionSummary.hasLocalOnly) {
                    ConfirmKind.DEVICE
                } else {
                    ConfirmKind.BIN
                }
            },
            onDeleteFromDevice = { pendingConfirm = ConfirmKind.DEVICE },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    when (pendingConfirm) {
        ConfirmKind.BIN -> AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text("Move to bin?") },
            text = {
                Text(
                    "These items will be removed from the server. Photos that were never backed " +
                            "up stay on this device.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirm = null
                        runDelete(DeleteMode.SERVER_ONLY)
                    },
                ) { Text("Move to bin") }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text("Cancel") }
            },
        )

        ConfirmKind.DEVICE -> AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text("Delete from this device?") },
            text = {
                Text(
                    if (selectionSummary.hasLocalOnly) {
                        "Some of these items are not backed up. Deleting them from this device " +
                                "permanently removes them."
                    } else {
                        "The originals stay in your cloud library."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingConfirm = null
                        runDelete(DeleteMode.DEVICE_ONLY)
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text("Cancel") }
            },
        )

        null -> Unit
    }
}

@Composable
private fun SelectionTopChrome(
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
    isPreparingShare: Boolean,
    onShare: () -> Unit,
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
                // Placeholder until Phase 5 wires the shared album picker sheet.
                SelectionAction(
                    icon = Icons.Default.AddPhotoAlternate,
                    label = "Add to album",
                    onClick = {},
                )
                SelectionAction(
                    icon = Icons.Default.Delete,
                    label = "Bin",
                    onClick = onBin,
                )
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
                // Placeholder until batch reprocess exists on the server.
                SelectionAction(
                    icon = Icons.Default.Refresh,
                    label = "Reprocess",
                    onClick = {},
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                AlbumPlaceholderSection()
            }
        }
    }
}

@Composable
private fun SelectionAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
) {
    Column(
        modifier = modifier
            .width(84.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = !isBusy, onClick = onClick)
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
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Phase 4 placeholder for the album strip Phase 5 replaces. */
@Composable
private fun AlbumPlaceholderSection() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Add to album",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "View all",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoAlbum,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

private enum class ConfirmKind { BIN, DEVICE }