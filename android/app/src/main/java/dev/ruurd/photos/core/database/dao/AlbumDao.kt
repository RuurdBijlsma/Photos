package dev.ruurd.photos.core.database.dao

import androidx.compose.runtime.Immutable
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Upsert
import dev.ruurd.photos.core.database.entity.AlbumEntity
import dev.ruurd.photos.core.database.entity.AlbumMediaItemEntity
import dev.ruurd.photos.core.database.entity.SyncStatus
import kotlinx.coroutines.flow.Flow

@Immutable
data class AlbumSummaryRow(
    @Embedded
    val album: AlbumEntity,

    @ColumnInfo(name = "cover_local_content_uri")
    val coverLocalContentUri: String? = null,

    @ColumnInfo(name = "cover_has_thumbnails")
    val coverHasThumbnails: Boolean? = null,

    @ColumnInfo(name = "cover_is_video")
    val coverIsVideo: Boolean? = null,

    @ColumnInfo(name = "pending_count")
    val pendingCount: Int = 0,

    @ColumnInfo(name = "pending_cover_local_uri")
    val pendingCoverLocalUri: String? = null,

    @ColumnInfo(name = "pending_cover_cloud_id")
    val pendingCoverCloudId: String? = null,

    @ColumnInfo(name = "pending_cover_is_video")
    val pendingCoverIsVideo: Boolean? = null,

    @ColumnInfo(name = "pending_cover_has_thumbnails")
    val pendingCoverHasThumbnails: Boolean? = null,
)

data class HydratedAlbumMediaRow(
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String?,

    @ColumnInfo(name = "local_content_uri")
    val localContentUri: String?,

    @ColumnInfo(name = "year_month")
    val yearMonth: Int?,

    @ColumnInfo(name = "ratio")
    val ratio: Float,

    @ColumnInfo(name = "is_video")
    val isVideo: Boolean,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Int?,

    @ColumnInfo(name = "has_thumbnails")
    val hasThumbnails: Boolean,

    @ColumnInfo(name = "sync_status")
    val syncStatus: SyncStatus,

    @ColumnInfo(name = "sort_timestamp")
    val sortTimestamp: Long,

    @ColumnInfo(name = "timezone_offset_minutes")
    val timezoneOffsetMinutes: Int,

    @ColumnInfo(name = "is_owned")
    val isOwned: Boolean,

    @ColumnInfo(name = "is_pending")
    val isPending: Boolean,

    @ColumnInfo(name = "server_position")
    val serverPosition: Int,

    @ColumnInfo(name = "pending_created_at_ms")
    val pendingCreatedAtMs: Long,
)

data class AlbumCloudRemovalCount(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "removed_count")
    val removedCount: Int,
)

data class AlbumCloudMembership(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "cloud_id")
    val cloudId: String,
)

data class AlbumPendingMembership(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "media_id")
    val mediaId: String,
)

@Dao
interface AlbumDao {

