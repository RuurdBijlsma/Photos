package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The upload list groups active uploads above queued ones; inside each group order is
 * arrival (manual first, then oldest), so items don't jump while their status changes. */
class FakeUploadQueueStoreTest {

    @Test
    fun `observeQueueDetails puts active uploads above queued items`() = runTest {
        val store = FakeUploadQueueStore().apply {
            put(entry("a", createdAtMs = 5L, status = UploadStatus.QUEUED))
            put(entry("b", createdAtMs = 10L, status = UploadStatus.UPLOADING))
            put(entry("c", createdAtMs = 15L, status = UploadStatus.UPLOADED_PENDING_SYNC))
        }

        val ids = store.observeQueueDetails().first().map { it.mediaId }

        assertEquals(listOf("b", "c", "a"), ids)
    }

    @Test
    fun `observeQueueDetails keeps earlier items above later ones within the active section`() = runTest {
        // c started first and already finished uploading; b started later and is still uploading.
        // Arrival order keeps c above b; per-status buckets would flip them.
        val store = FakeUploadQueueStore().apply {
            put(entry("c", createdAtMs = 10L, status = UploadStatus.UPLOADED_PENDING_SYNC))
            put(entry("b", createdAtMs = 20L, status = UploadStatus.UPLOADING))
        }

        val ids = store.observeQueueDetails().first().map { it.mediaId }

        assertEquals(listOf("c", "b"), ids)
    }

    @Test
    fun `observeQueueDetails keeps manual uploads first`() = runTest {
        val store = FakeUploadQueueStore().apply {
            put(entry("auto", createdAtMs = 10L, status = UploadStatus.QUEUED))
            put(entry("manual", createdAtMs = 100L, status = UploadStatus.QUEUED, isManual = true))
        }

        val ids = store.observeQueueDetails().first().map { it.mediaId }

        assertEquals(listOf("manual", "auto"), ids)
    }

    @Test
    fun `observeQueueDetails breaks same-millisecond ties by mediaId`() = runTest {
        val store = FakeUploadQueueStore().apply {
            put(entry("z", createdAtMs = 5L, status = UploadStatus.UPLOADING))
            put(entry("a", createdAtMs = 5L, status = UploadStatus.HASHING))
        }

        val ids = store.observeQueueDetails().first().map { it.mediaId }

        assertEquals(listOf("a", "z"), ids)
    }

    private fun entry(
        mediaId: String,
        createdAtMs: Long,
        status: UploadStatus,
        isManual: Boolean = false,
    ) = UploadQueueEntity(
        mediaId = mediaId,
        localContentUri = "content://media/$mediaId",
        createdAtMs = createdAtMs,
        status = status,
        isManual = isManual,
    )
}
