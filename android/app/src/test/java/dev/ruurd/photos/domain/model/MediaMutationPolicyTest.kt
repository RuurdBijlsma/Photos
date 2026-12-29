package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.database.entity.UploadStatus
import dev.ruurd.photos.core.network.dto.GpsEditDto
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
        assertEquals(0.5f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 90), 0.0001f)
        assertEquals(2f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 180), 0.0001f)
        assertEquals(0.5f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 270), 0.0001f)
        assertEquals(2f, MediaMutationPolicy.rotatedRatio(2f, netDegrees = 0), 0.0001f)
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
    fun `unowned shared-album items cannot be rotated, reprocessed, or date-edited`() {
        val shared = item(id = "cloud_c1", cloudId = "c1", syncStatus = SyncStatus.CLOUD_ONLY)

        assertFalse(MediaMutationPolicy.isRotateVisible(shared, photo, null, isOnline = true, isOwned = false))
        assertFalse(MediaMutationPolicy.canRotate(shared, photo, null, isOnline = true, isOwned = false))
        assertFalse(MediaMutationPolicy.isReprocessVisible(shared, photo, isOwned = false))
        assertFalse(MediaMutationPolicy.canReprocess(shared, photo, isOnline = true, isOwned = false))
        assertFalse(MediaMutationPolicy.canEditDateTime(shared, photo, null, isOnline = true, isOwned = false))
        assertFalse(MediaMutationPolicy.canEditTimezone(shared, photo, null, isOnline = true, isOwned = false))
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
        assertEquals(6, MediaMutationPolicy.baseOrientation(details = null, localInfo = info))
    }

    @Test
    fun `reprocess is visible when non-missing cloud item exists and enabled only when online`() {
        assertTrue(MediaMutationPolicy.isReprocessVisible(item(), photo))
        assertTrue(MediaMutationPolicy.canReprocess(item(), photo, isOnline = true))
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

    @Test
    fun `caption editing requires an owned online cloud item with loaded details`() {
        assertTrue(MediaMutationPolicy.canEditCaption(item(), photo, isOnline = true))
        assertFalse(MediaMutationPolicy.canEditCaption(item(), photo, isOnline = false))
        assertFalse(
            MediaMutationPolicy.canEditCaption(item(), photo, isOnline = true, isOwned = false),
        )
        assertFalse(
            MediaMutationPolicy.canEditCaption(item(), details = null, isOnline = true),
        )
        val localOnly = item(
            id = "local_1",
            cloudId = null,
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.LOCAL_ONLY,
        )
        assertFalse(MediaMutationPolicy.canEditCaption(localOnly, photo, isOnline = true))
    }

    @Test
    fun `caption update request trims text, ignores unchanged, and clears blanks`() {
        assertEquals(
            PatchField.Ignore,
            MediaMutationPolicy.buildCaptionUpdateRequest(null, null).userCaption,
        )
        assertEquals(
            PatchField.Ignore,
            MediaMutationPolicy.buildCaptionUpdateRequest("  hi ", "hi").userCaption,
        )
        assertEquals(
            PatchField.Ignore,
            MediaMutationPolicy.buildCaptionUpdateRequest(null, "   ").userCaption,
        )
        assertEquals(
            PatchField.SetNull,
            MediaMutationPolicy.buildCaptionUpdateRequest("hi", "   ").userCaption,
        )
        assertEquals(
            PatchField.SetNull,
            MediaMutationPolicy.buildCaptionUpdateRequest("hi", null).userCaption,
        )
        assertEquals(
            PatchField.Value("New caption"),
            MediaMutationPolicy.buildCaptionUpdateRequest(null, "  New caption  ").userCaption,
        )
    }

    @Test
    fun `wallpaper is offered for still photos with local bytes or an existing cloud copy`() {
        assertTrue(MediaMutationPolicy.isWallpaperVisible(item(), photo))
        assertFalse(
            "video",
            MediaMutationPolicy.isWallpaperVisible(
                item(isVideo = true),
                photo.copy(isVideo = true),
            ),
        )
        assertFalse(
            "missing without local copy",
            MediaMutationPolicy.isWallpaperVisible(
                item(),
                photo.copy(missingSince = "2026-01-01"),
            ),
        )
        assertTrue(
            "missing with local copy",
            MediaMutationPolicy.isWallpaperVisible(
                item(localContentUri = "content://media/1"),
                photo.copy(missingSince = "2026-01-01"),
            ),
        )
    }

    @Test
    fun `isFindSimilarVisible requires owned analyzed cloud item`() {
        assertTrue(MediaMutationPolicy.isFindSimilarVisible(item(), isOwned = true))
        assertFalse(
            "unowned shared-album item",
            MediaMutationPolicy.isFindSimilarVisible(item(), isOwned = false),
        )
        assertFalse(
            "local only",
            MediaMutationPolicy.isFindSimilarVisible(
                item(cloudId = null, localContentUri = "content://media/1", syncStatus = SyncStatus.LOCAL_ONLY),
                isOwned = true,
            ),
        )
        assertFalse(
            "no thumbnails",
            MediaMutationPolicy.isFindSimilarVisible(item().copy(hasThumbnails = false), isOwned = true),
        )
        assertFalse("null item", MediaMutationPolicy.isFindSimilarVisible(null, isOwned = true))
    }

    @Test
    fun `isFindSimilarEnabled requires online and non-missing details`() {
        assertTrue(MediaMutationPolicy.isFindSimilarEnabled(isOnline = true, details = photo))
        assertFalse("offline", MediaMutationPolicy.isFindSimilarEnabled(isOnline = false, details = photo))
        assertFalse(
            "missing",
            MediaMutationPolicy.isFindSimilarEnabled(
                isOnline = true,
                details = photo.copy(missingSince = "2026-01-01"),
            ),
        )
        assertTrue("details not loaded yet", MediaMutationPolicy.isFindSimilarEnabled(isOnline = true, details = null))
    }

    @Test
    fun `location editing requires owned online details on cloud items and permission-gated writable local photos`() {
        assertTrue(
            MediaMutationPolicy.canEditLocation(
                item(),
                photo,
                localInfo = null,
                isOnline = true,
                hasLocationPermission = false,
            ),
        )
        assertTrue(
            MediaMutationPolicy.canEditLocation(
                item(isVideo = true),
                photo.copy(isVideo = true),
                localInfo = null,
                isOnline = true,
                hasLocationPermission = false,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                item(),
                photo,
                null,
                isOnline = false,
                hasLocationPermission = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                item(),
                photo.copy(missingSince = "2026-01-01"),
                null,
                isOnline = true,
                hasLocationPermission = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                item(),
                details = null,
                localInfo = null,
                isOnline = true,
                hasLocationPermission = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                item(),
                photo,
                null,
                isOnline = true,
                isOwned = false,
                hasLocationPermission = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                item(),
                photo,
                null,
                isOnline = true,
                isTransferring = true,
                hasLocationPermission = true,
            ),
        )

        val local = item(
            id = "local_1",
            cloudId = null,
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.LOCAL_ONLY,
        )
        for (mime in listOf("image/jpeg", "image/jpg", "image/png", "image/webp")) {
            val info = LocalMediaInfo(mimeType = mime)
            assertTrue(
                mime,
                MediaMutationPolicy.canEditLocation(
                    local,
                    null,
                    info,
                    isOnline = false,
                    hasLocationPermission = true,
                ),
            )
            assertTrue(mime, MediaMutationPolicy.isLocalLocationWritable(local, info))
            assertFalse(
                mime,
                MediaMutationPolicy.canEditLocation(
                    local,
                    null,
                    info,
                    isOnline = false,
                    hasLocationPermission = false,
                ),
            )
        }
        for (mime in listOf("image/heic", "image/avif", "image/gif")) {
            assertFalse(
                mime,
                MediaMutationPolicy.canEditLocation(
                    local,
                    null,
                    LocalMediaInfo(mimeType = mime),
                    true,
                    hasLocationPermission = true,
                ),
            )
            assertFalse(mime, MediaMutationPolicy.isLocalLocationWritable(local, LocalMediaInfo(mimeType = mime)))
        }
        val localVideo = local.copy(isVideo = true)
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                localVideo,
                null,
                LocalMediaInfo(mimeType = "video/mp4"),
                true,
                hasLocationPermission = true,
            ),
        )
        assertFalse(
            MediaMutationPolicy.canEditLocation(
                local.copy(localContentUri = null),
                null,
                LocalMediaInfo(mimeType = "image/jpeg"),
                true,
                hasLocationPermission = true,
            ),
        )
    }

    @Test
    fun `permission prompt appears only for local-only items without ACCESS_MEDIA_LOCATION`() {
        val local = item(
            id = "local_1",
            cloudId = null,
            localContentUri = "content://media/external/images/media/1",
            syncStatus = SyncStatus.LOCAL_ONLY,
        )
        assertTrue(MediaMutationPolicy.needsLocationPermission(local, hasLocationPermission = false))
        assertFalse(MediaMutationPolicy.needsLocationPermission(local, hasLocationPermission = true))
        assertFalse(MediaMutationPolicy.needsLocationPermission(item(), hasLocationPermission = false))
        assertFalse(
            MediaMutationPolicy.needsLocationPermission(
                item(localContentUri = "content://media/1", syncStatus = SyncStatus.SYNCED),
                hasLocationPermission = false,
            ),
        )
    }

    @Test
    fun `gps update request ignores no-ops, sets values, and clears on removal`() {
        assertNull(MediaMutationPolicy.buildGpsUpdateRequest(null, null, null, null))
        assertNull(MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, 52.0, 4.0))

        val add = MediaMutationPolicy.buildGpsUpdateRequest(null, null, 52.3676, 4.9041)!!
        assertEquals(PatchField.Value(GpsEditDto(52.3676, 4.9041)), add.gps)
        assertEquals(PatchField.Ignore, add.userCaption)
        assertEquals(PatchField.Ignore, add.timezoneOffsetSeconds)
        assertNull(add.takenAtLocal)

        val edit = MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, 53.0, 5.0)!!
        assertEquals(PatchField.Value(GpsEditDto(53.0, 5.0)), edit.gps)

        val remove = MediaMutationPolicy.buildGpsUpdateRequest(52.0, 4.0, null, null)!!
        assertEquals(PatchField.SetNull, remove.gps)

        assertTrue(
            runCatching {
                MediaMutationPolicy.buildGpsUpdateRequest(null, null, 91.0, 4.0)
            }.isFailure,
        )
        assertTrue(
            runCatching {
                MediaMutationPolicy.buildGpsUpdateRequest(null, null, 52.0, null)
            }.isFailure,
        )
    }

    @Test
    fun `coordinate validation and cardinal formatting match the picker contract`() {
        assertTrue(MediaMutationPolicy.isValidCoordinates(90.0, 180.0))
        assertTrue(MediaMutationPolicy.isValidCoordinates(-90.0, -180.0))
        assertTrue(MediaMutationPolicy.isValidCoordinates(0.0, 0.0))
        assertFalse(MediaMutationPolicy.isValidCoordinates(90.0001, 0.0))
        assertFalse(MediaMutationPolicy.isValidCoordinates(0.0, -180.0001))
        assertFalse(MediaMutationPolicy.isValidCoordinates(Double.NaN, 0.0))
        assertFalse(MediaMutationPolicy.isValidCoordinates(0.0, Double.POSITIVE_INFINITY))

        assertEquals("52.3676° N, 4.9041° E", MediaMutationPolicy.formatCardinalCoordinates(52.3676, 4.9041))
        assertEquals("33.8688° S, 151.2093° E", MediaMutationPolicy.formatCardinalCoordinates(-33.8688, 151.2093))
        assertEquals("40.7128° N, 74.0060° W", MediaMutationPolicy.formatCardinalCoordinates(40.7128, -74.006))
        assertEquals("0.0000° N, 0.0000° E", MediaMutationPolicy.formatCardinalCoordinates(0.0, 0.0))
        assertNull(MediaMutationPolicy.formatCardinalCoordinates(Double.NaN, 0.0))
    }
}
