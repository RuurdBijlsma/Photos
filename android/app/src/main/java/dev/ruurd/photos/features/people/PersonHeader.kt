package dev.ruurd.photos.features.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.image.PersonAvatarSize
import dev.ruurd.photos.core.image.PersonImageRequests
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.ui.theme.PhotosRadii

internal const val PERSON_DETAIL_COMPACT_BREAKPOINT_DP = 600
internal const val SEPARATE_DIALOG_TITLE = "Separate merged people?"
internal const val SEPARATE_DIALOG_BODY = "This will split this person into separate groups."
internal const val SEPARATE_DIALOG_SUPPORTING =
    "All other face groups become new unnamed people. This person keeps the main group and name."

internal fun personNameTapOpensRename(person: Person): Boolean = person.isUnnamed

internal fun personEditNameDescription(person: Person): String = if (person.isUnnamed) "Set name" else "Edit name"

internal fun currentCoverClusterId(person: Person): String? = person.faceThumbId?.trim()?.takeIf { it.isNotEmpty() } ?: person.faceClusterIds.firstOrNull()

internal fun showPersonSubclusters(person: Person): Boolean = person.faceClusterIds.size > 1

internal fun clusterAvatarContentDescription(isCurrent: Boolean): String = if (isCurrent) "Current main photo" else "Use as main photo"

@Composable
fun PersonHeader(
    person: Person?,
    baseUrl: String,
    isOnline: Boolean,
    isOfflineNotice: Boolean,
    isUpdatingCover: Boolean,
    isUnmerging: Boolean,
    onEditName: () -> Unit,
    onSelectCover: (String) -> Unit,
    onUnmerge: () -> Unit,
    modifier: Modifier = Modifier,
    unmergeError: String? = null,
    onClearUnmergeError: () -> Unit = {},
) {
    if (person == null) {
        PersonHeaderSkeleton(modifier = modifier)
        return
    }

    var showSeparateDialog by rememberSaveable(person.id) { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val isWide = maxWidth >= PERSON_DETAIL_COMPACT_BREAKPOINT_DP.dp
        val avatarSize = if (isWide) 124.dp else 104.dp
        val titleStyle = (
            if (isWide) {
                MaterialTheme.typography.headlineMedium
            } else {
                MaterialTheme.typography.titleLarge
            }
            ).copy(fontWeight = FontWeight.SemiBold)

        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PersonAvatar(
                    person = person,
                    baseUrl = baseUrl,
                    size = avatarSize,
                    halo = true,
                    haloColor = MaterialTheme.colorScheme.surfaceContainer,
                    isOnline = isOnline,
                )
                Spacer(modifier = Modifier.width(if (isWide) 16.dp else 12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (person.isUnnamed) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        if (personNameTapOpensRename(person)) onEditName()
                                    },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = "Unnamed",
                                    style = titleStyle.copy(
                                        fontStyle = FontStyle.Italic,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        } else {
                            Text(
                                text = person.displayName.orEmpty(),
                                style = titleStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        FilledTonalIconButton(
                            onClick = onEditName,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = personEditNameDescription(person),
                            )
                        }
                    }
                    Text(
                        text = photoCountText(person.photoCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isOnline || isOfflineNotice) {
                        Text(
                            text = "You're offline. Showing saved photos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (showPersonSubclusters(person)) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Main photo",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isUpdatingCover) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                val currentClusterId = currentCoverClusterId(person)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                ) {
                    items(
                        items = person.faceClusterIds,
                        key = { it },
                        contentType = { "cluster_avatar" },
                    ) { clusterId ->
                        val isCurrent = clusterId == currentClusterId
                        val description = clusterAvatarContentDescription(isCurrent)
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .then(
                                    if (isCurrent) {
                                        Modifier.border(
                                            width = 2.dp,
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = CircleShape,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable(
                                    enabled = !isCurrent && !isUpdatingCover,
                                    onClick = { onSelectCover(clusterId) },
                                )
                                .semantics { contentDescription = description },
                            contentAlignment = Alignment.Center,
                        ) {
                            ClusterAvatar(
                                personId = person.id,
                                clusterId = clusterId,
                                baseUrl = baseUrl,
                                size = 42.dp,
                                isOnline = isOnline,
                            )
                        }
                    }
                }
                if (!isOnline) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Connect to change the main photo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = {
                        onClearUnmergeError()
                        showSeparateDialog = true
                    },
                    enabled = !isUnmerging,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.CallSplit,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Separate")
                }
            }
        }
    }

    if (showSeparateDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isUnmerging) {
                    onClearUnmergeError()
                    showSeparateDialog = false
                }
            },
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            title = { Text(SEPARATE_DIALOG_TITLE) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(SEPARATE_DIALOG_BODY)
                    Text(
                        text = SEPARATE_DIALOG_SUPPORTING,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!isOnline) {
                        Text(
                            text = "Connect to separate people.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    unmergeError?.let { message ->
                        DialogErrorBanner(message = message)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onUnmerge,
                    enabled = isOnline && !isUnmerging,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    if (isUnmerging) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("Separate")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onClearUnmergeError()
                        showSeparateDialog = false
                    },
                    enabled = !isUnmerging,
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ClusterAvatar(
    personId: String,
    clusterId: String,
    baseUrl: String,
    size: Dp,
    isOnline: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val imageUrl = PersonImageRequests.avatarUrl(baseUrl, personId, clusterId)
    var hasLoadError by remember(imageUrl) { mutableStateOf(false) }

    LaunchedEffect(isOnline, imageUrl) {
        if (isOnline && hasLoadError) {
            hasLoadError = false
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(size * 0.52f),
        )
        if (!hasLoadError) {
            AsyncImage(
                model = remember(context, imageUrl) {
                    PersonImageRequests.avatarRequestFromUrl(
                        context = context,
                        imageUrl = imageUrl,
                        size = PersonAvatarSize.Compact,
                        crossfade = false,
                    )
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { hasLoadError = true },
                modifier = Modifier
                    .size(size)
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun PersonHeaderSkeleton(modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val isWide = maxWidth >= PERSON_DETAIL_COMPACT_BREAKPOINT_DP.dp
        val avatarSize = if (isWide) 124.dp else 104.dp
        Row(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(avatarSize)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Spacer(modifier = Modifier.width(if (isWide) 16.dp else 12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .height(24.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.3f)
                        .height(16.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            }
        }
    }
}
