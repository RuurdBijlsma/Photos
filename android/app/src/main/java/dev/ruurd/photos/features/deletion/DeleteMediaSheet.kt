package dev.ruurd.photos.features.deletion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.ui.theme.PhotosRadii

/** Shared contextual delete choices for the selection sheet and media viewer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteMediaSheet(
    summary: SelectionSummary,
    selectedCount: Int,
    isOnline: Boolean,
    onDismiss: () -> Unit,
    onDelete: (DeleteMode) -> Unit,
    modifier: Modifier = Modifier,
    onlyMode: DeleteMode? = null,
) {
    val cloudOnly = summary.hasCloud && !summary.hasLocal
    val localOnly = summary.hasLocal && !summary.hasCloud && summary.hasLocalOnly
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Delete ${if (selectedCount == 1) "item" else "$selectedCount items"}",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
            )

            if (onlyMode == DeleteMode.DEVICE_ONLY) {
                DeleteOption(
                    title = "Delete from device",
                    description = if (summary.hasLocalOnly) {
                        "Items that are not backed up will be permanently deleted from this device."
                    } else {
                        "Delete phone copies. The server library keeps its originals."
                    },
                    icon = Icons.Default.Delete,
                    onClick = { onDelete(DeleteMode.DEVICE_ONLY) },
                )
            } else if (onlyMode == DeleteMode.SERVER_ONLY) {
                DeleteOption(
                    title = "Delete from server",
                    description = if (!isOnline) {
                        "Connect to the internet to delete server items."
                    } else if (summary.hasLocalOnly) {
                        "Move backed-up items to the server bin. Unbacked items stay on this phone."
                    } else {
                        "Move backed-up items to the server bin. You can undo this shortly after."
                    },
                    icon = Icons.Default.CloudOff,
                    enabled = isOnline,
                    onClick = { onDelete(DeleteMode.SERVER_ONLY) },
                )
            } else if (onlyMode == DeleteMode.EVERYWHERE) {
                DeleteOption(
                    title = "Delete everywhere",
                    description = if (!isOnline) {
                        "Connect to the internet before deleting phone and server copies."
                    } else if (summary.hasLocalOnly) {
                        "Delete phone copies, including unbacked items, and move server items to the bin."
                    } else {
                        "Delete phone copies and move server items to the bin."
                    },
                    icon = Icons.Default.DeleteForever,
                    enabled = isOnline,
                    onClick = { onDelete(DeleteMode.EVERYWHERE) },
                )
            } else if (cloudOnly) {
                DeleteOption(
                    title = "Delete from server",
                    description = if (isOnline) {
                        "Move this item to the server bin. You can undo this shortly after."
                    } else {
                        "Connect to the internet to delete this server item."
                    },
                    icon = Icons.Default.CloudOff,
                    enabled = isOnline,
                    onClick = { onDelete(DeleteMode.SERVER_ONLY) },
                )
            } else if (localOnly) {
                val permanentWarning = "This item is not backed up. Deleting it permanently removes its only copy."
                DeleteOption(
                    title = "Bin",
                    description = permanentWarning,
                    icon = Icons.Default.DeleteForever,
                    onClick = { onDelete(DeleteMode.DEVICE_ONLY) },
                )
                DeleteOption(
                    title = "Delete from device",
                    description = permanentWarning,
                    icon = Icons.Default.Delete,
                    onClick = { onDelete(DeleteMode.DEVICE_ONLY) },
                )
            } else {
                if (summary.hasLocal) {
                    DeleteOption(
                        title = "Delete from device",
                        description = if (summary.hasLocalOnly) {
                            "Items that are not backed up will be permanently deleted from this device."
                        } else {
                            "Delete phone copies. The server library keeps its originals."
                        },
                        icon = Icons.Default.Delete,
                        onClick = { onDelete(DeleteMode.DEVICE_ONLY) },
                    )
                }
                if (summary.hasCloud) {
                    DeleteOption(
                        title = "Delete from server",
                        description = if (!isOnline) {
                            "Connect to the internet to delete server items."
                        } else if (summary.hasLocalOnly) {
                            "Move backed-up items to the server bin. Unbacked items stay on this phone."
                        } else {
                            "Move backed-up items to the server bin. You can undo this shortly after."
                        },
                        icon = Icons.Default.CloudOff,
                        enabled = isOnline,
                        onClick = { onDelete(DeleteMode.SERVER_ONLY) },
                    )
                }
                if (summary.hasCloud && summary.hasLocal) {
                    DeleteOption(
                        title = "Delete everywhere",
                        description = if (!isOnline) {
                            "Connect to the internet before deleting phone and server copies."
                        } else if (summary.hasLocalOnly) {
                            "Delete phone copies, including unbacked items, and move server items to the bin."
                        } else {
                            "Delete phone copies and move server items to the bin."
                        },
                        icon = Icons.Default.DeleteForever,
                        enabled = isOnline,
                        onClick = { onDelete(DeleteMode.EVERYWHERE) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeleteOption(
    title: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
    }
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.size(42.dp),
            ) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else contentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = contentColor,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else contentColor,
                )
            }
        }
    }
}
