package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class UploadHistoryOutcome {
    UPLOADED,
    DEDUPLICATED,
}

@Entity(
    tableName = "upload_history",
    indices = [Index(value = ["completed_at_ms"])],
)
data class UploadHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    @ColumnInfo(name = "media_id")
    val mediaId: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String? = null,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String? = null,

    @ColumnInfo(name = "file_name")
    val fileName: String? = null,

    @ColumnInfo(name = "bucket_name")
    val bucketName: String? = null,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean = false,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean = false,

    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long = 0L,

    @ColumnInfo(name = "is_manual")
    val isManual: Boolean = false,

    @ColumnInfo(name = "outcome")
    val outcome: UploadHistoryOutcome = UploadHistoryOutcome.UPLOADED,

    @ColumnInfo(name = "completed_at_ms")
    val completedAtMs: Long = 0L,
)
