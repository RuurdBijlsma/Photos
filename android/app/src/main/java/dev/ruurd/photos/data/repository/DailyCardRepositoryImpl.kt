package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.database.dao.DailyCardDao
import dev.ruurd.photos.core.database.entity.DailyCardEntity
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.ValidateMediaRequestDto
import dev.ruurd.photos.domain.model.DailyCardDetail
import dev.ruurd.photos.domain.model.DailyCardSummary
import dev.ruurd.photos.domain.model.collectReferencedMediaIds
import dev.ruurd.photos.domain.model.filterDailyCard
import dev.ruurd.photos.domain.model.preferredMediaRowsByCloudId
import dev.ruurd.photos.domain.model.sortDailyCardSummaries
import dev.ruurd.photos.domain.model.toDetail
import dev.ruurd.photos.domain.model.toEntity
import dev.ruurd.photos.domain.model.toSummary
import dev.ruurd.photos.domain.repository.DailyCardRepository
import dev.ruurd.photos.domain.repository.MediaRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class DailyCardRepositoryImpl(
    private val dailyCardDao: DailyCardDao,
    private val mediaRepository: MediaRepository,
    private val apiService: PhotosApiService,
    private val mediaRefreshCoordinator: MediaRefreshCoordinator,
    private val isOnline: () -> Boolean,
    scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val clockMs: () -> Long = System::currentTimeMillis,
    initialDate: LocalDate = LocalDate.now(),
) : DailyCardRepository {

    private val fetches = SingleFlightGroup<LocalDate, Unit>(scope, dispatchers.io)
    private val todayDate = MutableStateFlow(initialDate)
    private val excludedMediaIds = MutableStateFlow<Set<String>>(emptySet())

    @Volatile
    private var lastFetchedDate: LocalDate? = null

    @Volatile
    private var lastPrunedDate: LocalDate? = null

    override val todayCards: StateFlow<ImmutableList<DailyCardSummary>> =
        todayDate
            .flatMapLatest { date ->
                dailyCardDao.observeForDate(date.toString())
            }
            .combine(excludedMediaIds) { entities, excluded ->
                entities to excluded
            }
            .map { (entities, excluded) ->
                resolveSummaries(entities, excluded)
            }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = persistentListOf(),
            )

    init {
        scope.launch(dispatchers.default) {
            mediaRefreshCoordinator.cloudItemsChanges.collect { change ->
                if (change.deleted.isNotEmpty()) {
                    excludedMediaIds.update { current -> current + change.deleted }
                }
            }
        }
    }

    override suspend fun ensureLoadedForDate(
        date: LocalDate,
        forceRefresh: Boolean,
    ) {
        if (todayDate.value != date) {
            todayDate.value = date
        }

        // Prune expired rows at most once per calendar day (independent of fetch outcome).
        if (lastPrunedDate != date) {
            withContext(dispatchers.io) {
                runCatching {
                    dailyCardDao.deleteBefore(date.toString())
                    lastPrunedDate = date
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    Timber.w(error, "Failed to prune expired daily cards")
                }
            }
        }

        if (!forceRefresh) {
            if (lastFetchedDate == date) {
                return
            }
            val cachedCount = withContext(dispatchers.io) {
                dailyCardDao.countForDate(date.toString())
            }
            if (cachedCount > 0) {
                return
            }
        }

        if (!isOnline()) {
            return
        }

        fetches.load(date) { targetDate, isCurrent ->
            fetchAndStore(targetDate, isCurrent)
        }
    }

    override suspend fun validateTodayCardsIfOnline() {
        if (!isOnline()) return
        val dateStr = todayDate.value.toString()
        val entities = withContext(dispatchers.io) {
            dailyCardDao.getForDate(dateStr)
        }
        if (entities.isEmpty()) return

        val referencedIds = withContext(dispatchers.default) {
            val all = LinkedHashSet<String>()
            for (entity in entities) {
                all.addAll(entity.collectReferencedMediaIds())
            }
            all.toList()
        }
        if (referencedIds.isEmpty()) return

        try {
            val response = withContext(dispatchers.io) {
                apiService.validateDailyCardMedia(ValidateMediaRequestDto(referencedIds))
            }
            val activeIds = response.body()
            if (!response.isSuccessful || activeIds == null) {
                Timber.w("Daily card media validation failed (HTTP %d)", response.code())
                return
            }
            val activeSet = activeIds.toHashSet()
            val invalidIds = referencedIds.filterNot { it in activeSet }
            if (invalidIds.isNotEmpty()) {
                excludedMediaIds.update { current -> current + invalidIds }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Daily card media validation request failed")
        }
    }

    override suspend fun getCardById(cardId: Int): DailyCardDetail? {
        val entity = withContext(dispatchers.io) {
            dailyCardDao.getById(cardId)
        } ?: return null

        val excluded = excludedMediaIds.value
        return withContext(dispatchers.default) {
            filterDailyCard(entity, excluded)?.toDetail()
        }
    }

    override fun clearInMemoryState() {
        fetches.clear()
        excludedMediaIds.value = emptySet()
        lastFetchedDate = null
        lastPrunedDate = null
    }

    private suspend fun fetchAndStore(date: LocalDate, isCurrent: () -> Boolean) {
        val dateStr = date.toString()
        try {
            val response = apiService.getDailyCards(date = dateStr)
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                Timber.w("Failed to fetch daily cards for %s (HTTP %d)", dateStr, response.code())
                return
            }
            val nowMs = clockMs()
            val entities = withContext(dispatchers.default) {
                body.map { dto -> dto.toEntity(cacheDate = dateStr, fetchedAtMs = nowMs) }
            }
            if (!isCurrent()) return
            dailyCardDao.replaceForDate(dateStr, entities)
            lastFetchedDate = date
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Error fetching daily cards for %s", dateStr)
        }
    }

    private suspend fun resolveSummaries(
        entities: List<DailyCardEntity>,
        excluded: Set<String>,
    ): ImmutableList<DailyCardSummary> {
        if (entities.isEmpty()) return persistentListOf()

        val resolved = entities.mapNotNull { entity -> filterDailyCard(entity, excluded) }
        if (resolved.isEmpty()) return persistentListOf()

        // Only look up Room rows for cover IDs not already present in the embedded payload
        // or to enrich with localContentUri for fast MediaStore thumbnails.
        val coverIds = resolved
            .mapNotNull { it.effectiveThumbnailId }
            .distinct()

        val roomRowsByCloudId = if (coverIds.isNotEmpty()) {
            val rows = mediaRepository.getAllByCloudIds(coverIds)
            preferredMediaRowsByCloudId(rows)
        } else {
            emptyMap()
        }

        val summaries = resolved.map { it.toSummary(roomRowsByCloudId) }
        return sortDailyCardSummaries(summaries)
    }
}
