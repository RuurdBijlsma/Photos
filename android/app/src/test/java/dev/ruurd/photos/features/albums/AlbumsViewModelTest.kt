package dev.ruurd.photos.features.albums

import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.database.entity.AlbumRole
import dev.ruurd.photos.core.network.CollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.CollectionViewScreen
import dev.ruurd.photos.core.network.InMemoryCollectionViewModePreferencesSource
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `sort selection switches the observed album query`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository()
        val viewModel = AlbumsViewModel(repository, isOnlineFlow = MutableStateFlow(false))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(AlbumSortField.UpdatedAt to SortDirection.Desc, repository.observedSorts.last())

        viewModel.setSort(AlbumSortField.Name, SortDirection.Asc)
        runCurrent()

        assertEquals(AlbumSortField.Name to SortDirection.Asc, repository.observedSorts.last())
        viewModel.clearForTest()
    }

    @Test
    fun `offline refresh keeps cached albums visible and skips the network`() = testScope.runTest {
        val cachedAlbum = AlbumSummary(id = "cached", ownerId = 1, name = "Cached album")
        val repository = AlbumViewModelTestRepository().apply {
            albums.value = listOf(cachedAlbum)
        }
        val viewModel = AlbumsViewModel(repository, isOnlineFlow = MutableStateFlow(false))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.refresh()
        runCurrent()

        assertEquals(listOf(cachedAlbum), viewModel.uiState.value.albums)
        assertTrue(viewModel.uiState.value.isOfflineNotice)
        assertTrue(repository.syncCalls.isEmpty())
        viewModel.clearForTest()
    }

    @Test
    fun `refreshIfOnline syncs when online and ignores silently when offline`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository()
        val isOnline = MutableStateFlow(false)
        val viewModel = AlbumsViewModel(repository, isOnlineFlow = isOnline)
        val messages = mutableListOf<String>()
        backgroundScope.launch { viewModel.messages.collect { messages += it } }
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        viewModel.refreshIfOnline()
        runCurrent()
        assertTrue(repository.syncCalls.isEmpty())
        assertTrue(messages.isEmpty())
        assertTrue(viewModel.uiState.value.isOfflineNotice)

        isOnline.value = true
        runCurrent()
        val syncsAfterOnline = repository.syncCalls.size
        assertEquals(1, syncsAfterOnline)

        viewModel.refreshIfOnline()
        runCurrent()
        assertEquals(2, repository.syncCalls.size)
        viewModel.clearForTest()
    }

    @Test
    fun `blank album name is rejected before repository call`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository()
        val viewModel = AlbumsViewModel(repository)

        val result = viewModel.createAlbum("   ", null, isPublic = false)

        assertFalse(result.isSuccess)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, repository.createCalls)
        viewModel.clearForTest()
    }

    @Test
    fun `filter and local search update filteredAlbums while preserving full albums list`() = testScope.runTest {
        val owned = AlbumSummary(
            id = "owned",
            ownerId = 1,
            name = "Siciliaanse Winter",
            description = "Beach photos",
            userRole = AlbumRole.Owner,
        )
        val shared = AlbumSummary(
            id = "shared",
            ownerId = 2,
            name = "Vakantie Pramen",
            description = "Summer hike in winter gear",
            userRole = AlbumRole.Contributor,
        )
        val legacyOwned = AlbumSummary(
            id = "legacy",
            ownerId = 1,
            name = "Gg",
            userRole = null,
        )
        val repository = AlbumViewModelTestRepository().apply {
            albums.value = listOf(owned, shared, legacyOwned)
        }
        val viewModel = AlbumsViewModel(
            albumRepository = repository,
            isOnlineFlow = MutableStateFlow(false),
            currentUserIdFlow = MutableStateFlow(1),
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertEquals(listOf("owned", "shared", "legacy"), viewModel.uiState.value.filteredAlbums.map { it.id })

        viewModel.selectFilter(AlbumFilter.SHARED_WITH_ME)
        runCurrent()
        assertEquals(listOf("shared"), viewModel.uiState.value.filteredAlbums.map { it.id })
        assertEquals(3, viewModel.uiState.value.albums.size)

        viewModel.selectFilter(AlbumFilter.MY_ALBUMS)
        runCurrent()
        assertEquals(listOf("owned", "legacy"), viewModel.uiState.value.filteredAlbums.map { it.id })

        viewModel.selectFilter(AlbumFilter.ALL)
        viewModel.openSearch()
        viewModel.onSearchQueryChanged("  winter ")
        runCurrent()
        assertTrue(viewModel.uiState.value.isSearchActive)
        assertEquals(listOf("owned", "shared"), viewModel.uiState.value.filteredAlbums.map { it.id })

        viewModel.closeSearch()
        runCurrent()
        assertFalse(viewModel.uiState.value.isSearchActive)
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertEquals(3, viewModel.uiState.value.filteredAlbums.size)

        viewModel.clearForTest()
    }

    @Test
    fun `toggleViewMode switches between grid and list layouts`() = testScope.runTest {
        val repository = AlbumViewModelTestRepository()
        val viewModel = AlbumsViewModel(repository, isOnlineFlow = MutableStateFlow(false))
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertFalse(viewModel.uiState.value.isListView)
        viewModel.toggleViewMode()
        runCurrent()
        assertTrue(viewModel.uiState.value.isListView)
        viewModel.toggleViewMode()
        runCurrent()
        assertFalse(viewModel.uiState.value.isListView)

        viewModel.clearForTest()
    }

    @Test
    fun `view mode is restored from preferences and toggle persists it`() = testScope.runTest {
        val source = InMemoryCollectionViewModePreferencesSource()
        source.setListView(CollectionViewScreen.ALBUMS, true)
        val viewModel = AlbumsViewModel(
            AlbumViewModelTestRepository(),
            isOnlineFlow = MutableStateFlow(false),
            collectionViewModePreferencesSource = source,
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()

        assertTrue(viewModel.uiState.value.isListView)

        viewModel.toggleViewMode()
        runCurrent()
        assertFalse(viewModel.uiState.value.isListView)
        assertFalse(source.preferences.value.isListView(CollectionViewScreen.ALBUMS))

        viewModel.clearForTest()
    }
}

private fun AlbumsViewModel.clearForTest() {
    viewModelScope.cancel()
}
