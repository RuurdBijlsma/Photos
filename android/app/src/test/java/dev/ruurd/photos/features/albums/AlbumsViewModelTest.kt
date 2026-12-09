package dev.ruurd.photos.features.albums

import androidx.lifecycle.viewModelScope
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
}

private fun AlbumsViewModel.clearForTest() {
    viewModelScope.cancel()
}
