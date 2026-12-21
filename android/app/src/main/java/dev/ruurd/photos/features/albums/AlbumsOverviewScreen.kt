package dev.ruurd.photos.features.albums

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.ui.components.COLLECTION_LIST_THUMB_HEIGHT_PX
import dev.ruurd.photos.ui.components.CollectionEmptyMessage
import dev.ruurd.photos.ui.components.CollectionGridCard
import dev.ruurd.photos.ui.components.CollectionGridHorizontalGap
import dev.ruurd.photos.ui.components.CollectionGridThumbShape
import dev.ruurd.photos.ui.components.CollectionGridVerticalGap
import dev.ruurd.photos.ui.components.CollectionListRow
import dev.ruurd.photos.ui.components.CollectionListThumbShape
import dev.ruurd.photos.ui.components.CollectionListThumbSize
import dev.ruurd.photos.ui.components.CollectionListVerticalGap
import dev.ruurd.photos.ui.components.CollectionOverviewTopBar
import dev.ruurd.photos.ui.components.CollectionSearchTopBar
import dev.ruurd.photos.ui.components.CollectionSortAndLayoutRow
import dev.ruurd.photos.ui.components.collectionTitleTextStyle
import dev.ruurd.photos.ui.components.formatCollectionItemCount
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AlbumsOverviewScreen(
    viewModel: AlbumsViewModel,
    onBack: () -> Unit,
    onAlbumClick: (albumId: String) -> Unit,
    modifier: Modifier = Modifier,
    onAlbumCreated: (albumId: String) -> Unit = onAlbumClick,
) {
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var isCreatingAlbum by remember { mutableStateOf(false) }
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
        viewModel.refreshIfOnline()
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun requestCreateAlbum() {
        if (!uiState.isOnline) {
            scope.launch {
                snackbarHostState.showSnackbar("Connect to the internet to create an album.")
            }
            return
        }
        if (isCreatingAlbum) return
        isCreatingAlbum = true
        scope.launch {
            try {
                viewModel.createInstantAlbum().fold(
                    onSuccess = { outcome -> onAlbumCreated(outcome.albumId) },
                    onFailure = { error ->
                        snackbarHostState.showSnackbar(
                            if (error is IOException) {
                                "Couldn't reach server. Try again."
                            } else {
                                "Couldn't create album."
                            },
                        )
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                isCreatingAlbum = false
            }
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
                    placeholder = "Search albums",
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
                    title = "Albums",
                    onBack = {
                        searchAutoFocusPending = false
                        viewModel.closeSearch()
                        onBack()
                    },
                    onSearchClick = {
                        searchAutoFocusPending = true
                        viewModel.openSearch()
                    },
                    searchContentDescription = "Search albums",
                    actions = {
                        IconButton(onClick = ::requestCreateAlbum, enabled = !isCreatingAlbum) {
                            if (isCreatingAlbum) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "New album",
                                    tint = if (uiState.isOnline) {
                                        MaterialTheme.colorScheme.onBackground
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    },
                                )
                            }
                        }
                    },
                )
            }

            AlbumsFilterRow(
                selectedFilter = uiState.selectedFilter,
                onSelectFilter = viewModel::selectFilter,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
            )

            CollectionSortAndLayoutRow(
                options = ALBUM_SORT_OPTIONS,
                selectedOption = uiState.sortField,
                sortDirection = uiState.sortDirection,
                optionLabel = AlbumSortField::displayLabel,
                defaultDirectionFor = { field ->
                    if (field == AlbumSortField.Name) SortDirection.Asc else SortDirection.Desc
                },
                isListView = uiState.isListView,
                onSortSelected = viewModel::setSort,
                onToggleViewMode = viewModel::toggleViewMode,
            )

            when {
                (uiState.isLoading || uiState.isRefreshing) && uiState.albums.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                else -> PullToRefreshBox(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = viewModel::refresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val showNewAlbumTile = uiState.searchQuery.isBlank() &&
                        uiState.selectedFilter != AlbumFilter.SHARED_WITH_ME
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
                        if (!uiState.isOnline || uiState.isOfflineNotice) {
                            item(key = "offline_banner", span = { GridItemSpan(maxLineSpan) }) {
                                AlbumsOfflineBanner(isRefreshing = uiState.isRefreshing)
                            }
                        }

                        if (showNewAlbumTile) {
                            item(key = "new_album_tile") {
                                if (uiState.isListView) {
                                    NewAlbumListTile(
                                        isOnline = uiState.isOnline,
                                        isCreating = isCreatingAlbum,
                                        onClick = ::requestCreateAlbum,
                                    )
                                } else {
                                    NewAlbumGridTile(
                                        isOnline = uiState.isOnline,
                                        isCreating = isCreatingAlbum,
                                        onClick = ::requestCreateAlbum,
                                    )
                                }
                            }
                        }

                        items(uiState.filteredAlbums, key = { it.id }) { album ->
                            if (uiState.isListView) {
                                AlbumListRow(
                                    album = album,
                                    baseUrl = uiState.serverUrl,
                                    onClick = { onAlbumClick(album.id) },
                                )
                            } else {
                                AlbumGridCard(
                                    album = album,
                                    baseUrl = uiState.serverUrl,
                                    onClick = { onAlbumClick(album.id) },
                                )
                            }
                        }

                        if (uiState.filteredAlbums.isEmpty()) {
                            item(key = "empty_notice", span = { GridItemSpan(maxLineSpan) }) {
                                val trimmedQuery = uiState.searchQuery.trim()
                                val message = when {
                                    trimmedQuery.isNotEmpty() -> "No albums match \"$trimmedQuery\"."

                                    uiState.selectedFilter == AlbumFilter.SHARED_WITH_ME ->
                                        "No albums have been shared with you yet."

                                    uiState.selectedFilter == AlbumFilter.MY_ALBUMS &&
                                        uiState.albums.isNotEmpty() ->
                                        "You haven't created any albums yet."

                                    else -> "Create an album to organize and share your photos."
                                }
                                CollectionEmptyMessage(
                                    icon = Icons.Outlined.PhotoLibrary,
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
private fun AlbumsFilterRow(
    selectedFilter: AlbumFilter,
    onSelectFilter: (AlbumFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filters = AlbumFilter.entries
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filters.forEachIndexed { index, filter ->
            val selected = filter == selectedFilter
            val isFirst = index == 0
            val isLast = index == filters.lastIndex

            val outerRadius = FILTER_CHIP_OUTER_RADIUS
            val innerRadius = FILTER_CHIP_INNER_RADIUS
            val topStart by animateDpAsState(
                targetValue = if (selected || isFirst) outerRadius else innerRadius,
                label = "album_filter_top_start",
            )
            val bottomStart by animateDpAsState(
                targetValue = if (selected || isFirst) outerRadius else innerRadius,
                label = "album_filter_bottom_start",
            )
            val topEnd by animateDpAsState(
                targetValue = if (selected || isLast) outerRadius else innerRadius,
                label = "album_filter_top_end",
            )
            val bottomEnd by animateDpAsState(
                targetValue = if (selected || isLast) outerRadius else innerRadius,
                label = "album_filter_bottom_end",
            )
            val shape = RoundedCornerShape(
                topStart = topStart,
                topEnd = topEnd,
                bottomEnd = bottomEnd,
                bottomStart = bottomStart,
            )
            val containerColor = if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
            val contentColor = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }

            Surface(
                shape = shape,
                color = containerColor,
                modifier = Modifier
                    .height(FILTER_CHIP_HEIGHT)
                    .clip(shape)
                    .clickable { onSelectFilter(filter) },
            ) {
                Row(
                    modifier = Modifier.padding(
                        start = if (selected) 14.dp else 18.dp,
                        end = 18.dp,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = contentColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun NewAlbumGridTile(
    isOnline: Boolean,
    isCreating: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !isCreating, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(CollectionGridThumbShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (isCreating) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(24.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "New album",
                    tint = if (isOnline) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    },
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "New album",
            style = collectionTitleTextStyle(),
            color = if (isOnline) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun NewAlbumListTile(
    isOnline: Boolean,
    isCreating: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !isCreating, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(CollectionListThumbSize)
                .clip(CollectionListThumbShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (isCreating) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "New album",
                    tint = if (isOnline) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    },
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = "New album",
            style = collectionTitleTextStyle(),
            color = if (isOnline) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AlbumGridCard(
    album: AlbumSummary,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isShared = album.userRole != null && album.userRole != AlbumRole.Owner
    CollectionGridCard(
        title = album.name,
        subtitle = albumCountSubtitle(album.effectiveMediaCount, isShared),
        onClick = onClick,
        coverOverlayIcon = if (album.isPublic) Icons.Outlined.Public else null,
        coverOverlayContentDescription = if (album.isPublic) "Public album" else null,
        modifier = modifier,
    ) {
        AlbumCoverImage(
            album = album,
            baseUrl = baseUrl,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun AlbumListRow(
    album: AlbumSummary,
    baseUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isShared = album.userRole != null && album.userRole != AlbumRole.Owner
    CollectionListRow(
        title = album.name,
        subtitle = albumCountSubtitle(album.effectiveMediaCount, isShared),
        onClick = onClick,
        trailingIcon = if (album.isPublic) Icons.Outlined.Public else null,
        trailingIconContentDescription = if (album.isPublic) "Public album" else null,
        modifier = modifier,
    ) {
        AlbumCoverImage(
            album = album,
            baseUrl = baseUrl,
            heightPx = COLLECTION_LIST_THUMB_HEIGHT_PX,
            placeholderIconSize = 24.dp,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun AlbumsOfflineBanner(
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (isRefreshing) "Refreshing albums…" else "Offline — showing cached albums",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun albumCountSubtitle(count: Int, isShared: Boolean): String {
    val base = formatCollectionItemCount(count)
    return if (isShared) "$base • Shared" else base
}

private val ALBUM_SORT_OPTIONS = AlbumSortField.entries.toPersistentList()
private val FILTER_CHIP_HEIGHT = 40.dp
private val FILTER_CHIP_OUTER_RADIUS = 20.dp
private val FILTER_CHIP_INNER_RADIUS = 8.dp
