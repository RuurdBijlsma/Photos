package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "album_media_item",
    primaryKeys = ["album_id", "cloud_id"],
    foreignKeys = [
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["album_id", "position"]),
        Index(value = ["cloud_id"]),
    ],
)
data class AlbumMediaItemEntity(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String,

    @ColumnInfo(name = "position")
    val position: Int,

    @ColumnInfo(name = "ratio")
    val ratio: Float,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Int? = null,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean = false,

    @ColumnInfo(name = "sort_timestamp")
    val sortTimestamp: Long = 0L,

    @ColumnInfo(name = "timezone_offset_minutes")
    val timezoneOffsetMinutes: Int = 0,
)
