package dev.ruurd.photos.features.cameras

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.image.MediaImageRequests
import dev.ruurd.photos.domain.model.CameraSummary
import dev.ruurd.photos.ui.components.COLLECTION_GRID_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.components.COLLECTION_LIST_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.components.CollectionCoverImage
import dev.ruurd.photos.ui.components.CollectionEmptyMessage
import dev.ruurd.photos.ui.components.CollectionGridCard
import dev.ruurd.photos.ui.components.CollectionGridHorizontalGap
import dev.ruurd.photos.ui.components.CollectionGridVerticalGap
import dev.ruurd.photos.ui.components.CollectionListRow
import dev.ruurd.photos.ui.components.CollectionListVerticalGap
import dev.ruurd.photos.ui.components.CollectionOverviewTopBar
import dev.ruurd.photos.ui.components.CollectionSearchTopBar
import dev.ruurd.photos.ui.components.CollectionSortAndLayoutRow
import dev.ruurd.photos.ui.components.formatCollectionItemCount
import kotlinx.collections.immutable.toPersistentList

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CamerasOverviewScreen(
    viewModel: CamerasViewModel,
    onBack: () -> Unit,
    onCameraClick: (make: String, model: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var searchAutoFocusPending by rememberSaveable { mutableStateOf(false) }

    val statusBarHeight = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BackHandler(enabled = uiState.isSearchActive) {
        searchAutoFocusPending = false
        viewModel.closeSearch()
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = statusBarHeight),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (uiState.isSearchActive) {
                CollectionSearchTopBar(
                    query = uiState.searchQuery,
                    placeholder = "Search cameras",
                    autoFocusPending = searchAutoFocusPending,
                    onAutoFocusConsumed = { searchAutoFocusPending = false },
                    onQueryChange = viewModel::onSearchQueryChanged,
                    onClose = {
                        searchAutoFocusPending = false
                        viewModel.closeSearch()
                    },
                )
            } else {
                CollectionOverviewTopBar(
                    title = "Cameras",
                    onBack = {
                        searchAutoFocusPending = false
                        viewModel.closeSearch()
                        onBack()
                    },
                    onSearchClick = {
                        searchAutoFocusPending = true
                        viewModel.openSearch()
                    },
                    searchContentDescription = "Search cameras",
                )
            }

            CollectionSortAndLayoutRow(
                options = CAMERA_SORT_OPTIONS,
                selectedOption = uiState.sortField,
                sortDirection = uiState.sortDirection,
                optionLabel = CameraSortField::label,
                defaultDirectionFor = CameraSortField::defaultDirection,
                isListView = uiState.isListView,
                onSortSelected = viewModel::setSort,
                onToggleViewMode = viewModel::toggleViewMode,
            )

            when {
                uiState.isLoading && uiState.cameras.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                uiState.errorMessage != null && uiState.cameras.isEmpty() -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = uiState.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        OutlinedButton(onClick = viewModel::refresh) {
                            Text("Retry")
                        }
                    }
                }

                else -> PullToRefreshBox(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = viewModel::refresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val columns = if (uiState.isListView) 1 else 2
                    val verticalGap = if (uiState.isListView) {
                        CollectionListVerticalGap
                    } else {
                        CollectionGridVerticalGap
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 6.dp,
                            bottom = navBarBottom + 24.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(CollectionGridHorizontalGap),
                        verticalArrangement = Arrangement.spacedBy(verticalGap),
                    ) {
                        items(
                            items = uiState.filteredCameras,
                            key = { "${it.make.length}:${it.make}:${it.model}" },
                            contentType = { if (uiState.isListView) "camera_list" else "camera_grid" },
                        ) { camera ->
                            if (uiState.isListView) {
                                CameraListRow(
                                    camera = camera,
                                    baseUrl = uiState.serverUrl,
                                    onClick = { onCameraClick(camera.make, camera.model) },
                                )
                            } else {
                                CameraGridCard(
                                    camera = camera,
                                    baseUrl = uiState.serverUrl,
                                    onClick = { onCameraClick(camera.make, camera.model) },
                                )
                            }
                        }

                        if (uiState.filteredCameras.isEmpty()) {
                            item(
                                key = "empty_notice",
                                span = { GridItemSpan(maxLineSpan) },
                                contentType = "empty_notice",
                            ) {
                                val trimmedQuery = uiState.searchQuery.trim()
                                val message = if (trimmedQuery.isNotEmpty()) {
                                    "No cameras match \"$trimmedQuery\"."
                                } else {
                                    "Once you upload media with camera metadata, they will appear here."
                                }
                                CollectionEmptyMessage(
                                    icon = Icons.Outlined.CameraAlt,
                                    message = message,
                                    actionLabel = if (trimmedQuery.isNotEmpty()) "Clear search" else null,
                                    onAction = if (trimmedQuery.isNotEmpty()) {
                                        { viewModel.onSearchQueryChanged("") }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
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

@Composable
private fun rememberCameraCoverModel(
    camera: CameraSummary,
    baseUrl: String,
    heightPx: Int,
): Any? = remember(
    camera.coverLocalContentUri,
    camera.thumbnailId,
    camera.coverHasThumbnails,
    baseUrl,
    heightPx,
) {
    if (camera.coverLocalContentUri == null && camera.thumbnailId.isBlank()) {
        null
    } else {
        MediaImageRequests.previewModel(
            localContentUri = camera.coverLocalContentUri,
            cloudId = camera.thumbnailId.takeIf(String::isNotBlank),
            isVideo = false,
            hasThumbnails = camera.coverHasThumbnails,
            baseUrl = baseUrl,
            heightPx = heightPx,
            bypassPlatformThumbnail = false,
        )
    }
}

@Composable
private fun CameraGridCard(
    camera: CameraSummary,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverModel = rememberCameraCoverModel(camera, baseUrl, COLLECTION_GRID_THUMB_HEIGHT_PX)
    val modelTitle = camera.model.trim().ifEmpty { "Unknown Model" }
    val makeLabel = camera.make.trim().ifEmpty { "Unknown Brand" }
    val subtitle = remember(makeLabel, camera.photoCount) {
        "$makeLabel • ${formatCollectionItemCount(camera.photoCount)}"
    }

    CollectionGridCard(
        title = modelTitle,
        subtitle = subtitle,
        onClick = onClick,
        modifier = modifier,
    ) {
        CollectionCoverImage(
            model = coverModel,
            contentDescription = modelTitle,
            placeholderIcon = Icons.Outlined.CameraAlt,
            heightPx = COLLECTION_GRID_THUMB_HEIGHT_PX,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun CameraListRow(
    camera: CameraSummary,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val coverModel = rememberCameraCoverModel(camera, baseUrl, COLLECTION_LIST_THUMB_HEIGHT_PX)
    val modelTitle = camera.model.trim().ifEmpty { "Unknown Model" }
    val makeLabel = camera.make.trim().ifEmpty { "Unknown Brand" }
    val subtitle = remember(makeLabel, camera.photoCount) {
        "$makeLabel • ${formatCollectionItemCount(camera.photoCount)}"
    }

    CollectionListRow(
        title = modelTitle,
        subtitle = subtitle,
        onClick = onClick,
        modifier = modifier,
    ) {
        CollectionCoverImage(
            model = coverModel,
            contentDescription = modelTitle,
            placeholderIcon = Icons.Outlined.CameraAlt,
            placeholderIconSize = 24.dp,
            heightPx = COLLECTION_LIST_THUMB_HEIGHT_PX,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private val CAMERA_SORT_OPTIONS = CameraSortField.entries.toPersistentList()
