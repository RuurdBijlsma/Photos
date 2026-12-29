package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.network.dto.GpsEditDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * EXIF-orientation math, rotate/reprocess/datetime eligibility, and the optimistic preview scale
 * used while a rotation commit is still debouncing. Uses the same 8-entry orientation lookup table
 * as web.
 */
object MediaMutationPolicy {

    /** MIME types the phone can decode, write and re-read locally (TIFF/TGA stay server-only). */
    private val LOCAL_EXIF_WRITABLE_MIME_TYPES =
        setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    private val TAKEN_AT_LOCAL_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    private val EXIF_DATE_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

    private val UTC_OFFSET_REGEX = Regex("^([+-])(\\d{2}):(\\d{2})$")

    /** Web's 8-entry EXIF orientation lookup table for 0°/90°/180°/270° clockwise turns. */
    private val ROTATION_TABLE = arrayOf(
        intArrayOf(1, 6, 3, 8), // 1
        intArrayOf(2, 5, 4, 7), // 2
        intArrayOf(3, 8, 1, 6), // 3
        intArrayOf(4, 7, 2, 5), // 4
        intArrayOf(5, 4, 7, 2), // 5
        intArrayOf(6, 3, 8, 1), // 6
        intArrayOf(7, 2, 5, 4), // 7
        intArrayOf(8, 1, 6, 3), // 8
    )

    /** Applies [degrees] clockwise rotation to [orientation], preserving mirror state when present. */
    fun rotatedOrientationByDegrees(orientation: Int, degrees: Int): Int {
        val row = ROTATION_TABLE[(orientation - 1).coerceIn(0, 7)]
        val quarterTurns = (((degrees / 90) % 4) + 4) % 4
        return row[quarterTurns]
    }

    fun rotatedRatio(ratio: Float, netDegrees: Int): Float = if (((netDegrees % 180) + 180) % 180 != 0) 1f / ratio else ratio

    /**
     * Scale that keeps a photo inside the screen while its preview is optimistically rotated by
     * [degrees]: the fitted box rotates too, so a quarter turn swaps its width and height.
     */
    fun optimisticRotationScale(
        containerWidth: Float,
        containerHeight: Float,
        ratio: Float,
        degrees: Int,
    ): Float {
        if (degrees % 180 == 0) return 1f
        if (containerWidth <= 0f || containerHeight <= 0f || ratio <= 0f) return 1f
        val fittedWidth: Float
        val fittedHeight: Float
        if (ratio >= containerWidth / containerHeight) {
            fittedWidth = containerWidth
            fittedHeight = containerWidth / ratio
        } else {
            fittedHeight = containerHeight
            fittedWidth = containerHeight * ratio
        }
        return min(1f, min(containerWidth / fittedHeight, containerHeight / fittedWidth))
    }

    fun isRotateVisible(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isOnline: Boolean,
        isTransferring: Boolean = false,
        isOwned: Boolean = true,
    ): Boolean = canRotate(item, details, localInfo, isOnline, isTransferring, isOwned)

    /**
     * Cloud and synced items wait for `/item` so the current `orientation` is known; local-only
     * photos fall back to the EXIF orientation read with the info sheet and never need the network.
     * [isTransferring] blocks the edit while `upload_queue` holds bytes that are mid-transfer or
     * awaiting sync.
     */
    fun canRotate(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isOnline: Boolean,
        isTransferring: Boolean = false,
        isOwned: Boolean = true,
    ): Boolean {
        if (!isOwned) return false
        if (isTransferring) return false
        if (item.isVideo) return false
        if (details?.isMissing == true || details?.usePanoramaViewer == true) return false
        val mimeType = (details?.mimeType ?: localInfo?.mimeType)?.lowercase(Locale.US)
        if (mimeType !in LOCAL_EXIF_WRITABLE_MIME_TYPES) return false
        // Synced and cloud items need the server's current orientation before the first tap.
        if (item.cloudId != null && (details == null || !isOnline)) return false
        return true
    }

    fun isReprocessVisible(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        isOwned: Boolean = true,
    ): Boolean = isOwned && item.cloudId != null && details?.isMissing != true

    /**
     * Find similar needs an owned, analyzed cloud item: `search_by_media_items` scopes visual
     * analysis by `user_id` and 404s unowned items and items without embeddings. Nullable item so
     * the viewer call site folds its null-check in (siblings take non-null and let callers check).
     */
    fun isFindSimilarVisible(
        item: TimelineMediaProjection?,
        isOwned: Boolean,
    ): Boolean = item != null && item.cloudId != null && item.hasThumbnails && isOwned

