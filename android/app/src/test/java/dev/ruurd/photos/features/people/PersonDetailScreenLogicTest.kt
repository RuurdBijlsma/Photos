package dev.ruurd.photos.features.people

import dev.ruurd.photos.domain.model.TimelineLayoutIndex
import dev.ruurd.photos.features.timeline.components.PendingScrollSignal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersonDetailScreenLogicTest {

    @Test
    fun `pending scroll clears even when the media id is missing`() = runTest {
        val signal = PendingScrollSignal()
        signal.request("missing")
        var attempts = 0
        var leadingItemCount = -1
        val job = launch {
            collectPersonPendingScroll(
                signal = signal,
                currentLayout = { TimelineLayoutIndex() },
                scrollToMedia = { _, _, leading ->
                    attempts++
                    leadingItemCount = leading
                },
            )
        }

        advanceUntilIdle()

        assertEquals(1, attempts)
        assertEquals(1, leadingItemCount)
        assertTrue(signal.requests.replayCache.isEmpty())
        job.cancel()
    }
}
