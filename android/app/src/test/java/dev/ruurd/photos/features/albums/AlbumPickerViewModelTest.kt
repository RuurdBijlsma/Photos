package dev.ruurd.photos.features.albums

import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.domain.model.AlbumSummary
import dev.ruurd.photos.testing.FakeAlbumRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumPickerViewModelTest {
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
    fun `prepare clears the previous search and filter and stale membership before resolving`() = testScope.runTest {
        val repository = GatedAlbumRepository()
        val viewModel = AlbumPickerViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.setFilter(AlbumFilter.MY_ALBUMS)
        viewModel.onQueryChanged("trip")
        repository.containing = setOf("album_1")
        repository.gate.complete(Unit)
        viewModel.prepare(listOf("cloud_1"))
        runCurrent()
        assertEquals(setOf("album_1"), viewModel.uiState.value.containingAlbumIds)

        // A second opening for another selection must not show the previous one's badges.
        repository.gate = CompletableDeferred()
        viewModel.setFilter(AlbumFilter.SHARED_WITH_ME)
        viewModel.onQueryChanged("beach")
        viewModel.prepare(listOf("cloud_2"))
        runCurrent()

        assertEquals(AlbumFilter.ALL, viewModel.uiState.value.selectedFilter)
        assertEquals("", viewModel.uiState.value.query)
        assertTrue(viewModel.uiState.value.containingAlbumIds.isEmpty())

        repository.containing = setOf("album_2")
        repository.gate.complete(Unit)
        runCurrent()
        assertEquals(setOf("album_2"), viewModel.uiState.value.containingAlbumIds)
    }

    private class GatedAlbumRepository : FakeAlbumRepository() {
        var gate = CompletableDeferred<Unit>()
        var containing: Set<String> = emptySet()

        override fun observeAlbums(
            sortField: AlbumSortField,
            sortDirection: SortDirection,
        ): Flow<List<AlbumSummary>> = flowOf(emptyList())

        override suspend fun albumIdsContaining(mediaIds: List<String>): Set<String> {
            gate.await()
            return containing
        }
    }
}