    @Query(
        """
        WITH canonical_cloud AS (
            SELECT id, cloud_id, local_content_uri, is_video, has_thumbnails,
                   ROW_NUMBER() OVER (
                       PARTITION BY cloud_id
                       ORDER BY (sync_status = 'SYNCED') DESC,
                                (local_content_uri IS NOT NULL) DESC,
                                id ASC
                   ) AS rn
            FROM media_item
            WHERE cloud_id IS NOT NULL
        ),
        pending_counts AS (
            SELECT p.album_id, COUNT(*) AS pending_count
            FROM pending_album_addition p
            INNER JOIN media_item m ON m.id = p.media_id
            WHERE NOT EXISTS (
                SELECT 1 FROM album_media_item ami2
                WHERE ami2.album_id = p.album_id
                  AND m.cloud_id IS NOT NULL
                  AND ami2.cloud_id = m.cloud_id
            )
            GROUP BY p.album_id
        ),
        pending_first AS (
            SELECT p.album_id,
                   m.local_content_uri,
                   m.cloud_id,
                   m.is_video,
                   m.has_thumbnails,
                   ROW_NUMBER() OVER (
                       PARTITION BY p.album_id
                       ORDER BY p.created_at_ms ASC, p.media_id ASC
                   ) AS rn
            FROM pending_album_addition p
            INNER JOIN media_item m ON m.id = p.media_id
            WHERE NOT EXISTS (
                SELECT 1 FROM album_media_item ami2
                WHERE ami2.album_id = p.album_id
                  AND m.cloud_id IS NOT NULL
                  AND ami2.cloud_id = m.cloud_id
            )
        )
        SELECT a.*,
               cm.local_content_uri AS cover_local_content_uri,
               COALESCE(ami.has_thumbnails, cm.has_thumbnails) AS cover_has_thumbnails,
               COALESCE(ami.is_video, cm.is_video) AS cover_is_video,
               COALESCE(pc.pending_count, 0) AS pending_count,
               pf.local_content_uri AS pending_cover_local_uri,
               pf.cloud_id AS pending_cover_cloud_id,
               pf.is_video AS pending_cover_is_video,
               pf.has_thumbnails AS pending_cover_has_thumbnails
        FROM album a
        LEFT JOIN canonical_cloud cm
            ON a.media_count > 0 AND cm.cloud_id = a.thumbnail_id AND cm.rn = 1
        LEFT JOIN album_media_item ami
            ON a.media_count > 0 AND ami.album_id = a.id AND ami.cloud_id = a.thumbnail_id
        LEFT JOIN pending_counts pc ON pc.album_id = a.id
        LEFT JOIN pending_first pf ON pf.album_id = a.id AND pf.rn = 1
        ORDER BY a.updated_at DESC, a.id ASC
        """,
    )
    fun observeAlbumSummaries(): Flow<List<AlbumSummaryRow>>

    @Query(
        """
        WITH canonical_cloud AS (
            SELECT id, cloud_id, local_content_uri, is_video, has_thumbnails,
                   ROW_NUMBER() OVER (
                       PARTITION BY cloud_id
                       ORDER BY (sync_status = 'SYNCED') DESC,
                                (local_content_uri IS NOT NULL) DESC,
                                id ASC
                   ) AS rn
            FROM media_item
            WHERE cloud_id IS NOT NULL
        ),
        pending_counts AS (
            SELECT p.album_id, COUNT(*) AS pending_count
            FROM pending_album_addition p
            INNER JOIN media_item m ON m.id = p.media_id
            WHERE p.album_id = :albumId
              AND NOT EXISTS (
                  SELECT 1 FROM album_media_item ami2
                  WHERE ami2.album_id = p.album_id
                    AND m.cloud_id IS NOT NULL
                    AND ami2.cloud_id = m.cloud_id
              )
            GROUP BY p.album_id
        ),
        pending_first AS (
            SELECT p.album_id,
                   m.local_content_uri,
                   m.cloud_id,
                   m.is_video,
                   m.has_thumbnails,
                   ROW_NUMBER() OVER (
                       PARTITION BY p.album_id
                       ORDER BY p.created_at_ms ASC, p.media_id ASC
                   ) AS rn
            FROM pending_album_addition p
            INNER JOIN media_item m ON m.id = p.media_id
            WHERE p.album_id = :albumId
              AND NOT EXISTS (
                  SELECT 1 FROM album_media_item ami2
                  WHERE ami2.album_id = p.album_id
                    AND m.cloud_id IS NOT NULL
                    AND ami2.cloud_id = m.cloud_id
              )
        )
        SELECT a.*,
               cm.local_content_uri AS cover_local_content_uri,
               COALESCE(ami.has_thumbnails, cm.has_thumbnails) AS cover_has_thumbnails,
               COALESCE(ami.is_video, cm.is_video) AS cover_is_video,
               COALESCE(pc.pending_count, 0) AS pending_count,
               pf.local_content_uri AS pending_cover_local_uri,
               pf.cloud_id AS pending_cover_cloud_id,
               pf.is_video AS pending_cover_is_video,
               pf.has_thumbnails AS pending_cover_has_thumbnails
        FROM album a
        LEFT JOIN canonical_cloud cm
            ON a.media_count > 0 AND cm.cloud_id = a.thumbnail_id AND cm.rn = 1
        LEFT JOIN album_media_item ami
            ON a.media_count > 0 AND ami.album_id = a.id AND ami.cloud_id = a.thumbnail_id
        LEFT JOIN pending_counts pc ON pc.album_id = a.id
        LEFT JOIN pending_first pf ON pf.album_id = a.id AND pf.rn = 1
        WHERE a.id = :albumId
        LIMIT 1
        """,
    )
    fun observeAlbumSummary(albumId: String): Flow<AlbumSummaryRow?>

