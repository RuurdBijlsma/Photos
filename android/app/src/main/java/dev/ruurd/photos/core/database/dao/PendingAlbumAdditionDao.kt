package dev.ruurd.photos.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import dev.ruurd.photos.core.database.entity.PendingAlbumAdditionEntity

data class FlushablePendingAlbumAddition(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "media_id")
    val mediaId: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String,
)

@Dao
interface PendingAlbumAdditionDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entries: List<PendingAlbumAdditionEntity>)

    @Query("SELECT * FROM pending_album_addition WHERE album_id = :albumId ORDER BY created_at_ms ASC")
    suspend fun getByAlbumId(albumId: String): List<PendingAlbumAdditionEntity>

    @Query(
        """
        SELECT p.album_id, p.media_id, m.cloud_id
        FROM pending_album_addition p
        INNER JOIN media_item m ON m.id = p.media_id
        WHERE m.cloud_id IS NOT NULL
        ORDER BY p.album_id ASC, p.created_at_ms ASC
        """,
    )
    suspend fun getFlushable(): List<FlushablePendingAlbumAddition>

    @Query(
        """
        DELETE FROM pending_album_addition
        WHERE album_id = :albumId AND media_id IN (:mediaIds)
        """,
    )
    suspend fun deleteByAlbumAndMediaIds(albumId: String, mediaIds: List<String>)

    @Query(
        """
        DELETE FROM pending_album_addition
        WHERE album_id = :albumId
          AND media_id IN (SELECT id FROM media_item WHERE cloud_id IN (:cloudIds))
        """,
    )
    suspend fun deleteFlushedByCloudIds(albumId: String, cloudIds: List<String>)

    @Query(
        """
        INSERT OR IGNORE INTO pending_album_addition (media_id, album_id, created_at_ms)
        SELECT :newMediaId, album_id, created_at_ms
        FROM pending_album_addition
        WHERE media_id = :oldMediaId
        """,
    )
    suspend fun copyMediaId(oldMediaId: String, newMediaId: String)

    @Query("DELETE FROM pending_album_addition WHERE media_id = :mediaId")
    suspend fun deleteByMediaId(mediaId: String)

    @Transaction
    suspend fun reassignMediaId(oldMediaId: String, newMediaId: String) {
        if (oldMediaId == newMediaId) return
        copyMediaId(oldMediaId, newMediaId)
        deleteByMediaId(oldMediaId)
    }

    @Query(
        """
        DELETE FROM pending_album_addition
        WHERE NOT EXISTS (
            SELECT 1 FROM media_item m
            WHERE m.id = pending_album_addition.media_id
        )
        """,
    )
    suspend fun pruneOrphaned()

    @Query("DELETE FROM pending_album_addition")
    suspend fun clearAll()
}
