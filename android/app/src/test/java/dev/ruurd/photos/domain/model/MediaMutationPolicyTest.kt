package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.dto.PatchField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class MediaMutationPolicyTest {

    private fun item(
        id: String = "cloud_c1",
        cloudId: String? = "c1",
        localContentUri: String? = null,
        isVideo: Boolean = false,
        syncStatus: SyncStatus = SyncStatus.CLOUD_ONLY,
    ) = TimelineMediaProjection(
        id = id,
        cloudId = cloudId,
        localContentUri = localContentUri,
        yearMonth = 202611,
        ratio = 2f,
        isVideo = isVideo,
        durationMs = null,
        hasThumbnails = true,
        syncStatus = syncStatus,
    )

    private val photo = MediaDetails(cloudId = "c1", mimeType = "image/jpeg", width = 4000, height = 2000)

    @Test
    fun `exif orientation maps to its display rotation`() {
        assertEquals(0, MediaMutationPolicy.rotationDegrees(1))
        assertEquals(180, MediaMutationPolicy.rotationDegrees(3))
        assertEquals(90, MediaMutationPolicy.rotationDegrees(6))
        assertEquals(270, MediaMutationPolicy.rotationDegrees(8))
        // Mirrored orientations keep their rotation component.
        assertEquals(90, MediaMutationPolicy.rotationDegrees(5))
        assertEquals(270, MediaMutationPolicy.rotationDegrees(7))
    }

    @Test
    fun `rotation maps back to a non-mirrored exif orientation`() {
        assertEquals(1, MediaMutationPolicy.orientationForDegrees(0))
        assertEquals(6, MediaMutationPolicy.orientationForDegrees(90))
        assertEquals(3, MediaMutationPolicy.orientationForDegrees(180))
        assertEquals(8, MediaMutationPolicy.orientationForDegrees(270))
        assertEquals(6, MediaMutationPolicy.orientationForDegrees(450))
        assertEquals(8, MediaMutationPolicy.orientationForDegrees(-90))
    }

    @Test
    fun `8-entry table rotates standard and mirrored orientations like web`() {
        assertEquals(6, MediaMutationPolicy.rotatedOrientationByDegrees(1, 90))
        assertEquals(3, MediaMutationPolicy.rotatedOrientationByDegrees(6, 90))
        assertEquals(8, MediaMutationPolicy.rotatedOrientationByDegrees(6, 180))
        assertEquals(1, MediaMutationPolicy.rotatedOrientationByDegrees(6, 270))

        // Mirrored orientations preserve mirroring across clockwise turns.
        assertEquals(5, MediaMutationPolicy.rotatedOrientationByDegrees(2, 90))
        assertEquals(4, MediaMutationPolicy.rotatedOrientationByDegrees(5, 90))
        assertEquals(7, MediaMutationPolicy.rotatedOrientationByDegrees(4, 90))
        assertEquals(2, MediaMutationPolicy.rotatedOrientationByDegrees(7, 90))
    }

    @Test
    fun `ratio only flips for quarter turns`() {
        assertEquals(0.5f, MediaMutationPolicy.rotatedRatio(2f, baseDegrees = 0, targetDegrees = 90), 0.0001f)
        assertEquals(2f, MediaMutationPolicy.rotatedRatio(2f, baseDegrees = 0, targetDegrees = 180), 0.0001f)
        assertEquals(2f, MediaMutationPolicy.rotatedRatio(2f, baseDegrees = 0, targetDegrees = 0), 0.0001f)
        assertEquals(0.5f, MediaMutationPolicy.rotatedRatio(2f, baseDegrees = 270, targetDegrees = 0), 0.0001f)
        assertEquals(0.5f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 90), 0.0001f)
        assertEquals(2f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 180), 0.0001f)
    }

    @Test
    fun `optimistic rotation scales a quarter-turned photo back into the screen`() {
        // Portrait screen, landscape photo: rotating it still fits.
        assertEquals(
            1f,
            MediaMutationPolicy.optimisticRotationScale(1000f, 2000f, ratio = 2f, degrees = 90),
            0.0001f,
        )
        // Portrait photo on a portrait screen: the quarter turn needs a 0.5 scale.
        assertEquals(
            0.5f,
            MediaMutationPolicy.optimisticRotationScale(1000f, 2000f, ratio = 0.5f, degrees = 90),
            0.0001f,
        )
        assertEquals(
            1f,
            MediaMutationPolicy.optimisticRotationScale(1000f, 2000f, ratio = 0.5f, degrees = 180),
            0.0001f,
        )
    }

    @Test
    fun `rotate is offered only for still, decodable, non-panorama photos that are not missing`() {
        assertTrue(MediaMutationPolicy.canRotate(item(), photo, localInfo = null, isOnline = true))
        assertTrue(MediaMutationPolicy.isRotateVisible(item(), photo, localInfo = null, isOnline = true))
        assertFalse(
            "offline",
            MediaMutationPolicy.canRotate(item(), photo, localInfo = null, isOnline = false),
        )
        assertFalse(
            "offline synced is hidden",
            MediaMutationPolicy.isRotateVisible(
                item(localContentUri = "content://media/1", syncStatus = SyncStatus.SYNCED),
                photo,
                localInfo = null,
                isOnline = false,
            ),
        )
        assertFalse(
            "video",
            MediaMutationPolicy.canRotate(
                item(isVideo = true),
                photo.copy(isVideo = true),
                localInfo = null,
                isOnline = true,
            ),
        )
        assertFalse(
            "missing",
            MediaMutationPolicy.isRotateVisible(
                item(),
                photo.copy(missingSince = "2026-01-01"),
                localInfo = null,
                isOnline = true,
            ),
        )
        assertFalse(
            "panorama",
            MediaMutationPolicy.isRotateVisible(
                item(),
                photo.copy(usePanoramaViewer = true),
                localInfo = null,
                isOnline = true,
            ),
        )
        assertFalse(
            "tiff",
            MediaMutationPolicy.isRotateVisible(item(), photo.copy(mimeType = "image/tiff"), localInfo = null, true),
        )
        assertFalse(
            "no mime",
            MediaMutationPolicy.canRotate(item(), photo.copy(mimeType = null), localInfo = null, true),
        )
        assertFalse(
            "cloud item still waiting for /item",
            MediaMutationPolicy.canRotate(item(), details = null, localInfo = null, isOnline = true),
        )
    }

    @Test
    fun `local-only photos rotate offline from their exif orientation`() {
        val local = item(
            id = "local_1",
            cloudId = null,
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.LOCAL_ONLY,
        )
        val info = LocalMediaInfo(fileName = "local.jpg", mimeType = "image/jpeg", orientation = 6)
        assertTrue(MediaMutationPolicy.canRotate(local, details = null, localInfo = info, isOnline = false))
        assertTrue(MediaMutationPolicy.isRotateVisible(local, details = null, localInfo = info, isOnline = false))
        assertEquals(90, MediaMutationPolicy.rotationDegrees(info.orientation))
    }

    @Test
    fun `reprocess is visible when non-missing cloud item exists and enabled only when online`() {
        assertTrue(MediaMutationPolicy.isReprocessVisible(item(), photo))
        assertTrue(MediaMutationPolicy.canReprocess(item(), photo, isOnline = true))
        assertTrue(MediaMutationPolicy.isReprocessVisible(item(), photo))
        assertFalse("offline", MediaMutationPolicy.canReprocess(item(), photo, isOnline = false))
        assertFalse(
            "local only",
            MediaMutationPolicy.isReprocessVisible(
                item(cloudId = null, localContentUri = "content://1", syncStatus = SyncStatus.LOCAL_ONLY),
                details = null,
            ),
        )
        assertFalse(
            "missing on disk",
            MediaMutationPolicy.isReprocessVisible(item(), photo.copy(missingSince = "2026-01-01")),
        )
        assertFalse(
            "missing on disk cannot reprocess",
            MediaMutationPolicy.canReprocess(item(), photo.copy(missingSince = "2026-01-01"), true),
        )
    }

    @Test
    fun `date-time and timezone editability respect connectivity, missing status, and local limits`() {
        assertTrue(MediaMutationPolicy.canEditDateTime(item(), photo, localInfo = null, isOnline = true))
        assertTrue(MediaMutationPolicy.canEditTimezone(item(), photo, localInfo = null, isOnline = true))

        // Cloud/synced videos are editable online.
        assertTrue(
            MediaMutationPolicy.canEditDateTime(
                item(isVideo = true),
                photo.copy(isVideo = true, mimeType = "video/mp4"),
                localInfo = null,
                isOnline = true,
            ),
        )
        assertTrue(
            MediaMutationPolicy.canEditTimezone(
                item(localContentUri = "content://media/1", isVideo = true, syncStatus = SyncStatus.SYNCED),
                photo.copy(isVideo = true, mimeType = "video/mp4"),
                localInfo = null,
                isOnline = true,
            ),
        )

        // Cloud items require network, non-null details, and missingSince == null.
        assertFalse(MediaMutationPolicy.canEditDateTime(item(), photo, localInfo = null, isOnline = false))
        assertFalse(MediaMutationPolicy.canEditDateTime(item(), details = null, localInfo = null, isOnline = true))
        assertFalse(
            MediaMutationPolicy.canEditDateTime(
                item(),
                photo.copy(missingSince = "2026-01-01"),
                localInfo = null,
                isOnline = true,
            ),
        )

        // Local-only JPEG/PNG/WebP stills can edit date/time offline, but not timezone.
        val localPhoto = item(
            id = "local_1",
            cloudId = null,
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.LOCAL_ONLY,
        )
        for (mime in listOf("image/jpeg", "image/png", "image/webp")) {
            val info = LocalMediaInfo(mimeType = mime)
            assertTrue(mime, MediaMutationPolicy.canEditDateTime(localPhoto, null, info, isOnline = false))
            assertFalse(mime, MediaMutationPolicy.canEditTimezone(localPhoto, null, info, isOnline = false))
        }

        // Local-only HEIC/AVIF/GIF and videos wait until backed up.
        for (mime in listOf("image/heic", "image/avif", "image/gif")) {
            assertFalse(
                mime,
                MediaMutationPolicy.canEditDateTime(localPhoto, null, LocalMediaInfo(mimeType = mime), true),
            )
        }
        val localVideo = localPhoto.copy(isVideo = true)
        assertFalse(
            MediaMutationPolicy.canEditDateTime(
                localVideo,
                null,
                LocalMediaInfo(mimeType = "video/mp4"),
                isOnline = true,
            ),
        )
    }

    @Test
    fun `an active upload blocks rotate and date-time edits`() {
        // Everything else is editable for this cloud photo with details and connectivity.
        assertTrue(MediaMutationPolicy.isRotateVisible(item(), photo, localInfo = null, isOnline = true))
        assertFalse(
            MediaMutationPolicy.isRotateVisible(
                item(),
                photo,
                localInfo = null,
                isOnline = true,
                isTransferring = true,
            ),
        )
        assertFalse(MediaMutationPolicy.canRotate(item(), photo, null, isOnline = true, isTransferring = true))
        assertFalse(
            MediaMutationPolicy.canEditDateTime(
                item(),
                photo,
                localInfo = null,
                isOnline = true,
                isTransferring = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditTimezone(
                item(),
                photo,
                localInfo = null,
                isOnline = true,
                isTransferring = true,
            ),
        )
    }

    @Test
    fun `only in-flight upload states count as transferring`() {
        assertFalse(UploadStatus.QUEUED.isActiveTransfer)
        assertTrue(UploadStatus.HASHING.isActiveTransfer)
        assertTrue(UploadStatus.UPLOADING.isActiveTransfer)
        assertTrue(UploadStatus.UPLOADED_PENDING_SYNC.isActiveTransfer)
        assertFalse(UploadStatus.FAILED.isActiveTransfer)
    }

    @Test
    fun `date-time and utc offset formatters match server and EXIF expectations`() {
        val dt = LocalDateTime.of(2026, 11, 29, 14, 5, 0)
        // Must preserve :00 seconds, unlike LocalDateTime.toString().
        assertEquals("2026-11-29T14:05:00", MediaMutationPolicy.formatTakenAtLocal(dt))
        assertEquals("2026:11:29 14:05:00", MediaMutationPolicy.formatExifDateTime(dt))

        assertEquals("+00:00", MediaMutationPolicy.formatExifOffset(ZoneOffset.UTC))
        assertEquals("+02:00", MediaMutationPolicy.formatUtcOffset(7200))
        assertEquals("-05:30", MediaMutationPolicy.formatUtcOffset(-19_800))

        assertEquals(7200, MediaMutationPolicy.parseUtcOffsetSeconds("+02:00"))
        assertEquals(-19_800, MediaMutationPolicy.parseUtcOffsetSeconds(" -05:30 "))
        assertEquals(0, MediaMutationPolicy.parseUtcOffsetSeconds("+00:00"))
        assertNull(MediaMutationPolicy.parseUtcOffsetSeconds("02:00"))
        assertNull(MediaMutationPolicy.parseUtcOffsetSeconds("+24:00"))
        assertNull(MediaMutationPolicy.parseUtcOffsetSeconds("+01:60"))
        assertNull(MediaMutationPolicy.parseUtcOffsetSeconds("invalid"))
    }

    @Test
    fun `buildDateTimeUpdateRequest tracks date-time and offset dirtiness independently`() {
        val initial = LocalDateTime.of(2026, 11, 29, 14, 5, 9)
        val edited = LocalDateTime.of(2026, 11, 30, 14, 5, 9)

        assertNull(
            MediaMutationPolicy.buildDateTimeUpdateRequest(
                initialDateTime = initial,
                editedDateTime = initial,
                initialOffsetSeconds = 3600,
                editedOffsetSeconds = 3600,
                canEditTimezone = true,
            ),
        )

        val dateOnly = MediaMutationPolicy.buildDateTimeUpdateRequest(
            initialDateTime = initial,
            editedDateTime = edited,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 3600,
            canEditTimezone = true,
        )!!
        assertEquals("2026-11-30T14:05:09", dateOnly.takenAtLocal)
        assertEquals(PatchField.Ignore, dateOnly.timezoneOffsetSeconds)

        val tzOnly = MediaMutationPolicy.buildDateTimeUpdateRequest(
            initialDateTime = initial,
            editedDateTime = initial,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 7200,
            canEditTimezone = true,
        )!!
        assertNull(tzOnly.takenAtLocal)
        assertEquals(PatchField.Value(7200), tzOnly.timezoneOffsetSeconds)

        val ignoredTz = MediaMutationPolicy.buildDateTimeUpdateRequest(
            initialDateTime = initial,
            editedDateTime = edited,
            initialOffsetSeconds = 3600,
            editedOffsetSeconds = 7200,
            canEditTimezone = false,
        )!!
        assertEquals("2026-11-30T14:05:09", ignoredTz.takenAtLocal)
        assertEquals(PatchField.Ignore, ignoredTz.timezoneOffsetSeconds)
    }
}