    @Query("SELECT * FROM album WHERE id = :albumId LIMIT 1")
    fun observeAlbum(albumId: String): Flow<AlbumEntity?>

    @Query("SELECT * FROM album WHERE id = :albumId LIMIT 1")
    suspend fun getAlbum(albumId: String): AlbumEntity?

    @Query("SELECT id FROM album")
    suspend fun getAllAlbumIds(): List<String>

    @Query("SELECT * FROM album")
    suspend fun getAllAlbums(): List<AlbumEntity>

    @Upsert
    suspend fun upsertAlbum(album: AlbumEntity)

    @Upsert
    suspend fun upsertAlbums(albums: List<AlbumEntity>)

    @Query("DELETE FROM album WHERE id = :albumId")
    suspend fun deleteAlbumById(albumId: String)

    @Query("DELETE FROM album WHERE id IN (:albumIds)")
    suspend fun deleteAlbumsByIds(albumIds: List<String>)

    @Query("DELETE FROM album")
    suspend fun clearAllAlbums()

    @Query(
        """
        WITH canonical_cloud AS (
            SELECT id, cloud_id, local_content_uri, year_month, ratio, is_video,
                   duration_ms, has_thumbnails, sync_status, sort_timestamp,
                   timezone_offset_minutes,
                   ROW_NUMBER() OVER (
                       PARTITION BY cloud_id
                       ORDER BY (sync_status = 'SYNCED') DESC,
                                (local_content_uri IS NOT NULL) DESC,
                                id ASC
                   ) AS rn
            FROM media_item
            WHERE cloud_id IS NOT NULL
        ),
        server_items AS (
            SELECT COALESCE(cm.id, 'cloud_' || ami.cloud_id) AS id,
                   ami.cloud_id AS cloud_id,
                   cm.local_content_uri AS local_content_uri,
                   cm.year_month AS year_month,
                   COALESCE(cm.ratio, ami.ratio) AS ratio,
                   COALESCE(cm.is_video, ami.is_video) AS is_video,
                   COALESCE(cm.duration_ms, ami.duration_ms) AS duration_ms,
                   COALESCE(cm.has_thumbnails, ami.has_thumbnails) AS has_thumbnails,
                   COALESCE(cm.sync_status, :cloudOnlyStatus) AS sync_status,
                   COALESCE(cm.sort_timestamp, ami.sort_timestamp) AS sort_timestamp,
                   COALESCE(cm.timezone_offset_minutes, ami.timezone_offset_minutes) AS timezone_offset_minutes,
                   CASE WHEN cm.id IS NOT NULL THEN 1 ELSE 0 END AS is_owned,
                   0 AS is_pending,
                   ami.position AS server_position,
                   0 AS pending_created_at_ms
            FROM album_media_item ami
            LEFT JOIN canonical_cloud cm ON cm.cloud_id = ami.cloud_id AND cm.rn = 1
            WHERE ami.album_id = :albumId
        ),
        pending_items AS (
            SELECT m.id AS id,
                   m.cloud_id AS cloud_id,
                   m.local_content_uri AS local_content_uri,
                   m.year_month AS year_month,
                   m.ratio AS ratio,
                   m.is_video AS is_video,
                   m.duration_ms AS duration_ms,
                   m.has_thumbnails AS has_thumbnails,
                   m.sync_status AS sync_status,
                   m.sort_timestamp AS sort_timestamp,
                   m.timezone_offset_minutes AS timezone_offset_minutes,
                   1 AS is_owned,
                   1 AS is_pending,
                   0 AS server_position,
                   p.created_at_ms AS pending_created_at_ms
            FROM pending_album_addition p
            INNER JOIN media_item m ON m.id = p.media_id
            WHERE p.album_id = :albumId
              AND NOT EXISTS (
                  SELECT 1 FROM album_media_item ami2
                  WHERE ami2.album_id = p.album_id
                    AND m.cloud_id IS NOT NULL
                    AND ami2.cloud_id = m.cloud_id
              )
        )
        SELECT * FROM server_items
        UNION ALL
        SELECT * FROM pending_items
        ORDER BY is_pending ASC, server_position ASC, pending_created_at_ms ASC, id ASC
        """,
    )
    fun observeHydratedAlbumMedia(
        albumId: String,
        cloudOnlyStatus: SyncStatus = SyncStatus.CLOUD_ONLY,
    ): Flow<List<HydratedAlbumMediaRow>>

