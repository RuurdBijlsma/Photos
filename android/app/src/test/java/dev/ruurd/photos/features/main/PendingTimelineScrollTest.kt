package dev.ruurd.photos.features.main

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingTimelineScrollTest {

    @Test
    fun `keeps waiting while stage 1 layout misses an item the projection still contains`() {
        val state = TimelineProjectionState.Loaded(projection("p1", "p5"))

        assertFalse(isPendingTimelineScrollMissing("p5", state))
    }

    @Test
    fun `clears the jump once the projection no longer contains the item`() {
        val state = TimelineProjectionState.Loaded(projection("p1", "p2"))

        assertTrue(isPendingTimelineScrollMissing("p5", state))
    }

    @Test
    fun `keeps waiting while the projection is still loading`() {
        assertFalse(isPendingTimelineScrollMissing("p5", TimelineProjectionState.Loading))
    }

    private fun projection(vararg ids: String) = persistentListOf(
        *ids.map { id ->
            TimelineMediaProjection(
                id = id,
                cloudId = null,
                localContentUri = null,
                yearMonth = 202611,
                ratio = 1f,
                isVideo = false,
                durationMs = null,
                hasThumbnails = true,
                syncStatus = SyncStatus.SYNCED,
            )
        }.toTypedArray(),
    )
}
