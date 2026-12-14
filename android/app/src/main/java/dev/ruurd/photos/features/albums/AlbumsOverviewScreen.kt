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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.NumberFormat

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
                AlbumsSearchTopBar(
                    query = uiState.searchQuery,
                    autoFocusPending = searchAutoFocusPending,
                    onAutoFocusConsumed = { searchAutoFocusPending = false },
                    onQueryChange = viewModel::onSearchQueryChanged,
                    onClose = {
                        searchAutoFocusPending = false
                        viewModel.closeSearch()
                    },
                )
            } else {
                AlbumsTopBar(
                    isOnline = uiState.isOnline,
                    isCreatingAlbum = isCreatingAlbum,
                    onBack = {
                        searchAutoFocusPending = false
                        viewModel.closeSearch()
                        onBack()
                    },
                    onSearchClick = {
                        searchAutoFocusPending = true
                        viewModel.openSearch()
                    },
                    onCreateClick = ::requestCreateAlbum,
                )
            }

            AlbumsFilterRow(
                selectedFilter = uiState.selectedFilter,
                onSelectFilter = viewModel::selectFilter,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
            )

            AlbumsSortAndLayoutRow(
                sortField = uiState.sortField,
                sortDirection = uiState.sortDirection,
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
                    val verticalGap = if (uiState.isListView) 12.dp else 20.dp

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 6.dp,
                            bottom = navBarBottom + 24.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                                AlbumsEmptyMessage(
                                    searchQuery = uiState.searchQuery,
                                    selectedFilter = uiState.selectedFilter,
                                    hasAnyAlbums = uiState.albums.isNotEmpty(),
                                    onClearSearch = { viewModel.onSearchQueryChanged("") },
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
private fun AlbumsTopBar(
    isOnline: Boolean,
    isCreatingAlbum: Boolean,
    onBack: () -> Unit,
    onSearchClick: () -> Unit,
    onCreateClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = "Albums",
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 22.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onSearchClick) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search albums",
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        IconButton(onClick = onCreateClick, enabled = !isCreatingAlbum) {
            if (isCreatingAlbum) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "New album",
                    tint = if (isOnline) {
                        MaterialTheme.colorScheme.onBackground
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                )
            }
        }
    }
}

@Composable
private fun AlbumsSearchTopBar(
    query: String,
    autoFocusPending: Boolean,
    onAutoFocusConsumed: () -> Unit,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(autoFocusPending) {
        if (autoFocusPending) {
            focusRequester.requestFocus()
            onAutoFocusConsumed()
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Close search",
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "Search albums",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onBackground,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Clear search",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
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
private fun AlbumsSortAndLayoutRow(
    sortField: AlbumSortField,
    sortDirection: SortDirection,
    isListView: Boolean,
    onSortSelected: (AlbumSortField, SortDirection) -> Unit,
    onToggleViewMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable { sortMenuExpanded = true }
                    .padding(end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.SwapVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = sortField.displayLabel(),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = if (sortDirection == SortDirection.Desc) {
                        Icons.Default.ArrowDownward
                    } else {
                        Icons.Default.ArrowUpward
                    },
                    contentDescription = if (sortDirection == SortDirection.Desc) {
                        "Descending"
                    } else {
                        "Ascending"
                    },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
            }

            DropdownMenu(
                expanded = sortMenuExpanded,
                onDismissRequest = { sortMenuExpanded = false },
            ) {
                AlbumSortField.entries.forEach { field ->
                    DropdownMenuItem(
                        text = { Text(field.displayLabel()) },
                        trailingIcon = if (field == sortField) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            sortMenuExpanded = false
                            val nextDirection = if (field == sortField) {
                                if (sortDirection == SortDirection.Desc) {
                                    SortDirection.Asc
                                } else {
                                    SortDirection.Desc
                                }
                            } else {
                                if (field == AlbumSortField.Name) {
                                    SortDirection.Asc
                                } else {
                                    SortDirection.Desc
                                }
                            }
                            onSortSelected(field, nextDirection)
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            if (sortDirection == SortDirection.Desc) {
                                "Descending"
                            } else {
                                "Ascending"
                            },
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (sortDirection == SortDirection.Desc) {
                                Icons.Default.ArrowDownward
                            } else {
                                Icons.Default.ArrowUpward
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        sortMenuExpanded = false
                        val toggled = if (sortDirection == SortDirection.Desc) {
                            SortDirection.Asc
                        } else {
                            SortDirection.Desc
                        }
                        onSortSelected(sortField, toggled)
                    },
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        IconButton(onClick = onToggleViewMode) {
            Icon(
                imageVector = if (isListView) {
                    Icons.Outlined.GridView
                } else {
                    Icons.AutoMirrored.Filled.FormatListBulleted
                },
                contentDescription = if (isListView) {
                    "Switch to grid view"
                } else {
                    "Switch to list view"
                },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
    val tileShape = RoundedCornerShape(PhotosRadii.NestedCard)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !isCreating, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(tileShape)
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
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.Normal,
            ),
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
    val tileShape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = !isCreating, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(tileShape)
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
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.Normal,
            ),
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
    val coverShape = RoundedCornerShape(PhotosRadii.NestedCard)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(coverShape),
        ) {
            AlbumCoverImage(
                album = album,
                baseUrl = baseUrl,
                modifier = Modifier.fillMaxSize(),
            )

            if (album.isPublic) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(42.dp)
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.36f),
                                1.0f to Color.Transparent,
                            ),
                        ),
                )
                Icon(
                    imageVector = Icons.Outlined.Public,
                    contentDescription = "Public album",
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(18.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = album.name,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 20.sp,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(2.dp))

        Text(
            text = albumCountSubtitle(album.effectiveMediaCount, isShared),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                letterSpacing = 0.1.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
    val coverShape = RoundedCornerShape(12.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumCoverImage(
            album = album,
            baseUrl = baseUrl,
            heightPx = 240,
            placeholderIconSize = 24.dp,
            modifier = Modifier
                .size(64.dp)
                .clip(coverShape),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = album.name,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    letterSpacing = 0.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = albumCountSubtitle(album.effectiveMediaCount, isShared),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    letterSpacing = 0.1.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (album.isPublic) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Outlined.Public,
                contentDescription = "Public album",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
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

@Composable
private fun AlbumsEmptyMessage(
    searchQuery: String,
    selectedFilter: AlbumFilter,
    hasAnyAlbums: Boolean,
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trimmedQuery = searchQuery.trim()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.PhotoLibrary,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        val message = when {
            trimmedQuery.isNotEmpty() -> "No albums match \"$trimmedQuery\"."
            selectedFilter == AlbumFilter.SHARED_WITH_ME -> "No albums have been shared with you yet."
            selectedFilter == AlbumFilter.MY_ALBUMS && hasAnyAlbums -> "You haven't created any albums yet."
            else -> "Create an album to organize and share your photos."
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (trimmedQuery.isNotEmpty()) {
            TextButton(onClick = onClearSearch) {
                Text("Clear search")
            }
        }
    }
}

private fun albumCountSubtitle(count: Int, isShared: Boolean): String {
    val formattedCount = NumberFormat.getIntegerInstance().format(count)
    val unit = if (count == 1) "item" else "items"
    return if (isShared) "$formattedCount $unit • Shared" else "$formattedCount $unit"
}

private val FILTER_CHIP_HEIGHT = 40.dp
private val FILTER_CHIP_OUTER_RADIUS = 20.dp
private val FILTER_CHIP_INNER_RADIUS = 8.dp
