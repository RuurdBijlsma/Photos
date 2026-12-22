package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.MergePersonRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdatePersonRequestDto
import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.model.PersonNotFoundException
import dev.ruurd.photos.domain.model.toDomain
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.domain.repository.PeopleRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import retrofit2.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class PeopleRepositoryImpl(
    private val apiService: PhotosApiService,
    private val mediaDetailsRepository: MediaDetailsRepository,
    private val scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
) : PeopleRepository {

    private val listFetches = SingleFlightGroup<Unit, Result<Unit>>(scope, dispatchers.io)
    private val detailFetches = SingleFlightGroup<String, Result<PersonMedia>>(scope, dispatchers.io)

    private val _people = MutableStateFlow<ImmutableList<Person>>(persistentListOf())
    override val people: StateFlow<ImmutableList<Person>> = _people.asStateFlow()

    private val _peopleLoadState = MutableStateFlow<PeopleLoadState>(PeopleLoadState.Idle)
    override val peopleLoadState: StateFlow<PeopleLoadState> = _peopleLoadState.asStateFlow()

    private val _personMedia = MutableStateFlow<Map<String, PersonMedia>>(emptyMap())
    override val personMedia: StateFlow<Map<String, PersonMedia>> = _personMedia.asStateFlow()

    private val _invalidations = MutableSharedFlow<PeopleInvalidation>(extraBufferCapacity = 64)
    override val invalidations: SharedFlow<PeopleInvalidation> = _invalidations.asSharedFlow()

    @Volatile
    private var hasLoaded = false

    override val hasLoadedPeople: Boolean get() = hasLoaded

    private val listGeneration = AtomicLong(0L)
    private val invalidationRevision = AtomicLong(0L)

    private val personMediaLock = Any()
    private val personMediaLru = LinkedHashMap<String, PersonMedia>(MAX_CACHED_PEOPLE, 0.75f, true)
    private val detailGenerations = ConcurrentHashMap<String, AtomicLong>()

    override suspend fun refreshPeople(force: Boolean): Result<Unit> {
        if (!force && hasLoaded) return Result.success(Unit)
        return listFetches.load(Unit) { _, isCurrent -> fetchPeople(isCurrent) }
            ?: Result.failure(CancellationException("People refresh cancelled"))
    }

    override suspend fun ensurePeopleLoaded(): Result<Unit> = refreshPeople(force = false)

    override suspend fun refreshPersonMedia(personId: String, force: Boolean): Result<PersonMedia> {
        if (!force) {
            cachedPersonMedia(personId)?.let { return Result.success(it) }
        } else {
            // Bump before cancelling so any in-flight producer that ignores cancellation still sees
            // a stale generation and cannot write its pre-mutation response.
            generationFor(personId).incrementAndGet()
            detailFetches.cancel(personId)
        }
        return detailFetches.load(personId) { id, isCurrent -> fetchPersonMedia(id, isCurrent) }
            ?: Result.failure(CancellationException("Person media refresh cancelled"))
    }

    override fun observePersonMedia(personId: String): Flow<PersonMedia?> = _personMedia.map { it[personId] }.distinctUntilChanged()

    override suspend fun updatePersonName(personId: String, name: String?): Result<Unit> = withContext(dispatchers.io) {
        val normalized = name?.trim()?.takeIf { it.isNotEmpty() }
        val patch = normalized?.let { PatchField.Value(it) } ?: PatchField.SetNull
        mutate(personId) {
            apiService.updatePerson(personId, UpdatePersonRequestDto(name = patch))
        }
    }

    override suspend fun updatePersonCover(personId: String, clusterId: String): Result<Unit> = withContext(dispatchers.io) {
        val person = _people.value.firstOrNull { it.id == personId }
            ?: cachedPersonMedia(personId)?.person
        if (person == null) {
            return@withContext Result.failure(IllegalArgumentException("Unknown person $personId"))
        }
        if (clusterId !in person.faceClusterIds) {
            return@withContext Result.failure(
                IllegalArgumentException("Unknown face cluster $clusterId"),
            )
        }
        if (clusterId == person.mainClusterId) return@withContext Result.success(Unit)
        mutate(personId) {
            apiService.updatePerson(
                personId,
                UpdatePersonRequestDto(faceThumbId = PatchField.Value(clusterId)),
            )
        }
    }

    override suspend fun mergePeople(
        sourcePersonId: String,
        targetPersonId: String,
    ): Result<Unit> = withContext(dispatchers.io) {
        mutate(
            personId = sourcePersonId,
            beforeClear = {
                generationFor(targetPersonId).incrementAndGet()
                detailFetches.cancel(targetPersonId)
                removeCachedPerson(targetPersonId)
            },
        ) {
            apiService.mergePerson(sourcePersonId, MergePersonRequestDto(targetPersonId))
        }
    }

    override suspend fun unmergePerson(personId: String): Result<Unit> = withContext(dispatchers.io) {
        mutate(personId) { apiService.unmergePerson(personId) }
    }

    override fun clearAll() {
        listGeneration.incrementAndGet()
        listFetches.clear()
        detailFetches.clear()
        detailGenerations.clear()
        hasLoaded = false
        _people.value = persistentListOf()
        _peopleLoadState.value = PeopleLoadState.Idle
        synchronized(personMediaLock) {
            personMediaLru.clear()
            _personMedia.value = emptyMap()
        }
    }

    private suspend fun mutate(
        personId: String,
        beforeClear: () -> Unit = {},
        request: suspend () -> Response<Unit>,
    ): Result<Unit> = try {
        val response = request()
        if (!response.isSuccessful) {
            return Result.failure(
                MutationException("HTTP ${response.code()}", httpCode = response.code()),
            )
        }
        // Run post-mutation cache clearing and refreshes on the repository scope so a caller
        // leaving the screen right after the HTTP commit cannot cancel them mid-flight.
        scope.async(dispatchers.io) {
            beforeClear()
            mediaDetailsRepository.clear()
            emitInvalidation(personId)
            // Fence any pre-mutation GET /api/people so it cannot be joined or overwrite state.
            listGeneration.incrementAndGet()
            listFetches.cancel(Unit)
            coroutineScope {
                val detail = async { refreshPersonMedia(personId, force = true) }
                val list = async { refreshPeople(force = true) }
                detail.await()
                list.await()
            }
        }.await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun emitInvalidation(personId: String) {
        _invalidations.emit(
            PeopleInvalidation(
                personId = personId,
                revision = invalidationRevision.incrementAndGet(),
            ),
        )
    }

    private suspend fun fetchPeople(isCurrent: () -> Boolean): Result<Unit> {
        val generation = listGeneration.get()
        fun stillCurrent(): Boolean = isCurrent() && listGeneration.get() == generation
        if (stillCurrent()) {
            _peopleLoadState.value =
                if (_people.value.isEmpty()) PeopleLoadState.Loading else PeopleLoadState.Refreshing
        }
        return try {
            val response = apiService.listPeople()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                val error = if (!response.isSuccessful) {
                    MutationException("HTTP ${response.code()}", httpCode = response.code())
                } else {
                    MutationException("Empty response")
                }
                if (stillCurrent()) _peopleLoadState.value = PeopleLoadState.Error(error.message.orEmpty())
                return Result.failure(error)
            }
            val mapped = body.peopleList.map { it.toDomain() }.toImmutableList()
            currentCoroutineContext().ensureActive()
            if (stillCurrent()) {
                _people.value = mapped
                hasLoaded = true
                _peopleLoadState.value = PeopleLoadState.Loaded
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (stillCurrent()) _peopleLoadState.value = PeopleLoadState.Error(errorMessage(e))
            Result.failure(e)
        }
    }

    private suspend fun fetchPersonMedia(
        personId: String,
        isCurrent: () -> Boolean,
    ): Result<PersonMedia> {
        val generation = generationFor(personId).get()
        fun stillCurrent(): Boolean = isCurrent() && generationFor(personId).get() == generation
        return try {
            val response = apiService.getPersonMedia(personId)
            if (response.code() == 404) {
                currentCoroutineContext().ensureActive()
                if (stillCurrent()) removeCachedPerson(personId)
                return Result.failure(PersonNotFoundException())
            }
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                val error = if (!response.isSuccessful) {
                    MutationException("HTTP ${response.code()}", httpCode = response.code())
                } else {
                    MutationException("Empty response")
                }
                return Result.failure(error)
            }
            if (!body.hasPerson()) return Result.failure(MutationException("Missing person"))
            val media = PersonMedia(
                person = body.person.toDomain(),
                items = body.itemsList.toImmutableList(),
            )
            currentCoroutineContext().ensureActive()
            if (stillCurrent()) {
                putCachedPersonMedia(personId, media)
                mergePersonSummary(media.person)
            }
            Result.success(media)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun generationFor(personId: String): AtomicLong = detailGenerations.computeIfAbsent(personId) { AtomicLong(0L) }

    private fun cachedPersonMedia(personId: String): PersonMedia? = synchronized(personMediaLock) { personMediaLru[personId] }

    private fun putCachedPersonMedia(personId: String, media: PersonMedia) {
        synchronized(personMediaLock) {
            personMediaLru[personId] = media
            var totalItems = personMediaLru.values.sumOf { it.items.size }
            val iterator = personMediaLru.entries.iterator()
            while (
                (personMediaLru.size > MAX_CACHED_PEOPLE || totalItems > MAX_CACHED_PEOPLE_ITEMS) &&
                personMediaLru.size > 1
            ) {
                val eldest = iterator.next()
                if (eldest.key == personId) break
                totalItems -= eldest.value.items.size
                iterator.remove()
            }
            _personMedia.value = personMediaLru.toMap()
        }
    }

    private fun removeCachedPerson(personId: String) {
        _people.update { list -> list.filterNot { it.id == personId }.toImmutableList() }
        synchronized(personMediaLock) {
            personMediaLru.remove(personId)
            _personMedia.value = personMediaLru.toMap()
        }
    }

    private fun mergePersonSummary(person: Person) {
        _people.update { list ->
            val index = list.indexOfFirst { it.id == person.id }
            if (index < 0) {
                list
            } else {
                list.toMutableList().apply { set(index, person) }.toImmutableList()
            }
        }
    }

    private fun errorMessage(e: Exception): String = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Unknown error"

    private companion object {
        const val MAX_CACHED_PEOPLE = 8
        const val MAX_CACHED_PEOPLE_ITEMS = 20_000
    }
}
