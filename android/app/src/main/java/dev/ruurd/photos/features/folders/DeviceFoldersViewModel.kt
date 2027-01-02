package dev.ruurd.photos.features.folders

import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaSelectionController
import dev.ruurd.photos.core.common.SelectionSummary
import dev.ruurd.photos.core.common.selectedAnalyzedCloudIdsOf
import dev.ruurd.photos.core.common.selectionSummaryOf
import dev.ruurd.photos.core.database.dao.DeviceFolderSummary
import dev.ruurd.photos.core.database.entity.DeviceFolderEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.BackupPreferencesSource
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.GridScalePreferencesSource
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.InMemoryGridScalePreferencesSource
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.GridScaleViewer
import dev.ruurd.photos.domain.model.TimelineGridScale
import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.domain.model.UploadTileState
import dev.ruurd.photos.domain.model.uploadTileStates
import dev.ruurd.photos.domain.repository.DeviceFolderRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import dev.ruurd.photos.domain.repository.UploadQueueStore
import dev.ruurd.photos.domain.usecase.CalculateTimelineLayoutUseCase
import dev.ruurd.photos.domain.usecase.DeleteMediaUseCase
import dev.ruurd.photos.domain.usecase.DeleteMode
import dev.ruurd.photos.domain.usecase.EnqueueBackupUseCase
import dev.ruurd.photos.domain.usecase.MediaSelectionUseCase
import dev.ruurd.photos.domain.usecase.TimelineLayoutParams
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DeviceFolderSortField(
    val label: String,
    val defaultDirection: SortDirection,
) {
    ITEM_COUNT("Item count", SortDirection.Desc),
    NAME("Folder name", SortDirection.Asc),
}

@Immutable
data class DeviceFoldersUiState(
    val isLoading: Boolean = true,
    /** Non-empty folders sorted largest first (used by the Collections tab carousel). */
    val folders: ImmutableList<DeviceFolderSummary> = persistentListOf(),
    /** Folders after applying overview sort and search controls. */
    val filteredFolders: ImmutableList<DeviceFolderSummary> = persistentListOf(),
    val sortField: DeviceFolderSortField = DeviceFolderSortField.ITEM_COUNT,
    val sortDirection: SortDirection = SortDirection.Desc,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val isListView: Boolean = false,
    val isAutoBackupEnabled: Boolean = false,
)