    @Query("SELECT cloud_id FROM album_media_item WHERE album_id = :albumId ORDER BY position ASC")
    suspend fun getAlbumMediaCloudIds(albumId: String): List<String>

    @Query("SELECT DISTINCT album_id FROM album_media_item")
    suspend fun getCachedAlbumIds(): List<String>

    @Query("SELECT album_id, cloud_id FROM album_media_item WHERE cloud_id IN (:cloudIds)")
    suspend fun getAlbumMembershipsForCloudIds(cloudIds: List<String>): List<AlbumCloudMembership>

    @Query("SELECT album_id, media_id FROM pending_album_addition WHERE media_id IN (:mediaIds)")
    suspend fun getPendingMembershipsForMediaIds(mediaIds: List<String>): List<AlbumPendingMembership>

    @Query("DELETE FROM album_media_item WHERE album_id = :albumId")
    suspend fun deleteAlbumMediaByAlbumId(albumId: String)

    @Upsert
    suspend fun upsertAlbumMedia(items: List<AlbumMediaItemEntity>)

    @Query("DELETE FROM album_media_item WHERE album_id = :albumId AND cloud_id IN (:cloudIds)")
    suspend fun deleteAlbumMediaByCloudIds(albumId: String, cloudIds: List<String>): Int

    @Query(
        """
        SELECT album_id, COUNT(*) AS removed_count
        FROM album_media_item
        WHERE cloud_id IN (:cloudIds)
        GROUP BY album_id
        """,
    )
    suspend fun countMediaInAlbums(cloudIds: List<String>): List<AlbumCloudRemovalCount>

    @Query("DELETE FROM album_media_item WHERE cloud_id IN (:cloudIds)")
    suspend fun deleteMediaFromAllAlbums(cloudIds: List<String>)

    @Query("UPDATE album SET media_count = MAX(0, media_count - :removedCount) WHERE id = :albumId")
    suspend fun decrementMediaCount(albumId: String, removedCount: Int)

    @Query("UPDATE album SET thumbnail_id = NULL WHERE thumbnail_id IN (:cloudIds)")
    suspend fun clearThumbnailIfIn(cloudIds: List<String>)

    @Query(
        """
        DELETE FROM album_media_item
        WHERE cloud_id = :newCloudId
          AND album_id IN (
              SELECT album_id FROM album_media_item WHERE cloud_id = :oldCloudId
          )
        """,
    )
    suspend fun deleteConflictingNewCloudId(oldCloudId: String, newCloudId: String)

    @Query(
        """
        UPDATE album_media_item
        SET cloud_id = :newCloudId,
            ratio = :newRatio,
            has_thumbnails = 0
        WHERE cloud_id = :oldCloudId
        """,
    )
    suspend fun updateRotatedMedia(oldCloudId: String, newCloudId: String, newRatio: Float)

    @Query("UPDATE album SET thumbnail_id = :newCloudId WHERE thumbnail_id = :oldCloudId")
    suspend fun updateRotatedThumbnail(oldCloudId: String, newCloudId: String)

    @Query("DELETE FROM album_media_item")
    suspend fun clearAllAlbumMedia()
}
