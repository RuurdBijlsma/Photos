package dev.ruurd.photos.features.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.common.MediaSelectionState
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.domain.model.SearchFilters
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.features.albums.AlbumPickerActions
import dev.ruurd.photos.features.albums.AlbumPickerUiState
import dev.ruurd.photos.features.main.components.rememberPullToRefreshState
import dev.ruurd.photos.features.timeline.components.JustifiedMediaGrid
import dev.ruurd.photos.features.timeline.components.SelectionChrome
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    listState: LazyListState,
    statusBarHeight: Dp,
    bottomInset: Dp,
    selectionState: State<MediaSelectionState>,
    isSelectionMode: Boolean,
    albumPickerState: AlbumPickerUiState,
    albumPickerActions: AlbumPickerActions,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onMediaClick: (
        mediaId: String,
        sourceRect: Rect?,
        sourceCorners: TileCornerRadii,
    ) -> Unit,
    onOpenAlbum: (albumId: String) -> Unit,
    onOpenPerson: (personId: String) -> Unit,
    onOpenLocation: (locationKey: String) -> Unit,
    onAlbumCreated: (albumId: String) -> Unit,
    onUndoAvailable: (DeleteMediaUseCase.Outcome) -> Unit,
    modifier: Modifier = Modifier,
    hiddenMediaId: String? = null,
    onFindSimilar: ((cloudIds: List<String>) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsState()
    val imageRevisions by viewModel.imageRevisions.collectAsState()
    val uploadStates by viewModel.uploadStates.collectAsState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()
    var showFilterSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.onSearchTabOpened()
        if (!viewModel.uiState.value.isSimilarMode && !isSelectionMode) {
            withFrameNanos { }
            focusRequester.requestFocus()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is SearchEvent.OpenAlbum -> onOpenAlbum(event.albumId)
                is SearchEvent.OpenPerson -> onOpenPerson(event.personId)
                is SearchEvent.OpenLocation -> onOpenLocation(event.locationKey)
                is SearchEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    // Back precedence: suggestions overlay dismisses before tab-back (declared in MainScreen).
    // Selection clear is declared inside MainScreen after SearchScreen so it wins over both.
    BackHandler(enabled = uiState.isSuggestionsFocused) {
        viewModel.dismissSuggestions()
    }

    // A new query, filter set or sort swaps in a wholly different result set; reset to the top so
    // the sort header and first rows are visible instead of a stale scroll offset. Pull-to-refresh
    // keeps the same request, so it doesn't retrigger this.
    LaunchedEffect(uiState.activeQuery, uiState.filters, uiState.sortBy) {
        listState.scrollToItem(0)
    }

    val pullToRefreshState = rememberPullToRefreshState(
        isOnline = uiState.isOnline,
        isRefreshing = uiState.isRefreshing,
        onRefresh = viewModel::refresh,
        onOfflineRefresh = {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("You're offline. Connect to refresh search results.")
            }
        },
    )

    val showFilterChipsRow = !uiState.isSuggestionsFocused && uiState.filters.hasActiveFilters
    val showSeedStrip = uiState.isSimilarMode && !uiState.isSuggestionsFocused
    val showLanding = uiState.contentState == SearchContentState.IDLE && !uiState.isSimilarMode
    val chromeBarHeight = SearchTopBarHeight +
        (if (showFilterChipsRow) SearchFilterChipsRowHeight else 0.dp) +
        (if (showSeedStrip) SimilarSeedStripHeight else 0.dp)
    val topContentPadding = statusBarHeight + chromeBarHeight

    val openFilters = {
        viewModel.dismissSuggestions()
        viewModel.ensureFilterRangesLoaded(force = false)
        showFilterSheet = true
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (showLanding) {
            SearchLandingContent(
                placeholderSuggestion = uiState.placeholderSuggestion,
                recentHistory = uiState.recentHistory,
                people = uiState.landingPeople,
                availableMonths = uiState.filterRanges?.availableMonths ?: persistentListOf(),
                baseUrl = uiState.serverUrl,
                topPadding = statusBarHeight + SearchTopBarHeight,
                bottomPadding = bottomInset,
                onPersonClick = { personId ->
                    viewModel.applyFilters(SearchFilters(personIds = persistentListOf(personId)))
                },
                onApplyFilters = viewModel::applyFilters,
                onHistoryClick = viewModel::onHistoryChipClicked,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            JustifiedMediaGrid(
                layout = uiState.layout,
                listState = listState,
                baseUrl = uiState.serverUrl,
                isLoading = false,
                imageRevisions = imageRevisions,
                uploadStates = uploadStates,
                onViewportChanged = viewModel::onViewportChanged,
                onMediaClick = onMediaClick,
                contentPadding = PaddingValues(top = topContentPadding, bottom = bottomInset),
                leadingContent = if (uiState.hasSearched && !uiState.isFilterOnlyBrowse) {
                    {
                        SearchSortHeader(
                            effectiveSortBy = uiState.effectiveSortBy,
                            onSortByChange = viewModel::setSortBy,
                        )
                    }
                } else {
                    null
                },
                topBarHeight = chromeBarHeight,
                topBarVisible = true,
                datePillTopPadding = topContentPadding,
                isOnline = uiState.isOnline,
                hiddenMediaId = hiddenMediaId,
                pullToRefreshState = pullToRefreshState,
                selection = selectionState,
                isSelectionMode = isSelectionMode,
                onSelectionStart = viewModel::startSelection,
                onSelectionExtend = viewModel::extendSelectionTo,
                onToggleSelection = viewModel::toggleSelection,
                gridScale = uiState.layout.gridScale,
                onGridScaleChange = viewModel::previewGridScale,
                onGridScaleCommit = viewModel::commitGridScale,
                onNearEnd = viewModel::loadMore,
                trailingContent = if (uiState.isLoadingMore) {
                    {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        }
                    }
                } else {
                    null
                },
                emptyContent = {
                    SearchEmptyOrStatusContent(
                        contentState = uiState.contentState,
                        activeQuery = uiState.activeQuery,
                        isSimilarMode = uiState.isSimilarMode,
                        hasActiveFilters = uiState.filters.hasActiveFilters,
                        errorMessage = uiState.errorMessage,
                        onRetry = viewModel::retry,
                        onClearFilters = viewModel::clearAllFilters,
                        onAdjustSearch = { focusRequester.requestFocus() },
                    )
                },
            )
        }

        if (uiState.isSuggestionsFocused && uiState.queryText.isNotBlank()) {
            SearchSuggestionsPanel(
                query = uiState.queryText,
                suggestions = uiState.suggestions,
                recentHistory = uiState.recentHistory,
                baseUrl = uiState.serverUrl,
                topPadding = statusBarHeight + SearchTopBarHeight,
                bottomPadding = SearchBottomBarHeight,
                onSearchSubmit = viewModel::submitSearch,
                onSuggestionClick = viewModel::onSuggestionClicked,
                onHistoryClick = viewModel::onHistoryChipClicked,
                onRemoveHistoryItem = viewModel::removeHistoryItem,
                onClearHistory = viewModel::clearHistory,
            )
        }

        SearchTopBar(
            title = uiState.activeQuery.takeIf { !uiState.isSuggestionsFocused && it.isNotBlank() },
            statusBarHeight = statusBarHeight,
            onBack = {
                if (uiState.isSuggestionsFocused) {
                    viewModel.dismissSuggestions()
                } else {
                    onBack()
                }
            },
            activeFilterCount = uiState.filters.activeFilterCount,
            onOpenFilters = if (isSelectionMode) null else openFilters,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusBarHeight + SearchTopBarHeight)
                .align(Alignment.TopCenter),
        ) {
            if (showSeedStrip) {
                SimilarSeedStrip(
                    seedIds = uiState.similarIds,
                    baseUrl = uiState.serverUrl,
                    onClear = onBack,
                )
            }

            if (showFilterChipsRow) {
                SearchFilterChipsRow(
                    filters = uiState.filters,
                    filterRanges = uiState.filterRanges,
                    onClearDateFilter = viewModel::clearDateFilter,
                    onClearMediaTypeFilter = viewModel::clearMediaTypeFilter,
                    onClearPeopleFilter = viewModel::clearPeopleFilter,
                    onClearCountriesFilter = viewModel::clearCountriesFilter,
                    onClearNegativeQueryFilter = viewModel::clearNegativeQueryFilter,
                    onClearAllFilters = viewModel::clearAllFilters,
                    onOpenFilters = openFilters,
                )
            }

            if (uiState.isLoading && uiState.itemCount > 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        if (!isSelectionMode) {
            SearchBottomBar(
                query = uiState.queryText,
                placeholderSuggestion = uiState.placeholderSuggestion,
                isFocused = uiState.isSuggestionsFocused,
                focusRequester = focusRequester,
                onQueryChange = viewModel::onQueryChanged,
                onFocusChange = viewModel::onSuggestionsFocusChanged,
                onSearchSubmit = viewModel::submitSearch,
                onClearQuery = viewModel::clearQuery,
                hasResults = uiState.itemCount > 0,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(
                        WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
                    ),
            )
        }

        if (showFilterSheet) {
            SearchFilterSheet(
                initialFilters = uiState.filters,
                filterRanges = uiState.filterRanges,
                monthCounts = uiState.monthCounts,
                isRangesLoading = uiState.isFilterRangesLoading,
                rangesError = uiState.filterRangesError,
                personClusterIds = uiState.personClusterIds,
                baseUrl = uiState.serverUrl,
                onRetryLoadRanges = { viewModel.ensureFilterRangesLoaded(force = true) },
                onApply = viewModel::applyFilters,
                onDismiss = { showFilterSheet = false },
            )
        }

        if (isSelectionMode) {
            SelectionChrome(
                selection = selectionState,
                summary = viewModel::selectionSummary,
                snackbarHostState = snackbarHostState,
                snackbarScope = coroutineScope,
                albumPickerState = albumPickerState,
                albumPickerActions = albumPickerActions,
                onShare = viewModel::shareSelection,
                onBackUp = viewModel::backUpSelection,
                onDelete = viewModel::deleteSelection,
                isOnline = uiState.isOnline,
                onUndoAvailable = onUndoAvailable,
                onSelectAll = viewModel::selectAll,
                onClear = viewModel::clearSelection,
                onFindSimilar = onFindSimilar?.let { callback ->
                    {
                        val cloudIds = viewModel.selectedAnalyzedCloudIds()
                        if (cloudIds.isNotEmpty()) {
                            viewModel.clearSelection()
                            callback(cloudIds)
                        }
                    }
                },
                onOpenAlbum = onOpenAlbum,
                onAlbumCreated = onAlbumCreated,
            )
        }
    }
}

@Composable
private fun SearchEmptyOrStatusContent(
    contentState: SearchContentState,
    activeQuery: String,
    isSimilarMode: Boolean,
    hasActiveFilters: Boolean,
    errorMessage: String?,
    onRetry: () -> Unit,
    onClearFilters: () -> Unit,
    onAdjustSearch: () -> Unit,
) {
    when (contentState) {
        SearchContentState.LOADING -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = if (isSimilarMode) {
                        "Finding similar images…"
                    } else if (activeQuery.isNotBlank()) {
                        "Searching for “$activeQuery”…"
                    } else {
                        "Searching…"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }

        SearchContentState.OFFLINE -> {
            StatusPlaceholder(
                icon = Icons.Default.CloudOff,
                title = "You're offline",
                subtitle = "Connect to search your library.",
                primaryActionLabel = "Retry",
                onPrimaryAction = onRetry,
            )
        }

        SearchContentState.ERROR -> {
            StatusPlaceholder(
                icon = Icons.Default.ErrorOutline,
                title = "Something went wrong",
                subtitle = errorMessage ?: "Couldn't load search results.",
                primaryActionLabel = "Retry",
                onPrimaryAction = onRetry,
            )
        }

        SearchContentState.EMPTY_RESULTS -> {
            StatusPlaceholder(
                icon = Icons.Default.SearchOff,
                title = "No results found",
                subtitle = if (activeQuery.isNotBlank()) {
                    "No matches for “$activeQuery”. Try a different search term or fewer filters."
                } else if (hasActiveFilters) {
                    "No photos match the selected filters."
                } else {
                    "Try adjusting your search."
                },
                primaryActionLabel = if (hasActiveFilters) "Clear filters" else null,
                onPrimaryAction = if (hasActiveFilters) onClearFilters else null,
                secondaryActionLabel = "Adjust search",
                onSecondaryAction = onAdjustSearch,
            )
        }

        SearchContentState.IDLE,
        SearchContentState.RESULTS,
        -> Unit
    }
}

@Composable
private fun StatusPlaceholder(
    icon: ImageVector,
    title: String,
    subtitle: String,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (primaryActionLabel != null && onPrimaryAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onPrimaryAction) {
                Text(text = primaryActionLabel)
            }
        }
        if (secondaryActionLabel != null && onSecondaryAction != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onSecondaryAction) {
                Text(text = secondaryActionLabel)
            }
        }
    }
}
