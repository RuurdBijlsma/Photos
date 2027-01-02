package dev.ruurd.photos.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import dev.ruurd.photos.core.database.entity.DailyCardEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DailyCardDao {
    @Query("SELECT * FROM daily_card WHERE cache_date = :date ORDER BY sort_order ASC, id ASC")
    fun observeForDate(date: String): Flow<List<DailyCardEntity>>

    @Query("SELECT * FROM daily_card WHERE cache_date = :date ORDER BY sort_order ASC, id ASC")
    suspend fun getForDate(date: String): List<DailyCardEntity>

    @Query("SELECT * FROM daily_card WHERE id = :id LIMIT 1")
    suspend fun getById(id: Int): DailyCardEntity?

    @Query("SELECT COUNT(*) FROM daily_card WHERE cache_date = :date")
    suspend fun countForDate(date: String): Int

    @Query("DELETE FROM daily_card WHERE cache_date = :date")
    suspend fun deleteForDate(date: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(cards: List<DailyCardEntity>)

    @Transaction
    suspend fun replaceForDate(date: String, cards: List<DailyCardEntity>) {
        deleteForDate(date)
        if (cards.isNotEmpty()) {
            upsertAll(cards)
        }
    }

    @Query("DELETE FROM daily_card WHERE cache_date < :minDate")
    suspend fun deleteBefore(minDate: String)

    @Query("DELETE FROM daily_card")
    suspend fun clearAll()
}