/** Folder summaries for the Collections tab's "On this device" strip and overview screen. */
class DeviceFoldersViewModel(
    deviceFolderRepository: DeviceFolderRepository,
    backupPreferencesSource: BackupPreferencesSource,
    private val collectionViewModePreferencesSource: CollectionViewModePreferencesSource =
        InMemoryCollectionViewModePreferencesSource(),
) : ViewModel() {

    private val sortState = MutableStateFlow(DeviceFolderSortField.ITEM_COUNT to SortDirection.Desc)
    private val searchQuery = MutableStateFlow("")
    private val isSearchActive = MutableStateFlow(false)
    private val isListView: Flow<Boolean> = collectionViewModePreferencesSource.preferences
        .map { it.isListView(CollectionViewScreen.DEVICE_FOLDERS) }
        .distinctUntilChanged()

    private val controlsFlow = combine(
        sortState,
        searchQuery,
        isSearchActive,
        isListView,
    ) { (field, direction), query, searching, listView ->
        OverviewControls(
            sortField = field,
            sortDirection = direction,
            searchQuery = query,
            isSearchActive = searching,
            isListView = listView,
        )
    }

    val uiState: StateFlow<DeviceFoldersUiState> = combine(
        deviceFolderRepository.observeFolderSummaries(),
        backupPreferencesSource.preferences,
        controlsFlow,
    ) { folders, prefs, controls ->
        val defaultSorted = sortAndFilterFolders(
            folders = folders,
            field = DeviceFolderSortField.ITEM_COUNT,
            direction = SortDirection.Desc,
            query = "",
        )
        val filtered = sortAndFilterFolders(
            folders = defaultSorted,
            field = controls.sortField,
            direction = controls.sortDirection,
            query = controls.searchQuery,
        )
        DeviceFoldersUiState(
            isLoading = false,
            folders = defaultSorted,
            filteredFolders = filtered,
            sortField = controls.sortField,
            sortDirection = controls.sortDirection,
            searchQuery = controls.searchQuery,
            isSearchActive = controls.isSearchActive,
            isListView = controls.isListView,
            isAutoBackupEnabled = prefs.isAutoBackupEnabled,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceFoldersUiState())

    fun setSort(field: DeviceFolderSortField, direction: SortDirection) {
        sortState.value = field to direction
    }

    fun openSearch() {
        isSearchActive.value = true
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
    }

    fun closeSearch() {
        isSearchActive.value = false
        searchQuery.value = ""
    }

    fun toggleViewMode() {
        val screen = CollectionViewScreen.DEVICE_FOLDERS
        val next = !collectionViewModePreferencesSource.preferences.value.isListView(screen)
        viewModelScope.launch { collectionViewModePreferencesSource.setListView(screen, next) }
    }

    private data class OverviewControls(
        val sortField: DeviceFolderSortField,
        val sortDirection: SortDirection,
        val searchQuery: String,
        val isSearchActive: Boolean,
        val isListView: Boolean,
    )
}

internal fun sortAndFilterFolders(
    folders: List<DeviceFolderSummary>,
    field: DeviceFolderSortField,
    direction: SortDirection,
    query: String,
): ImmutableList<DeviceFolderSummary> {
    val trimmed = query.trim()
    val comparator = when (field) {
        DeviceFolderSortField.ITEM_COUNT -> {
            if (direction == SortDirection.Desc) {
                compareByDescending<DeviceFolderSummary> { it.itemCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            } else {
                compareBy<DeviceFolderSummary> { it.itemCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            }
        }

        DeviceFolderSortField.NAME -> {
            if (direction == SortDirection.Desc) {
                compareByDescending<DeviceFolderSummary, String>(String.CASE_INSENSITIVE_ORDER) {
                    it.displayName
                }.thenByDescending { it.itemCount }
            } else {
                compareBy<DeviceFolderSummary, String>(String.CASE_INSENSITIVE_ORDER) {
                    it.displayName
                }.thenByDescending { it.itemCount }
            }
        }
    }
    return folders
        .asSequence()
        .filter { it.itemCount > 0 }
        .filter {
            trimmed.isEmpty() ||
                it.displayName.contains(trimmed, ignoreCase = true) ||
                it.relativePath.contains(trimmed, ignoreCase = true)
        }
        .sortedWith(comparator)
        .toPersistentList()
}

@Immutable
data class DeviceFolderDetailUiState(
    val isLoading: Boolean = true,
    val layout: TimelineLayoutIndex = TimelineLayoutIndex(),
    val displayName: String? = null,
    val backupEnabled: Boolean = false,
    val isGlobalAutoBackupEnabled: Boolean = true,
    val itemCount: Int = 0,
    val backedUpCount: Int = 0,
)

/**
 * One folder's justified grid. Unlike the main timeline this includes rows hidden from it (duplicate
 * local copies and unbacked-up folders), so the folder always shows its contents.
 */
class DeviceFolderDetailViewModel(
    private val bucketId: String,
    mediaRepository: MediaRepository,
    private val deviceFolderRepository: DeviceFolderRepository,
    private val calculateTimelineLayoutUseCase: CalculateTimelineLayoutUseCase,
    uploadQueueStore: UploadQueueStore,
    dispatchers: AppDispatchers,
    val imageRevisions: StateFlow<ImmutableMap<String, Int>> = MutableStateFlow(persistentMapOf()),
    initialWidthPx: Int = 0,
    initialDensity: Float = 1f,
    backupPreferencesSource: BackupPreferencesSource? = null,
    private val enqueueBackupUseCase: EnqueueBackupUseCase? = null,
    private val selectionUseCase: MediaSelectionUseCase? = null,
    private val gridScalePreferencesSource: GridScalePreferencesSource = InMemoryGridScalePreferencesSource(),
) : ViewModel() {

    private val viewport = MutableStateFlow(
        if (initialWidthPx > 0 && initialDensity > 0f) {
            Viewport(widthPx = initialWidthPx, density = initialDensity)
        } else {
            Viewport()
        },
    )

    /** Multi-selection lives beside [uiState] so toggling it never re-runs the layout pass. */
    val selection = MediaSelectionController()

    private val viewportWithGridScale = combine(
        viewport,
        gridScalePreferencesSource.preferences
            .map { it.gridScale(GridScaleViewer.DEVICE_FOLDER) }
            .distinctUntilChanged(),
    ) { currentViewport, gridScale ->
        currentViewport to gridScale
    }

    private val folder = deviceFolderRepository.observeAllFolders()
        .map { folders -> folders.firstOrNull { it.bucketId == bucketId } }
        .distinctUntilChanged()

    private val globalAutoBackupEnabled = backupPreferencesSource?.preferences
        ?.map { it.isAutoBackupEnabled }
        ?.distinctUntilChanged()
        ?: flowOf(true)

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<DeviceFolderDetailUiState> = combine(
        mediaRepository.getTimelineByBucket(bucketId)
            .distinctUntilChanged()
            .debounceAfterFirst(BACKGROUND_DEBOUNCE_MS),
        viewportWithGridScale,
        folder,
        globalAutoBackupEnabled,
    ) { media, (viewport, gridScale), folder, isGlobalAutoBackup ->
        FolderUiInputs(
            media = media,
            viewport = viewport,
            gridScale = gridScale,
            folder = folder,
            isGlobalAutoBackup = isGlobalAutoBackup,
        )
    }
        .mapLatest { inputs ->
            currentCoroutineContext().ensureActive()
            val media = inputs.media
            val viewport = inputs.viewport
            val gridScale = inputs.gridScale
            val folder = inputs.folder
            val backedUpCount = media.count { it.syncStatus == SyncStatus.SYNCED }
            if (viewport.widthPx <= 0) {
                DeviceFolderDetailUiState(
                    isLoading = true,
                    displayName = folder?.displayName,
                    isGlobalAutoBackupEnabled = inputs.isGlobalAutoBackup,
                    itemCount = media.size,
                    backedUpCount = backedUpCount,
                )
            } else {
                val layout = calculateTimelineLayoutUseCase(
                    media = media,
                    params = TimelineLayoutParams(
                        containerWidthPx = viewport.widthPx,
                        density = viewport.density,
                        desiredRowHeightDp = CalculateTimelineLayoutUseCase.desiredRowHeightDp(
                            viewport.widthPx / viewport.density,
                            gridScale,
                        ),
                        gridScale = gridScale,
                    ),
                )
                currentCoroutineContext().ensureActive()
                DeviceFolderDetailUiState(
                    isLoading = false,
                    layout = layout,
                    displayName = folder?.displayName,
                    backupEnabled = folder?.backupEnabled == true,
                    isGlobalAutoBackupEnabled = inputs.isGlobalAutoBackup,
                    itemCount = media.size,
                    backedUpCount = backedUpCount,
                )
            }
        }
        .flowOn(dispatchers.default)
        .onEach { state ->
            if (!state.isLoading && selection.state.value.isSelectionMode) {
                selection.pruneTo(state.layout.itemOffsets.keys)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceFolderDetailUiState())

    /** Same split as the timeline: progress updates never re-run the layout pass. */
    val uploadStates: StateFlow<ImmutableMap<String, UploadTileState>> = uploadQueueStore.observeAll()
        .map(::uploadTileStates)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), persistentMapOf())

    suspend fun shareSelection(): Intent? = selectionUseCase?.share(selection.state.value.selectedIds.toList())

    /** Grid callbacks; the layout lives here so the composables never handle it for selection. */
    fun startSelection(mediaId: String) = selection.start(mediaId)

    fun extendSelectionTo(mediaId: String) = selection.extendTo(mediaId, uiState.value.layout)

    fun toggleSelection(mediaId: String) = selection.toggle(mediaId)

    fun selectAll() = selection.selectAll(uiState.value.layout)

    fun clearSelection() = selection.clear()

    fun selectionSummary(): SelectionSummary = selectionSummaryOf(uiState.value.layout, selection.state.value.selectedIds)

    fun selectedAnalyzedCloudIds(): List<String> = selectedAnalyzedCloudIdsOf(
        layout = uiState.value.layout,
        selectedIds = selection.state.value.selectedIds,
    )

    fun backUpSelection() {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch { selectionUseCase?.backUp(ids) }
    }

    suspend fun deleteSelection(mode: DeleteMode): Result<DeleteMediaUseCase.Outcome>? {
        val ids = selection.state.value.selectedIds.toList()
        if (ids.isEmpty()) return null
        val result = selectionUseCase?.delete(ids, mode)
        selection.clear()
        return result
    }

    fun onViewportChanged(widthPx: Int, density: Float) {
        if (widthPx <= 0 || density <= 0f) return
        val current = viewport.value
        if (current.widthPx != widthPx || current.density != density) {
            viewport.value = Viewport(widthPx, density)
        }
    }

    /** One pinch step: relayouts immediately, but keeps the disk write for [commitGridScale]. */
    fun previewGridScale(gridScale: TimelineGridScale) {
        if (gridScalePreferencesSource.preferences.value.gridScale(GridScaleViewer.DEVICE_FOLDER) != gridScale) {
            gridScalePreferencesSource.previewGridScale(GridScaleViewer.DEVICE_FOLDER, gridScale)
        }
    }

    /** The pinch settled; persist the scale the user stopped on. */
    fun commitGridScale(gridScale: TimelineGridScale) {
        viewModelScope.launch {
            gridScalePreferencesSource.commitGridScale(GridScaleViewer.DEVICE_FOLDER, gridScale)
        }
    }

    fun setBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            deviceFolderRepository.setBackupEnabled(bucketId, enabled)
            if (enabled) {
                enqueueBackupUseCase?.enqueueAutoBackup()
            }
        }
    }

    private data class Viewport(val widthPx: Int = 0, val density: Float = 1f)

    private data class FolderUiInputs(
        val media: List<TimelineMediaProjection>,
        val viewport: Viewport,
        val gridScale: TimelineGridScale,
        val folder: DeviceFolderEntity?,
        val isGlobalAutoBackup: Boolean,
    )

    private companion object {
        const val BACKGROUND_DEBOUNCE_MS = 150L
    }
}

private fun <T> Flow<T>.debounceAfterFirst(timeoutMs: Long): Flow<T> = channelFlow {
    var isFirst = true
    collectLatest { value ->
        if (isFirst) {
            isFirst = false
            send(value)
        } else {
            delay(timeoutMs)
            send(value)
        }
    }
}
