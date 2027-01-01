package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "daily_card",
    indices = [
        Index(value = ["cache_date"]),
    ],
)
data class DailyCardEntity(
    @PrimaryKey
    val id: Int,
    @ColumnInfo(name = "cache_date")
    val cacheDate: String,
    @ColumnInfo(name = "server_card_date")
    val serverCardDate: String?,
    @ColumnInfo(name = "card_type")
    val cardType: String,
    val title: String,
    val subtitle: String?,
    @ColumnInfo(name = "thumbnail_media_item_id")
    val thumbnailMediaItemId: String?,
    @ColumnInfo(name = "payload_json")
    val payloadJson: String,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "fetched_at_ms")
    val fetchedAtMs: Long,
)