    fun isFindSimilarEnabled(
        isOnline: Boolean,
        details: MediaDetails?,
    ): Boolean = isOnline && details?.isMissing != true

    /** Manual backup applies to a local-only row that is not already waiting in `upload_queue`. */
    fun isBackUpVisible(
        item: TimelineMediaProjection,
        isQueuedOrActive: Boolean,
    ): Boolean = item.syncStatus == SyncStatus.LOCAL_ONLY && !isQueuedOrActive

    fun canReprocess(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        isOnline: Boolean,
        isOwned: Boolean = true,
    ): Boolean = isReprocessVisible(item, details, isOwned) && isOnline

    /**
     * Server-backed items (photos and videos) require connectivity and non-missing `/item` details;
     * `LOCAL_ONLY` items support offline editing only on JPEG/PNG/WebP stills (videos and
     * HEIC/AVIF/GIF wait until backed up).
     */
    fun canEditDateTime(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isOnline: Boolean,
        isTransferring: Boolean = false,
        isOwned: Boolean = true,
    ): Boolean {
        if (!isOwned) return false
        if (isTransferring) return false
        if (item.cloudId != null) {
            return isOnline && details != null && !details.isMissing
        }
        if (item.isVideo || item.localContentUri == null) return false
        val mimeType = localInfo?.mimeType?.lowercase(Locale.US)
        return mimeType in LOCAL_EXIF_WRITABLE_MIME_TYPES
    }

    /**
     * Custom timezone offsets stay restricted to server-backed items because incremental local
     * MediaStore scans derive offsets from `ZoneId.systemDefault()`.
     */
    fun canEditTimezone(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isOnline: Boolean,
        isTransferring: Boolean = false,
        isOwned: Boolean = true,
    ): Boolean = isOwned &&
        item.cloudId != null &&
        canEditDateTime(item, details, localInfo, isOnline, isTransferring, isOwned)

    /**
     * Server-backed photos and videos need connectivity and loaded `/item` details; `LOCAL_ONLY`
     * photos need `ACCESS_MEDIA_LOCATION` and a locally rewritable still (JPEG/PNG/WebP).
     */
    fun canEditLocation(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        localInfo: LocalMediaInfo?,
        isOnline: Boolean,
        hasLocationPermission: Boolean,
        isTransferring: Boolean = false,
        isOwned: Boolean = true,
    ): Boolean {
        if (!isOwned) return false
        if (isTransferring) return false
        if (item.cloudId != null) {
            return isOnline && details != null && !details.isMissing
        }
        return hasLocationPermission && isLocalLocationWritable(item, localInfo)
    }

    fun isLocalLocationWritable(
        item: TimelineMediaProjection,
        localInfo: LocalMediaInfo?,
    ): Boolean {
        if (item.isVideo || item.localContentUri == null) return false
        val mimeType = localInfo?.mimeType?.lowercase(Locale.US)
        return mimeType in LOCAL_EXIF_WRITABLE_MIME_TYPES
    }

    /** Local-only rows read GPS through `setRequireOriginal`, which is stripped without this grant. */
    fun needsLocationPermission(
        item: TimelineMediaProjection,
        hasLocationPermission: Boolean,
    ): Boolean = item.cloudId == null && item.localContentUri != null && !hasLocationPermission

    /**
     * Builds the partial `PUT` payload for server-backed items; `null` on no-op, `SetNull` to remove,
     * `Value` to add/edit. Coordinates must be a valid pair when non-null.
     */
    fun buildGpsUpdateRequest(
        initialLatitude: Double?,
        initialLongitude: Double?,
        editedLatitude: Double?,
        editedLongitude: Double?,
    ): UpdateMediaItemRequestDto? {
        val hasEdited = editedLatitude != null || editedLongitude != null
        if (hasEdited) {
            require(
                editedLatitude != null &&
                    editedLongitude != null &&
                    isValidCoordinates(editedLatitude, editedLongitude),
            ) { "Invalid coordinates" }
        }
        val gps = when {
            !hasEdited && initialLatitude == null && initialLongitude == null -> return null
            !hasEdited -> PatchField.SetNull
            editedLatitude == initialLatitude && editedLongitude == initialLongitude -> return null
            else -> PatchField.Value(GpsEditDto(editedLatitude!!, editedLongitude!!))
        }
        return UpdateMediaItemRequestDto(gps = gps)
    }

