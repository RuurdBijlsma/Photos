package dev.ruurd.photos.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Role of the authenticated user or a collaborator in an album.
 *
 * Server JSON (`UserAlbum.userRole`, `AddCollaboratorRequest.role`, `AlbumCollaborator.role`)
 * uses PascalCase (`"Owner"`, `"Contributor"`, `"Viewer"`), whereas `CollaboratorSummary.role`
 * in `common.proto` comes from SQL enum text in lowercase (`"owner"`, `"contributor"`, `"viewer"`).
 */
@Serializable
enum class AlbumRole {
    Owner,
    Contributor,
    Viewer,
    ;

    val canEdit: Boolean
        get() = this == Owner || this == Contributor

    companion object {
        fun fromWire(value: String?): AlbumRole? = entries.firstOrNull {
            it.name.equals(value?.trim(), ignoreCase = true)
        }
    }
}

/** Server `AlbumSort` enum (`album_sort` in Postgres), serialized as PascalCase. */
@Serializable
enum class AlbumSort {
    DateAsc,
    DateDesc,
    AddedAsc,
    AddedDesc,
    None,
    ;

    companion object {
        fun fromWire(value: String?): AlbumSort = entries.firstOrNull {
            it.name.equals(value?.trim(), ignoreCase = true)
        } ?: DateAsc
    }
}

@Entity(tableName = "album")
data class AlbumEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "owner_id")
    val ownerId: Int,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "description")
    val description: String? = null,

    @ColumnInfo(name = "thumbnail_id")
    val thumbnailId: String? = null,

    @ColumnInfo(name = "is_public")
    val isPublic: Boolean = false,

    @ColumnInfo(name = "sort_mode")
    val sortMode: AlbumSort = AlbumSort.DateAsc,

    @ColumnInfo(name = "media_count")
    val mediaCount: Int = 0,

    @ColumnInfo(name = "earliest_timestamp_ms")
    val earliestTimestampMs: Long? = null,

    @ColumnInfo(name = "latest_timestamp_ms")
    val latestTimestampMs: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = 0L,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L,

    @ColumnInfo(name = "user_role")
    val userRole: AlbumRole? = null,
)
