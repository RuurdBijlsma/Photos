package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UploadSummaryTest {

    private fun entry(
        mediaId: String = "local_1",
        status: UploadStatus,
        totalBytes: Long = 1_000L,
        bytesUploaded: Long = 0L,
    ) = UploadQueueEntity(
        mediaId = mediaId,
        localContentUri = "content://media/external/images/media/1",
        totalBytes = totalBytes,
        bytesUploaded = bytesUploaded,
        status = status,
    )

    @Test
    fun `uploading tile reports determinate progress`() {
        val states = uploadTileStates(listOf(entry(status = UploadStatus.UPLOADING, bytesUploaded = 250L)))
        assertEquals(0.25f, states.getValue("local_1").progress)
    }

    @Test
    fun `queued and pending sync tiles stay indeterminate`() {
        val states = uploadTileStates(
            listOf(
                entry(mediaId = "a", status = UploadStatus.QUEUED),
                entry(mediaId = "b", status = UploadStatus.UPLOADED_PENDING_SYNC),
            ),
        )
        assertNull(states.getValue("a").progress)
        assertNull(states.getValue("b").progress)
    }

    @Test
    fun `backup summary counts queue statuses`() {
        val summary = backupSummaryOf(
            listOf(
                entry(mediaId = "a", status = UploadStatus.QUEUED),
                entry(mediaId = "b", status = UploadStatus.HASHING),
                entry(mediaId = "c", status = UploadStatus.UPLOADING, bytesUploaded = 500L),
                entry(mediaId = "d", status = UploadStatus.FAILED),
            ),
        )
        assertEquals(1, summary.queuedCount)
        assertEquals(2, summary.activeCount)
        assertEquals(1, summary.failedCount)
        assertEquals(0.5f, summary.activeProgress)
    }

    @Test
    fun `empty queue reports nothing to do`() {
        val summary = backupSummaryOf(emptyList())
        assertEquals(false, summary.hasWork)
        assertNull(summary.activeProgress)
    }
}
