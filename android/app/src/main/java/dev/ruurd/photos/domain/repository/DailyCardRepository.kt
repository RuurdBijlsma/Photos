package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.domain.model.DailyCardDetail
import dev.ruurd.photos.domain.model.DailyCardSummary
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

interface DailyCardRepository {
    val todayCards: StateFlow<ImmutableList<DailyCardSummary>>

    suspend fun ensureLoadedForDate(
        date: LocalDate = LocalDate.now(),
        forceRefresh: Boolean = false,
    )

    suspend fun validateTodayCardsIfOnline()

    suspend fun getCardById(cardId: Int): DailyCardDetail?

    fun clearInMemoryState()
}
