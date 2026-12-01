package dev.ruurd.photos.features.backup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.ruurd.photos.core.database.dao.FolderCoverItem
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

/**
 * Device-folder backup selector: 2-column grid of 2×2 folder collages, a "Back up all device
 * folders" toggle, clickable "Timeline visibility" sheet trigger, and floating "Save and back up".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupDeviceFoldersScreen(
    viewModel: BackupDeviceFoldersViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    var showVisibilitySheet by rememberSaveable { mutableStateOf(false) }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val linkColor = MaterialTheme.colorScheme.primary
    val subtitleText = remember(linkColor) {
        buildAnnotatedString {
            append("These folders will be automatically included in backup. Show or hide content in ")
            withLink(
                LinkAnnotation.Clickable(
                    tag = "timeline_visibility",
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = linkColor,
                            fontWeight = FontWeight.Medium,
                        ),
                    ),
                    linkInteractionListener = { showVisibilitySheet = true },
                ),
            ) {
                append("Timeline visibility")
            }
            append(".")
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BackupInlineTopBar(
                title = "Backup device folders",
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = innerPadding.calculateTopPadding() + 4.dp,
                    bottom = navBarBottom + 96.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "subtitle", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }

                item(key = "backup_all_card", span = { GridItemSpan(maxLineSpan) }) {
                    BackUpAllFoldersCard(
                        checked = uiState.backUpAllFolders,
                        enabled = !uiState.isSaving,
                        onCheckedChange = viewModel::setBackUpAll,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }

                when {
                    uiState.isLoading -> {
                        item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }

                    uiState.folders.isEmpty() -> {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = "No other device folders found yet. They appear after the next media scan.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 32.dp),
                            )
                        }
                    }

                    else -> {
                        items(uiState.folders, key = { it.bucketId }) { folder ->
                            FolderBackupGridCard(
                                folder = folder,
                                baseUrl = uiState.serverUrl,
                                enabled = !uiState.isSaving,
                                onClick = { viewModel.toggleFolder(folder.bucketId) },
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.35f to MaterialTheme.colorScheme.background.copy(alpha = 0.85f),
                            1.0f to MaterialTheme.colorScheme.background,
                        ),
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Button(
                    onClick = { viewModel.saveAndBackUp(onSaved = onBack) },
                    enabled = uiState.hasPendingChanges && !uiState.isSaving,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    if (uiState.isSaving) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Text(
                        text = "Save and back up",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }

    if (showVisibilitySheet) {
        TimelineVisibilitySheet(
            folders = uiState.allFolders,
            baseUrl = uiState.serverUrl,
            onToggleFolder = viewModel::setFolderShowInTimeline,
            onDismissRequest = { showVisibilitySheet = false },
        )
    }
}

@Composable
private fun BackUpAllFoldersCard(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.Card))
            .clickable(enabled = enabled) { onCheckedChange(!checked) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Back up all device folders",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Automatically includes new folders",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        }
    }
}

@Composable
private fun FolderBackupGridCard(
    folder: FolderBackupCardUiModel,
    baseUrl: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.Card))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            FolderCollage(
                covers = folder.covers,
                baseUrl = baseUrl,
                isSelected = folder.isSelected,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Text(
                text = if (folder.itemCount == 1) "1 item" else "${folder.itemCount} items",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
private fun FolderCollage(
    covers: ImmutableList<FolderCoverItem>,
    baseUrl: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        when (covers.size) {
            0 -> {
                Icon(
                    imageVector = Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp),
                )
            }

            1 -> {
                CollageTile(
                    cover = covers[0],
                    baseUrl = baseUrl,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            2 -> {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                ) {
                    CollageTile(
                        cover = covers[0],
                        baseUrl = baseUrl,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    CollageTile(
                        cover = covers[1],
                        baseUrl = baseUrl,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }

            3 -> {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                ) {
                    CollageTile(
                        cover = covers[0],
                        baseUrl = baseUrl,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                    ) {
                        CollageTile(
                            cover = covers[1],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                        CollageTile(
                            cover = covers[2],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                    ) {
                        CollageTile(
                            cover = covers[0],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        CollageTile(
                            cover = covers[1],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(COLLAGE_GAP),
                    ) {
                        CollageTile(
                            cover = covers[2],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        CollageTile(
                            cover = covers[3],
                            baseUrl = baseUrl,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                }
            }
        }

        SelectionCheckBadge(
            isSelected = isSelected,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp),
        )
    }
}

@Composable
private fun CollageTile(
    cover: FolderCoverItem,
    baseUrl: String,
    modifier: Modifier = Modifier,
) {
    val model = remember(
        cover.localContentUri,
        cover.cloudId,
        cover.isVideo,
        cover.hasThumbnails,
        baseUrl,
    ) {
        MediaImageRequests.previewModel(
            localContentUri = cover.localContentUri,
            cloudId = cover.cloudId,
            isVideo = cover.isVideo,
            hasThumbnails = cover.hasThumbnails,
            baseUrl = baseUrl,
            heightPx = COLLAGE_THUMB_HEIGHT_PX,
            bypassPlatformThumbnail = false,
        )
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

@Composable
private fun SelectionCheckBadge(
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    if (isSelected) {
        Box(
            modifier = modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Selected",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
    } else {
        Box(
            modifier = modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.25f))
                .border(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.9f), CircleShape),
        )
    }
}

private val COLLAGE_GAP = 4.dp
private const val COLLAGE_THUMB_HEIGHT_PX = 360
