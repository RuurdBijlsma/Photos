package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "media_item",
    indices = [
        Index(value = ["local_content_uri"], unique = true),
        Index(value = ["cloud_id"], unique = false),
        Index(value = ["size_bytes"]),
        Index(value = ["bucket_id"]),
        Index(
            value = ["year_month", "sort_timestamp", "id"],
            orders = [Index.Order.DESC, Index.Order.DESC, Index.Order.DESC],
        ),
    ],
)
data class MediaEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String? = null,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String? = null,

    @ColumnInfo(name = "bucket_id")
    val bucketId: String? = null,

    @ColumnInfo(name = "bucket_name")
    val bucketName: String? = null,

    @ColumnInfo(name = "relative_path")
    val relativePath: String? = null,

    @ColumnInfo(name = "auto_backup_suppressed")
    val autoBackupSuppressed: Boolean = false,

    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long = 0L,

    @ColumnInfo(name = "ratio")
    val ratio: Float = 1.0f,

    @ColumnInfo(name = "sort_timestamp")
    val sortTimestamp: Long = 0L,

    @ColumnInfo(name = "timezone_offset_minutes")
    val timezoneOffsetMinutes: Int = 0,

    @ColumnInfo(name = "year_month")
    val yearMonth: Int = 0,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean = false,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Int? = null,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean = false,

    @ColumnInfo(name = "is_motion_photo")
    val isMotionPhoto: Boolean = false,

    @ColumnInfo(name = "motion_photo_presentation_timestamp_us")
    val motionPhotoPresentationTimestampUs: Long? = null,

    @ColumnInfo(name = "blake3_hash")
    val blake3Hash: String? = null,

    @ColumnInfo(name = "sync_status")
    val syncStatus: SyncStatus = SyncStatus.LOCAL_ONLY,
)

/** The subset of a row the timeline and the viewer render. */
fun MediaEntity.toTimelineProjection(): TimelineMediaProjection = TimelineMediaProjection(
    id = id,
    cloudId = cloudId,
    localContentUri = localContentUri,
    yearMonth = yearMonth,
    ratio = ratio,
    isVideo = isVideo,
    durationMs = durationMs,
    hasThumbnails = hasThumbnails,
    syncStatus = syncStatus,
    sortTimestamp = sortTimestamp,
    timezoneOffsetMinutes = timezoneOffsetMinutes,
    isMotionPhoto = isMotionPhoto,
    motionPhotoPresentationTimestampUs = motionPhotoPresentationTimestampUs,
)
