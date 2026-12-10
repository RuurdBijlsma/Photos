package dev.ruurd.photos.features.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.domain.model.AlbumCollaboratorInfo
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollaboratorSheet(
    isOwner: Boolean,
    currentUserId: Int?,
    isOnline: Boolean,
    baseUrl: String,
    collaborators: ImmutableList<AlbumCollaboratorInfo>,
    sheetState: CollaboratorSheetUiState,
    onDismiss: () -> Unit,
    onLoadCandidates: () -> Unit,
    onAddCollaborator: (userId: Int, role: AlbumRole) -> Unit,
    onUpdateRole: (userId: Int, role: AlbumRole) -> Unit,
    onRemoveCollaborator: (collaboratorId: Long, isSelf: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    startInAddMode: Boolean = false,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAddPeople by rememberSaveable { mutableStateOf(startInAddMode) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var pendingUserForRole by remember { mutableStateOf<SmallUserDto?>(null) }
    var showLeaveConfirm by rememberSaveable { mutableStateOf(false) }

    val selfCollaborator = remember(collaborators, currentUserId) {
        currentUserId?.let { uid -> collaborators.firstOrNull { it.userId == uid } }
    }

    LaunchedEffect(showAddPeople) {
        if (showAddPeople) onLoadCandidates()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = modalState,
        shape = RoundedCornerShape(topStart = PhotosRadii.Sheet, topEnd = PhotosRadii.Sheet),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (showAddPeople) "Add people" else "People in album",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (isOwner) {
                        if (showAddPeople) {
                            TextButton(onClick = { showAddPeople = false }) {
                                Text("Done")
                            }
                        } else {
                            FilledTonalButton(
                                onClick = { showAddPeople = true },
                                enabled = isOnline && !sheetState.isMutating,
                                shape = CircleShape,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PersonAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add people")
                            }
                        }
                    }
                }

                sheetState.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                if (showAddPeople) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search users on this server") },
                        singleLine = true,
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    val filtered = remember(sheetState.candidateUsers, searchQuery) {
                        val q = searchQuery.trim()
                        if (q.isEmpty()) {
                            sheetState.candidateUsers
                        } else {
                            sheetState.candidateUsers.filter {
                                it.name.contains(q, ignoreCase = true)
                            }
                        }
                    }

                    when {
                        sheetState.isLoadingUsers -> Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }

                        filtered.isEmpty() -> Text(
                            text = if (sheetState.candidateUsers.isEmpty()) {
                                "Everyone on this server is already in this album."
                            } else {
                                "No matching users."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 16.dp),
                        )

                        else -> LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(filtered, key = { it.id }) { user ->
                                Surface(
                                    shape = RoundedCornerShape(PhotosRadii.NestedCard),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                                        .clickable(enabled = !sheetState.isMutating) {
                                            pendingUserForRole = user
                                        },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CollaboratorAvatar(
                                            name = user.name,
                                            avatarId = user.avatarId,
                                            baseUrl = baseUrl,
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = user.name,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "Add",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (collaborators.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(PhotosRadii.NestedCard),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (isOnline) {
                                    "No other people in this album yet."
                                } else {
                                    "Collaborator details aren't available offline."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(collaborators, key = { it.id }) { collaborator ->
                                CollaboratorRow(
                                    collaborator = collaborator,
                                    baseUrl = baseUrl,
                                    canManage = isOwner && collaborator.role != AlbumRole.Owner,
                                    isMutating = sheetState.isMutating,
                                    isOnline = isOnline,
                                    onChangeRole = { newRole ->
                                        onUpdateRole(collaborator.userId, newRole)
                                    },
                                    onRemove = {
                                        onRemoveCollaborator(collaborator.id, false)
                                    },
                                )
                            }
                        }
                    }

                    if (!isOwner && selfCollaborator != null) {
                        HorizontalDivider()
                        OutlinedButton(
                            onClick = { showLeaveConfirm = true },
                            enabled = isOnline && !sheetState.isMutating,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Logout,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Leave album")
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }

    pendingUserForRole?.let { user ->
        PickCollaboratorRoleDialog(
            userName = user.name,
            onDismiss = { pendingUserForRole = null },
            onSelectRole = { role ->
                pendingUserForRole = null
                onAddCollaborator(user.id, role)
            },
        )
    }

    if (showLeaveConfirm && selfCollaborator != null) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text("Leave album?") },
            text = {
                Text("You will lose access to this shared album unless the owner invites you again.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveConfirm = false
                        onRemoveCollaborator(selfCollaborator.id, true)
                    },
                ) {
                    Text("Leave", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun CollaboratorRow(
    collaborator: AlbumCollaboratorInfo,
    baseUrl: String,
    canManage: Boolean,
    isMutating: Boolean,
    isOnline: Boolean,
    onChangeRole: (AlbumRole) -> Unit,
    onRemove: () -> Unit,
) {
    var roleMenuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CollaboratorAvatar(
                name = collaborator.name,
                avatarId = collaborator.avatarId,
                baseUrl = baseUrl,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = collaborator.name,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = collaborator.role.collaboratorSubtitle(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (canManage) {
                Box {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = isOnline && !isMutating) {
                                roleMenuExpanded = true
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = collaborator.role.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "Change role",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = roleMenuExpanded,
                        onDismissRequest = { roleMenuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Contributor · Can add & remove") },
                            onClick = {
                                roleMenuExpanded = false
                                onChangeRole(AlbumRole.Contributor)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Viewer · View only") },
                            onClick = {
                                roleMenuExpanded = false
                                onChangeRole(AlbumRole.Viewer)
                            },
                        )
                    }
                }

                IconButton(
                    onClick = onRemove,
                    enabled = isOnline && !isMutating,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Remove ${collaborator.name}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(
                        text = collaborator.role.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickCollaboratorRoleDialog(
    userName: String,
    onDismiss: () -> Unit,
    onSelectRole: (AlbumRole) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(PhotosRadii.Dialog),
        title = { Text("Add $userName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RoleOptionCard(
                    title = "Contributor",
                    description = "Can add, remove, and reorder items",
                    onClick = { onSelectRole(AlbumRole.Contributor) },
                )
                RoleOptionCard(
                    title = "Viewer",
                    description = "View only",
                    onClick = { onSelectRole(AlbumRole.Viewer) },
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun RoleOptionCard(
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun AlbumRole.collaboratorSubtitle(): String = when (this) {
    AlbumRole.Owner -> "Owner"
    AlbumRole.Contributor -> "Can add & remove items"
    AlbumRole.Viewer -> "View only"
}
