package dev.ruurd.photos.features.deletion

import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.ruurd.photos.data.repository.MutationException
import java.io.IOException

internal fun permanentDeleteMessage(count: Int): String = if (count == 1) {
    "The original file will be deleted from server storage. This cannot be undone."
} else {
    "The original files will be deleted from server storage. This cannot be undone."
}

internal fun permanentDeleteTitle(count: Int): String = if (count == 1) {
    "Delete permanently?"
} else {
    "Delete $count items permanently?"
}

internal fun permanentDeleteFailureMessage(error: Throwable?): String = when {
    error is MutationException && error.httpCode == 403 ->
        "You don't have permission to delete files from the server."

    error is MutationException && error.httpCode == 400 ->
        "These items couldn't be deleted."

    error is IOException ->
        "Couldn't reach server. Check your connection and try again."

    else -> "Couldn't delete permanently."
}

internal fun restoreFailureMessage(error: Throwable?): String = when {
    error is MutationException && error.httpCode == 403 ->
        "You don't have permission to restore items."

    error is MutationException && error.httpCode == 400 ->
        "These items couldn't be restored."

    error is IOException ->
        "Couldn't reach server. Check your connection and try again."

    else -> "Couldn't restore items."
}

@Composable
internal fun PermanentDeleteConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isBusy,
            dismissOnClickOutside = !isBusy,
        ),
        title = { Text(title) },
        text = { Text(message) },
        dismissButton = {
            TextButton(enabled = !isBusy, onClick = onDismiss) {
                Text("Cancel")
            }
        },
        confirmButton = {
            TextButton(enabled = !isBusy, onClick = onConfirm) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(confirmLabel)
                }
            }
        },
    )
}
