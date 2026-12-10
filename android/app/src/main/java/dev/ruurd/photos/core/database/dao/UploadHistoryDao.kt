package dev.ruurd.photos.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import dev.ruurd.photos.core.database.entity.UploadHistoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface UploadHistoryDao {

    @Query("SELECT * FROM upload_history ORDER BY completed_at_ms DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 500): Flow<List<UploadHistoryEntity>>

    @Query("SELECT COUNT(*) FROM upload_history")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: UploadHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<UploadHistoryEntity>)

    @Query(
        """
        DELETE FROM upload_history
        WHERE id NOT IN (
            SELECT id FROM upload_history
            ORDER BY completed_at_ms DESC, id DESC
            LIMIT :keepCount
        )
        """,
    )
    suspend fun trimToLatest(keepCount: Int = 500)

    @Query("DELETE FROM upload_history WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM upload_history")
    suspend fun clearAll()
}
