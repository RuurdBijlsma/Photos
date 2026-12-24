package dev.ruurd.photos.testing

import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.repository.PeopleRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion

class FakePeopleRepository : PeopleRepository {
    override val people = MutableStateFlow<ImmutableList<Person>>(persistentListOf())
    override val peopleLoadState = MutableStateFlow<PeopleLoadState>(PeopleLoadState.Idle)
    override val personMedia = MutableStateFlow<Map<String, PersonMedia>>(emptyMap())
    override val invalidations = MutableSharedFlow<PeopleInvalidation>(extraBufferCapacity = 16)

    var refreshPeopleCalls = 0
    var ensurePeopleLoadedCalls = 0
    val refreshPersonMediaCalls = mutableListOf<Pair<String, Boolean>>()
    var observePersonMediaCompletions = 0

    var refreshPersonMediaHandler: suspend (String, Boolean) -> Result<PersonMedia> = { personId, _ ->
        personMedia.value[personId]?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("No media for $personId"))
    }
    var updateNameHandler: suspend (String, String?) -> Result<Unit> = { _, _ -> Result.success(Unit) }
    var updateCoverHandler: suspend (String, String) -> Result<Unit> = { _, _ -> Result.success(Unit) }
    var mergeHandler: suspend (String, String) -> Result<Unit> = { _, _ -> Result.success(Unit) }
    var unmergeHandler: suspend (String) -> Result<Unit> = { Result.success(Unit) }

    override suspend fun refreshPeople(force: Boolean): Result<Unit> {
        refreshPeopleCalls++
        return Result.success(Unit)
    }

    override suspend fun ensurePeopleLoaded(): Result<Unit> {
        ensurePeopleLoadedCalls++
        return Result.success(Unit)
    }

    override suspend fun refreshPersonMedia(personId: String, force: Boolean): Result<PersonMedia> {
        refreshPersonMediaCalls += personId to force
        return refreshPersonMediaHandler(personId, force)
    }

    override fun observePersonMedia(personId: String): Flow<PersonMedia?> = personMedia
        .map { it[personId] }
        .distinctUntilChanged()
        .onCompletion { observePersonMediaCompletions++ }

    override suspend fun updatePersonName(personId: String, name: String?): Result<Unit> = updateNameHandler(personId, name)

    override suspend fun updatePersonCover(personId: String, clusterId: String): Result<Unit> = updateCoverHandler(personId, clusterId)

    override suspend fun mergePeople(sourcePersonId: String, targetPersonId: String): Result<Unit> = mergeHandler(sourcePersonId, targetPersonId)

    override suspend fun unmergePerson(personId: String): Result<Unit> = unmergeHandler(personId)

    override fun clearAll() = Unit
}
