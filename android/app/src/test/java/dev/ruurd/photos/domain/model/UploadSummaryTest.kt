package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.database.entity.UploadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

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

    @Test
    fun `formatBytes formats byte magnitudes cleanly`() {
        assertEquals("0 B", UploadActivityFormatting.formatBytes(0L))
        assertEquals("512 B", UploadActivityFormatting.formatBytes(512L))
        assertEquals("1.5 KB", UploadActivityFormatting.formatBytes(1536L))
        assertEquals("5.0 MB", UploadActivityFormatting.formatBytes(5L * 1024L * 1024L))
        assertEquals("1.5 GB", UploadActivityFormatting.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun `humanReadableError maps common TUS and network failures`() {
        assertEquals("Upload failed", UploadActivityFormatting.humanReadableError(null))
        assertEquals("File exceeds server size limit", UploadActivityFormatting.humanReadableError("TUS create failed: HTTP 413"))
        assertEquals("Unsupported media format", UploadActivityFormatting.humanReadableError("TUS create failed: HTTP 415"))
        assertEquals("Rejected by server", UploadActivityFormatting.humanReadableError("TUS create failed: HTTP 422"))
        assertEquals("Authentication required", UploadActivityFormatting.humanReadableError("TUS create failed: HTTP 401"))
        assertEquals("Server error — tap retry", UploadActivityFormatting.humanReadableError("TUS PATCH failed: HTTP 502"))
        assertEquals(
            "Uploaded, waiting for server indexing",
            UploadActivityFormatting.humanReadableError("Uploaded file never appeared on the server"),
        )
        assertEquals("Connection timed out", UploadActivityFormatting.humanReadableError("SocketTimeoutException: timed out"))
        assertEquals("Couldn't reach server", UploadActivityFormatting.humanReadableError("Unable to resolve host"))
        assertEquals("Custom error", UploadActivityFormatting.humanReadableError("Custom error"))
    }

    @Test
    fun `formatTimestamp formats relative, today, yesterday, and calendar dates`() {
        val zone = ZoneId.of("UTC")
        val nowMs = LocalDateTime.of(2026, 12, 3, 14, 0, 0).atZone(zone).toInstant().toEpochMilli()

        assertEquals(
            "Just now",
            UploadActivityFormatting.formatTimestamp(nowMs - 20_000L, nowMs, zone, Locale.ENGLISH),
        )
        assertEquals(
            "12m ago",
            UploadActivityFormatting.formatTimestamp(nowMs - 12 * 60_000L, nowMs, zone, Locale.ENGLISH),
        )
        val earlierToday = LocalDateTime.of(2026, 12, 3, 9, 15, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(
            "Today, 09:15",
            UploadActivityFormatting.formatTimestamp(earlierToday, nowMs, zone, Locale.ENGLISH),
        )
        val yesterday = LocalDateTime.of(2026, 12, 2, 19, 30, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(
            "Yesterday, 19:30",
            UploadActivityFormatting.formatTimestamp(yesterday, nowMs, zone, Locale.ENGLISH),
        )
        val sameYear = LocalDateTime.of(2026, 10, 14, 8, 5, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(
            "14 Oct, 08:05",
            UploadActivityFormatting.formatTimestamp(sameYear, nowMs, zone, Locale.ENGLISH),
        )
        val lastYear = LocalDateTime.of(2025, 6, 1, 12, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(
            "1 Jun 2025, 12:00",
            UploadActivityFormatting.formatTimestamp(lastYear, nowMs, zone, Locale.ENGLISH),
        )
    }
}
