package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Tracks a `LOCAL_ONLY` media item queued for backup and pending addition to [albumId].
 *
 * Intentionally carries no `ON DELETE CASCADE` foreign key to `media_item(id)` so
 * `PassTwoReconciler` can reassign `media_id` before deleting `local_<id>` when merging into
 * `cloud_<cloudId>`; orphaned local items are cleaned via `pruneOrphaned()`.
 */
@Entity(
    tableName = "pending_album_addition",
    primaryKeys = ["media_id", "album_id"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["album_id"]),
    ],
)
data class PendingAlbumAdditionEntity(
    @ColumnInfo(name = "media_id")
    val mediaId: String,

    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)
