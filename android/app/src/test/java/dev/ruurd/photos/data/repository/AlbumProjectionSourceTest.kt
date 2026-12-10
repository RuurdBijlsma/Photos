package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.AlbumHydratedMedia
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import dev.ruurd.photos.testing.FakeAlbumRepository
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumProjectionSourceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private class FakeReactiveAlbumRepo : FakeAlbumRepository() {
        val hydratedFlow = MutableStateFlow(AlbumHydratedMedia())

        override fun observeAlbumMedia(albumId: String): Flow<AlbumHydratedMedia> = hydratedFlow
    }

    private fun projection(id: String, cloudId: String?) = TimelineMediaProjection(
        id = id,
        cloudId = cloudId,
        localContentUri = null,
        yearMonth = 202606,
        ratio = 1.5f,
        isVideo = false,
        durationMs = null,
        hasThumbnails = true,
        syncStatus = SyncStatus.CLOUD_ONLY,
    )

    @Test
    fun `emits Loading initially then Loaded items and unownedMediaIds`() = runTest(testDispatcher) {
        val repo = FakeReactiveAlbumRepo()
        val source = AlbumProjectionSource(
            albumId = "alb1",
            albumRepository = repo,
            scope = backgroundScope,
            dispatchers = dispatchers,
        )

        assertTrue(source.state.value is TimelineProjectionState.Loading)

        val collectJob = launch { source.state.collect {} }
        runCurrent()

        val initialLoaded = source.state.value as TimelineProjectionState.Loaded
        assertTrue(initialLoaded.items.isEmpty())

        repo.hydratedFlow.value = AlbumHydratedMedia(
            items = persistentListOf(
                projection("cloud_c1", "c1"),
                projection("cloud_c2", "c2"),
            ),
            unownedMediaIds = setOf("cloud_c2"),
        )
        runCurrent()

        val updated = source.state.value as TimelineProjectionState.Loaded
        assertEquals(listOf("cloud_c1", "cloud_c2"), updated.items.map { it.id })
        assertEquals(setOf("cloud_c2"), source.unownedMediaIds.value)

        collectJob.cancel()
    }
}