    fun isValidCoordinates(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() &&
            longitude.isFinite() &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0

    /** Matches `EditLocationCard.vue`: `52.3676° N, 4.9041° E`. */
    fun formatCardinalCoordinates(latitude: Double, longitude: Double): String? {
        if (!isValidCoordinates(latitude, longitude)) return null
        val latDir = if (latitude >= 0) "N" else "S"
        val lonDir = if (longitude >= 0) "E" else "W"
        return String.format(
            Locale.US,
            "%.4f° %s, %.4f° %s",
            abs(latitude),
            latDir,
            abs(longitude),
            lonDir,
        )
    }

    fun formatTakenAtLocal(dateTime: LocalDateTime): String = dateTime.format(TAKEN_AT_LOCAL_FORMATTER)

    fun formatExifDateTime(dateTime: LocalDateTime): String = dateTime.format(EXIF_DATE_TIME_FORMATTER)

    fun formatUtcOffset(offsetSeconds: Int): String {
        val sign = if (offsetSeconds < 0) "-" else "+"
        val totalMinutes = abs(offsetSeconds) / 60
        return String.format(Locale.US, "%s%02d:%02d", sign, totalMinutes / 60, totalMinutes % 60)
    }

    /** Normalizes `ZoneOffset.UTC` (`"Z"`) to `"+00:00"` for EXIF offset tags. */
    fun formatExifOffset(offset: ZoneOffset): String = formatUtcOffset(offset.totalSeconds)

    fun parseUtcOffsetSeconds(input: String): Int? {
        val match = UTC_OFFSET_REGEX.matchEntire(input.trim()) ?: return null
        val sign = if (match.groupValues[1] == "-") -1 else 1
        val hours = match.groupValues[2].toIntOrNull() ?: return null
        val minutes = match.groupValues[3].toIntOrNull() ?: return null
        if (hours > 23 || minutes > 59) return null
        return sign * (hours * 3600 + minutes * 60)
    }

    /**
     * Builds the partial `PUT` payload for server-backed items, returning `null` when neither the
     * wall-clock date/time nor the timezone offset changed so no-op saves skip the network call.
     */
    fun buildDateTimeUpdateRequest(
        initialDateTime: LocalDateTime,
        editedDateTime: LocalDateTime,
        initialOffsetSeconds: Int?,
        editedOffsetSeconds: Int?,
        canEditTimezone: Boolean,
    ): UpdateMediaItemRequestDto? {
        val dateTimeChanged = editedDateTime != initialDateTime
        val timezoneChanged = canEditTimezone &&
            editedOffsetSeconds != null &&
            editedOffsetSeconds != initialOffsetSeconds
        if (!dateTimeChanged && !timezoneChanged) return null

        return UpdateMediaItemRequestDto(
            takenAtLocal = if (dateTimeChanged) formatTakenAtLocal(editedDateTime) else null,
            timezoneOffsetSeconds = if (timezoneChanged) {
                PatchField.Value(editedOffsetSeconds)
            } else {
                PatchField.Ignore
            },
        )
    }

    /**
     * Captions live only on the server (`PUT /api/photos/{cloudId}/item`), so editing needs an
     * owned cloud item, connectivity, and the loaded `/item` details that hold the current text.
     */
    fun canEditCaption(
        item: TimelineMediaProjection,
        details: MediaDetails?,
        isOnline: Boolean,
        isOwned: Boolean = true,
    ): Boolean = isOwned && item.cloudId != null && isOnline && details != null

    /** Partial `PUT` for the caption; `Ignore` when the trimmed text is unchanged. */
    fun buildCaptionUpdateRequest(
        initialCaption: String?,
        editedCaption: String?,
    ): UpdateMediaItemRequestDto {
        val initial = initialCaption?.trim().orEmpty()
        val edited = editedCaption?.trim().orEmpty()
        return UpdateMediaItemRequestDto(
            userCaption = when {
                edited == initial -> PatchField.Ignore
                edited.isEmpty() -> PatchField.SetNull
                else -> PatchField.Value(edited)
            },
        )
    }

    /** EXIF orientation (1–8) the optimistic rotation starts from. */
    fun baseOrientation(details: MediaDetails?, localInfo: LocalMediaInfo?): Int = details?.orientation ?: localInfo?.orientation ?: 1

    /**
     * "Set as wallpaper" is offered for still photos unless the server copy is missing and no
     * local copy exists to stage from.
     */
    fun isWallpaperVisible(
        item: TimelineMediaProjection,
        details: MediaDetails?,
    ): Boolean = !item.isVideo && (item.localContentUri != null || details?.isMissing != true)
}
