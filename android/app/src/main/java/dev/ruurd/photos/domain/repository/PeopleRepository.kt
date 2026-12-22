package dev.ruurd.photos.domain.repository

import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Application-scoped in-memory People cache. Reads come from the server's protobuf endpoints;
 * mutations clear cached `/item` details, emit an invalidation, then force-refresh the affected
 * people list/detail state. There is no Room persistence for People.
 */
interface PeopleRepository {
    val people: StateFlow<ImmutableList<Person>>

    val peopleLoadState: StateFlow<PeopleLoadState>

    /** True once a `GET /api/people` response succeeded since launch or the last [clearAll]. */
    val hasLoadedPeople: Boolean get() = peopleLoadState.value is PeopleLoadState.Loaded

    val personMedia: StateFlow<Map<String, PersonMedia>>

    val invalidations: SharedFlow<PeopleInvalidation>

    suspend fun refreshPeople(force: Boolean = true): Result<Unit>

    suspend fun ensurePeopleLoaded(): Result<Unit>

    suspend fun refreshPersonMedia(personId: String, force: Boolean = false): Result<PersonMedia>

    fun observePersonMedia(personId: String): Flow<PersonMedia?>

    suspend fun updatePersonName(personId: String, name: String?): Result<Unit>

    suspend fun updatePersonCover(personId: String, clusterId: String): Result<Unit>

    suspend fun mergePeople(sourcePersonId: String, targetPersonId: String): Result<Unit>

    suspend fun unmergePerson(personId: String): Result<Unit>

    /** Cancels in-flight fetches and empties every cache. Safe to call on sign-out. */
    fun clearAll()
}
