package dev.ruurd.photos.features.explore

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.R
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.ui.theme.PhotosRadii
import java.text.NumberFormat
import java.util.Locale

internal const val EXPLORE_BROWSER_LEADING_ITEM_COUNT = 4
private const val LOAD_MORE_THRESHOLD = 8
private const val TABLE_SKELETON_COUNT = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    viewModel: ExploreViewModel,
    listState: LazyListState,
    onOpenMap: () -> Unit,
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    hiddenMediaId: String? = null,
    snackbarHostState: SnackbarHostState? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val pullRefreshState = rememberPullToRefreshState()
    val numberFormat = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(viewModel, snackbarHostState) {
        val host = snackbarHostState ?: return@LaunchedEffect
        viewModel.messages.collect { message ->
            host.showSnackbar(message)
        }
    }

    val shouldLoadMore by remember(listState) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > EXPLORE_BROWSER_LEADING_ITEM_COUNT &&
                lastVisible >= totalItems - LOAD_MORE_THRESHOLD
        }
    }

    LaunchedEffect(
        shouldLoadMore,
        uiState.tableItems.size,
        uiState.hasMoreTableItems,
        uiState.isTableLoading,
        uiState.isTableLoadingMore,
        uiState.isOnline,
    ) {
        if (
            shouldLoadMore &&
            uiState.hasMoreTableItems &&
            !uiState.isTableLoading &&
            !uiState.isTableLoadingMore &&
            uiState.isOnline
        ) {
            viewModel.loadMore()
        }
    }

    PullToRefreshBox(
        state = pullRefreshState,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullRefreshState,
                isRefreshing = uiState.isRefreshing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = contentPadding.calculateTopPadding()),
            )
        },
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "explore_map_card") {
                ExploreMapCard(
                    onClick = onOpenMap,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            item(key = "explore_histograms") {
                ExploreHistogramsSection(
                    histograms = uiState.histograms,
                    isLoading = uiState.isHistogramsLoading,
                    isOnline = uiState.isOnline,
                    errorMessage = uiState.histogramsErrorMessage,
                    onRetry = viewModel::retryHistograms,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            item(key = "explore_catalog_header") {
                ExploreCatalogHeader(
                    totalCount = uiState.tableTotal,
                    hasLoadedOnce = uiState.hasLoadedTableOnce,
                    numberFormat = numberFormat,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }

            item(key = "explore_sort_chips") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ExploreSortChipsRow(
                        selectedField = uiState.sortField,
                        direction = uiState.sortDirection,
                        onChipClick = viewModel::onSortFieldClicked,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .padding(horizontal = 16.dp),
                    ) {
                        if (uiState.isTableLoading && uiState.tableItems.isNotEmpty()) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                                    .align(Alignment.Center),
                            )
                        }
                    }
                }
            }

            if (uiState.tableItems.isNotEmpty()) {
                val isReloadingTable = uiState.isTableLoading
                items(
                    items = uiState.tableItems,
                    key = { it.id },
                ) { item ->
                    val projRef = uiState.projectionRefsByCloudId[item.id]
                    val projectionId = projRef?.projectionId ?: "cloud_${item.id}"
                    ExploreBrowserRow(
                        item = item,
                        projectionId = projectionId,
                        localContentUri = projRef?.localContentUri,
                        serverUrl = uiState.serverUrl,
                        sortField = uiState.sortField,
                        isHidden = hiddenMediaId == projectionId,
                        onClick = { sourceRect, sourceCorners ->
                            if (isReloadingTable) return@ExploreBrowserRow
                            val resolvedId = viewModel.resolveProjectionId(item.id) ?: return@ExploreBrowserRow
                            onMediaClick(resolvedId, sourceRect, sourceCorners)
                        },
                        modifier = Modifier.graphicsLayer {
                            alpha = if (isReloadingTable) 0.5f else 1f
                        },
                    )
                }

                if (uiState.isTableLoadingMore) {
                    item(key = "explore_load_more_spinner") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        }
                    }
                }
            } else if (uiState.isTableLoading) {
                items(
                    count = TABLE_SKELETON_COUNT,
                    key = { index -> "explore_skeleton_$index" },
                ) {
                    ExploreBrowserSkeletonRow()
                }
            } else if (!uiState.isOnline) {
                item(key = "explore_table_offline") {
                    ExploreCatalogStatusCard(
                        icon = Icons.Outlined.CloudOff,
                        message = ExploreViewModel.TABLE_OFFLINE_LOAD_MESSAGE,
                        onRetry = null,
                    )
                }
            } else if (uiState.tableErrorMessage != null) {
                item(key = "explore_table_error") {
                    ExploreCatalogStatusCard(
                        icon = Icons.Outlined.ErrorOutline,
                        message = uiState.tableErrorMessage ?: ExploreViewModel.TABLE_LOAD_ERROR_MESSAGE,
                        onRetry = viewModel::retryTable,
                    )
                }
            } else if (uiState.hasLoadedTableOnce) {
                item(key = "explore_table_empty") {
                    ExploreCatalogStatusCard(
                        icon = Icons.Outlined.PhotoLibrary,
                        message = "No catalog items found yet.",
                        onRetry = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExploreCatalogHeader(
    totalCount: Long,
    hasLoadedOnce: Boolean,
    numberFormat: NumberFormat,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Media Catalog",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (hasLoadedOnce) {
            val suffix = if (totalCount == 1L) "item" else "items"
            Text(
                text = "${numberFormat.format(totalCount)} $suffix",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ExploreCatalogStatusCard(
    icon: ImageVector,
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.Card),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (onRetry != null) {
                Spacer(modifier = Modifier.height(2.dp))
                OutlinedButton(onClick = onRetry) {
                    Text(text = "Retry")
                }
            }
        }
    }
}

@Composable
private fun ExploreMapCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(PhotosRadii.Card)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(132.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        Image(
            painter = painterResource(id = R.drawable.map_preview),
            contentDescription = "Map",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.4f to Color.Black.copy(alpha = 0.25f),
                        1.0f to Color.Black.copy(alpha = 0.78f),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Map",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Browse geotagged photos on a map",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
