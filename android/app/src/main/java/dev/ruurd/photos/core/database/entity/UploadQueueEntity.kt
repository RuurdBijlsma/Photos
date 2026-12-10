package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Upload state for a `LOCAL_ONLY` row. Deliberately separate from `media_item` so per-chunk
 * progress writes never invalidate the timeline projection queries.
 */
@Entity(
    tableName = "upload_queue",
    indices = [Index(value = ["status", "is_manual", "created_at_ms"])],
)
data class UploadQueueEntity(
    @PrimaryKey
    @ColumnInfo(name = "media_id")
    val mediaId: String,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String,

    @ColumnInfo(name = "blake3_hash")
    val blake3Hash: String? = null,

    @ColumnInfo(name = "total_bytes")
    val totalBytes: Long = 0L,

    @ColumnInfo(name = "bytes_uploaded")
    val bytesUploaded: Long = 0L,

    @ColumnInfo(name = "status")
    val status: UploadStatus = UploadStatus.QUEUED,

    @ColumnInfo(name = "tus_upload_url")
    val tusUploadUrl: String? = null,

    @ColumnInfo(name = "is_manual")
    val isManual: Boolean = false,

    @ColumnInfo(name = "attempts")
    val attempts: Int = 0,

    @ColumnInfo(name = "sync_passes_since_upload")
    val syncPassesSinceUpload: Int = 0,

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long = 0L,

    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long = 0L,

    @ColumnInfo(name = "file_name")
    val fileName: String? = null,
)

enum class UploadStatus {
    QUEUED,
    HASHING,
    UPLOADING,
    UPLOADED_PENDING_SYNC,
    FAILED,
    ;

    /**
     * Bytes may already exist on the server, so viewer edits have to wait. `QUEUED` and `FAILED`
     * have not created a TUS session yet, so editing them is safe.
     */
    val isActiveTransfer: Boolean
        get() = this == HASHING || this == UPLOADING || this == UPLOADED_PENDING_SYNC
}
