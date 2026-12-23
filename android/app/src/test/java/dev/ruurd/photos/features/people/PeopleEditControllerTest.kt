package dev.ruurd.photos.features.people

import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.model.PersonMedia
import dev.ruurd.photos.domain.repository.PeopleRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PeopleEditControllerTest {

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun `name helpers normalize, detect unchanged names, and keep existing on collision ties`() {
        assertNull(normalizePersonName("   "))
        assertEquals("Alice", normalizePersonName("  Alice  "))
        assertTrue(isUnchangedPersonName("  Alice  ", "Alice"))
        assertTrue(isUnchangedPersonName("   ", null))
        assertFalse(isUnchangedPersonName("Alice", "alice"))

        val current = person("current", "Unnamed", 5)
        val existing = person("existing", "Alice", 5)
        val tie = selectCollisionMergePair(current, existing)
        assertEquals("existing", tie.source.id)
        assertEquals("current", tie.target.id)

        val biggerCurrent = current.copy(photoCount = 6)
        val currentWins = selectCollisionMergePair(biggerCurrent, existing)
        assertEquals("current", currentWins.source.id)
        assertEquals("existing", currentWins.target.id)

        val people = listOf(
            person("current", "Alice", 1),
            person("match", "  ALICE ", 1),
            person("unnamed", null, 1),
        )
        assertEquals("match", findNameCollision(people, "current", " alice ")?.id)
        assertNull(findNameCollision(people, "current", "   "))
    }

    @Test
    fun `suggestion index sorts once, filters case-insensitively, excludes current and unnamed, and caps`() {
        val people = buildList {
            add(person("current", "Current", 1))
            add(person("unnamed", null, 1))
            add(person("b", "banana", 1))
            add(person("a", "Apple", 1))
            for (index in 0 until 30) {
                add(person("m$index", "Match $index", 1))
            }
        }
        val index = buildNameSuggestionIndex(people, "current")
        assertEquals(listOf("Apple", "banana", "Match 0"), index.take(3).map { it.person.displayName })
        assertFalse(index.any { it.person.id == "current" || it.person.id == "unnamed" })
        assertEquals(DEFAULT_NAME_SUGGESTION_LIMIT, filterNameSuggestions(index, "").size)
        assertEquals(
            listOf("Match 0", "Match 1", "Match 10"),
            filterNameSuggestions(index, " match ").take(3).map { it.displayName },
        )
        assertTrue(filterNameSuggestions(index, "zzz").isEmpty())

        val ranked = buildNameSuggestionIndex(
            listOf(
                person("c", "Cara", 2),
                person("a", "Alice", 10),
                person("b", "Bob", 10),
            ),
            excludePersonId = "none",
        )
        assertEquals(listOf("Alice", "Bob", "Cara"), ranked.map { it.person.displayName })
    }

    @Test
    fun `unchanged name closes without any mutation call`() = runTest(testDispatcher) {
        val repo = loadedRepo(listOf(person("p1", "Alice", 2)))
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.single())
        runCurrent()
        controller.onDraftChanged("  Alice  ")
        controller.confirm()
        runCurrent()

        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
        assertTrue(repo.updateCalls.isEmpty())
    }

    @Test
    fun `blank name clears to null and trims plain renames`() = runTest(testDispatcher) {
        val repo = loadedRepo(listOf(person("p1", "Alice", 2)))
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.single())
        runCurrent()
        controller.onDraftChanged("   ")
        controller.confirm()
        runCurrent()

        assertEquals(listOf("p1" to null), repo.updateCalls)
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)

        controller.requestRename(repo.people.value.single())
        runCurrent()
        controller.onDraftChanged("  Bob  ")
        controller.confirm()
        runCurrent()
        assertEquals(listOf("p1" to null, "p1" to "Bob"), repo.updateCalls)
    }

    @Test
    fun `plain rename failure keeps the name dialog open with an inline error`() = runTest(testDispatcher) {
        val repo = loadedRepo(listOf(person("p1", "Alice", 2))).apply {
            updateHandler = { _, _ -> Result.failure(IOException("offline")) }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.single())
        runCurrent()
        controller.onDraftChanged("Bob")
        controller.confirm()
        runCurrent()

        val dialog = controller.state.value
        assertTrue(dialog.dialog is PeopleEditDialog.Name)
        assertEquals("Couldn't update person", dialog.error)
        assertFalse(dialog.isSaving)
    }

    @Test
    fun `collision patches current name first then opens merge with strict greater-than survivor`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("current", null, 5),
                person("existing", "alice", 3),
            ),
        )
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.first())
        runCurrent()
        controller.onDraftChanged(" ALICE ")
        controller.confirm()
        runCurrent()

        assertEquals(listOf("current" to "ALICE"), repo.updateCalls)
        assertTrue(repo.mergeCalls.isEmpty())
        val merge = controller.state.value.dialog as PeopleEditDialog.Merge
        assertEquals("current", merge.source.id)
        assertEquals("ALICE", merge.source.name)
        assertEquals("existing", merge.target.id)

        controller.confirm()
        runCurrent()
        assertEquals(listOf("current" to "existing"), repo.mergeCalls)
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
    }

    @Test
    fun `collision tie keeps the existing person as survivor and cancel leaves both people`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("current", null, 3),
                person("existing", "Alice", 3),
            ),
        )
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.first())
        runCurrent()
        controller.onDraftChanged("alice")
        controller.confirm()
        runCurrent()

        val merge = controller.state.value.dialog as PeopleEditDialog.Merge
        assertEquals("existing", merge.source.id)
        assertEquals("current", merge.target.id)

        controller.dismiss()
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
        assertTrue(repo.mergeCalls.isEmpty())
        assertEquals(listOf("current", "existing"), repo.people.value.map { it.id })
    }

    @Test
    fun `collision PATCH failure stays in the name dialog and never opens merge`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("current", null, 5),
                person("existing", "Alice", 3),
            ),
        ).apply {
            updateHandler = { _, _ -> Result.failure(IOException("offline")) }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.first())
        runCurrent()
        controller.onDraftChanged("alice")
        controller.confirm()
        runCurrent()

        val state = controller.state.value
        assertTrue(state.dialog is PeopleEditDialog.Name)
        assertEquals("Couldn't update person", state.error)
        assertFalse(state.isSaving)
        assertTrue(repo.mergeCalls.isEmpty())
    }

    @Test
    fun `both-unnamed confirms PATCH then merge in order and emits confirmation`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("source", null, 4),
                person("target", null, 2),
            ),
        ).apply { events = mutableListOf() }
        val controller = PeopleEditController(repo, backgroundScope)
        val events = mutableListOf<PeopleEditEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.requestMerge(
            source = repo.people.value.first { it.id == "source" },
            target = repo.people.value.first { it.id == "target" },
        )
        assertTrue(controller.state.value.dialog is PeopleEditDialog.NameMerge)
        controller.onDraftChanged("  Alice  ")
        controller.confirm()
        runCurrent()

        assertEquals(listOf("update:source", "merge:source>target"), repo.events)
        assertEquals(listOf("source" to "Alice"), repo.updateCalls)
        assertEquals(listOf("source" to "target"), repo.mergeCalls)
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
        assertEquals(
            listOf(
                PeopleEditEvent.PersonMerged(
                    sourceId = "source",
                    targetId = "target",
                    confirmationMessage = "Merged into Alice",
                ),
            ),
            events,
        )
    }

    @Test
    fun `both-unnamed PATCH failure short-circuits before merge`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("source", null, 4),
                person("target", null, 2),
            ),
        ).apply {
            events = mutableListOf()
            updateHandler = { _, _ -> Result.failure(IOException("offline")) }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(repo.people.value[0], repo.people.value[1])
        controller.onDraftChanged("Alice")
        controller.confirm()
        runCurrent()

        assertEquals(listOf("update:source"), repo.events)
        assertTrue(repo.mergeCalls.isEmpty())
        val state = controller.state.value
        assertTrue(state.dialog is PeopleEditDialog.NameMerge)
        assertEquals("Couldn't name this person", state.error)
        assertFalse(state.isSaving)
    }

    @Test
    fun `both-unnamed retry after merge failure only repeats merge`() = runTest(testDispatcher) {
        var mergeAttempts = 0
        val repo = loadedRepo(
            listOf(
                person("source", null, 4),
                person("target", null, 2),
            ),
        ).apply {
            events = mutableListOf()
            mergeHandler = { _, _ ->
                mergeAttempts++
                if (mergeAttempts == 1) Result.failure(IOException("offline")) else Result.success(Unit)
            }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        val events = mutableListOf<PeopleEditEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.requestMerge(repo.people.value[0], repo.people.value[1])
        controller.onDraftChanged("Alice")
        controller.confirm()
        runCurrent()

        val failed = controller.state.value
        val failedDialog = failed.dialog as PeopleEditDialog.NameMerge
        assertTrue(failedDialog.hasNamedSourceForMerge)
        assertEquals("Couldn't merge people", failed.error)
        assertFalse(failed.isSaving)
        assertEquals(listOf("update:source", "merge:source>target"), repo.events)
        assertTrue(events.isEmpty())

        controller.confirm()
        runCurrent()

        assertEquals(
            listOf("update:source", "merge:source>target", "merge:source>target"),
            repo.events,
        )
        assertEquals(listOf("source" to "Alice"), repo.updateCalls)
        assertEquals(2, repo.mergeCalls.size)
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
        assertEquals(
            listOf(
                PeopleEditEvent.PersonMerged(
                    sourceId = "source",
                    targetId = "target",
                    confirmationMessage = "Merged into Alice",
                ),
            ),
            events,
        )
    }

    @Test
    fun `merge dialog failure keeps dialog open and retry succeeds`() = runTest(testDispatcher) {
        var mergeAttempts = 0
        val repo = loadedRepo(
            listOf(
                person("source", "Alice", 4),
                person("target", "Bob", 2),
            ),
        ).apply {
            mergeHandler = { _, _ ->
                mergeAttempts++
                if (mergeAttempts == 1) Result.failure(IOException("offline")) else Result.success(Unit)
            }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        val events = mutableListOf<PeopleEditEvent>()
        backgroundScope.launch { controller.events.collect { events += it } }
        runCurrent()

        controller.requestMerge(repo.people.value[0], repo.people.value[1])
        controller.confirm()
        runCurrent()

        val failed = controller.state.value
        assertTrue(failed.dialog is PeopleEditDialog.Merge)
        assertEquals("Couldn't merge people", failed.error)
        assertFalse(failed.isSaving)

        controller.confirm()
        runCurrent()

        assertEquals(2, repo.mergeCalls.size)
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
        assertEquals(
            listOf(PeopleEditEvent.PersonMerged(sourceId = "source", targetId = "target")),
            events,
        )
    }

    @Test
    fun `picker selection treats the picked person as source and the action owner as target`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("owner", "Owner", 2),
                person("picked", "Picked", 5),
                person("other", "Other", 1),
            ),
        )
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMergePicker(repo.people.value.first { it.id == "owner" })
        runCurrent()
        assertEquals(
            listOf("other", "picked"),
            controller.state.value.pickerOptions.map { it.id },
        )

        controller.onPickerSelected(repo.people.value.first { it.id == "picked" })
        val merge = controller.state.value.dialog as PeopleEditDialog.Merge
        assertEquals("picked", merge.source.id)
        assertEquals("owner", merge.target.id)

        controller.confirm()
        runCurrent()
        assertEquals(listOf("picked" to "owner"), repo.mergeCalls)
    }

    @Test
    fun `people load failure disables save and retry recovers suggestions`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            people.value = listOf(
                person("current", null, 2),
                person("existing", "Alice", 3),
            ).toImmutableList()
            ensureResult = Result.failure(IOException("offline"))
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestRename(repo.people.value.first())
        runCurrent()

        val failed = controller.state.value
        assertFalse(failed.isPeopleLoaded)
        assertTrue(failed.peopleLoadFailed)
        assertFalse(failed.isLoadingPeople)
        controller.onDraftChanged("Alice")
        controller.confirm()
        runCurrent()
        assertTrue(repo.updateCalls.isEmpty())

        repo.ensureResult = Result.success(Unit)
        controller.retryPeopleLoad()
        runCurrent()

        val loaded = controller.state.value
        assertTrue(loaded.isPeopleLoaded)
        assertFalse(loaded.peopleLoadFailed)
        assertTrue(loaded.suggestions.any { it.id == "existing" })
    }

    @Test
    fun `double confirm and dismiss are blocked while saving`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Result<Unit>>()
        val repo = loadedRepo(
            listOf(
                person("source", "Alice", 4),
                person("target", "Bob", 2),
            ),
        ).apply {
            mergeHandler = { _, _ -> gate.await() }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(repo.people.value[0], repo.people.value[1])
        controller.confirm()
        runCurrent()
        assertTrue(controller.state.value.isSaving)

        controller.confirm()
        controller.dismiss()
        runCurrent()

        assertEquals(1, repo.mergeCalls.size)
        assertTrue(controller.state.value.dialog is PeopleEditDialog.Merge)

        gate.complete(Result.success(Unit))
        runCurrent()
        assertEquals(PeopleEditDialog.None, controller.state.value.dialog)
    }

    @Test
    fun `both-unnamed merge populates and filters existing name suggestions`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("u1", null, 4),
                person("u2", null, 2),
                person("alice", "Alice", 10),
                person("bob", "Bob", 3),
            ),
        )
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(
            source = repo.people.value.first { it.id == "u1" },
            target = repo.people.value.first { it.id == "u2" },
        )
        runCurrent()

        val initial = controller.state.value
        assertTrue(initial.dialog is PeopleEditDialog.NameMerge)
        assertTrue(initial.isPeopleLoaded)
        assertEquals(listOf("alice", "bob"), initial.suggestions.map { it.id })

        controller.onDraftChanged("ali")
        assertEquals(listOf("alice"), controller.state.value.suggestions.map { it.id })
    }

    @Test
    fun `both-unnamed merge into an existing name uses refreshed server count when available`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("u1", null, 4),
                person("u2", null, 2),
                person("existing", "Alice", 5),
            ),
        ).apply {
            // Simulate server returning a deduplicated union count of 4 (both photos overlapped).
            mergeHandler = { sourceId, targetId ->
                people.value = people.value
                    .filterNot { it.id == targetId }
                    .map { if (it.id == sourceId) it.copy(photoCount = 4) else it }
                    .toImmutableList()
                peopleLoadState.value = PeopleLoadState.Loaded
                Result.success(Unit)
            }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(
            source = repo.people.value.first { it.id == "u1" },
            target = repo.people.value.first { it.id == "u2" },
        )
        runCurrent()
        controller.onDraftChanged("alice")
        controller.confirm()
        runCurrent()

        assertEquals(listOf("u1" to "alice"), repo.updateCalls)
        assertEquals(listOf("u1" to "u2"), repo.mergeCalls)
        val merge = controller.state.value.dialog as PeopleEditDialog.Merge
        // Server union count (4) loses to existing (5), so existing survives.
        assertEquals("existing", merge.source.id)
        assertEquals("u1", merge.target.id)
        assertEquals(4, merge.target.photoCount)
    }

    @Test
    fun `both-unnamed merge collision falls back to combined count when post-merge refresh failed`() = runTest(testDispatcher) {
        val repo = loadedRepo(
            listOf(
                person("u1", null, 4),
                person("u2", null, 2),
                person("existing", "Alice", 5),
            ),
        ).apply {
            mergeHandler = { _, _ ->
                peopleLoadState.value = PeopleLoadState.Error("refresh failed")
                Result.success(Unit)
            }
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(
            source = repo.people.value.first { it.id == "u1" },
            target = repo.people.value.first { it.id == "u2" },
        )
        runCurrent()
        controller.onDraftChanged("alice")
        controller.confirm()
        runCurrent()

        val merge = controller.state.value.dialog as PeopleEditDialog.Merge
        // Refresh failed, so fallback combined count (4 + 2 = 6) beats existing (5).
        assertEquals("u1", merge.source.id)
        assertEquals("existing", merge.target.id)
        assertEquals(6, merge.source.photoCount)
    }

    @Test
    fun `both-unnamed merge retries loading suggestions after failure`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            people.value = listOf(
                person("u1", null, 4),
                person("u2", null, 2),
                person("alice", "Alice", 10),
            ).toImmutableList()
            ensureResult = Result.failure(IOException("offline"))
        }
        val controller = PeopleEditController(repo, backgroundScope)
        runCurrent()

        controller.requestMerge(
            source = repo.people.value.first { it.id == "u1" },
            target = repo.people.value.first { it.id == "u2" },
        )
        runCurrent()

        assertTrue(controller.state.value.peopleLoadFailed)
        assertFalse(controller.state.value.isLoadingPeople)

        repo.ensureResult = Result.success(Unit)
        controller.retryPeopleLoad()
        runCurrent()

        assertTrue(controller.state.value.isPeopleLoaded)
        assertFalse(controller.state.value.peopleLoadFailed)
        assertEquals(listOf("alice"), controller.state.value.suggestions.map { it.id })
    }

    private fun loadedRepo(people: List<Person>): FakePeopleRepository = FakePeopleRepository().apply {
        this.people.value = people.toImmutableList()
        peopleLoadState.value = PeopleLoadState.Loaded
    }

    private fun person(id: String, name: String?, photoCount: Int): Person = Person(
        id = id,
        name = name,
        photoCount = photoCount,
        faceThumbId = null,
        faceClusterIds = persistentListOf(),
    )

    private class FakePeopleRepository : PeopleRepository {
        override val people = MutableStateFlow<ImmutableList<Person>>(persistentListOf())
        override val peopleLoadState = MutableStateFlow<PeopleLoadState>(PeopleLoadState.Idle)
        override val hasLoadedPeople: Boolean
            get() = peopleLoadState.value is PeopleLoadState.Loaded
        override val personMedia = MutableStateFlow<Map<String, PersonMedia>>(emptyMap())
        override val invalidations = MutableSharedFlow<PeopleInvalidation>()

        var ensureResult: Result<Unit> = Result.success(Unit)
        var ensureCalls = 0
        val updateCalls = mutableListOf<Pair<String, String?>>()
        var updateHandler: suspend (String, String?) -> Result<Unit> = { _, _ -> Result.success(Unit) }
        val mergeCalls = mutableListOf<Pair<String, String>>()
        var mergeHandler: suspend (String, String) -> Result<Unit> = { _, _ -> Result.success(Unit) }
        var events: MutableList<String>? = null

        override suspend fun refreshPeople(force: Boolean): Result<Unit> = ensurePeopleLoaded()

        override suspend fun ensurePeopleLoaded(): Result<Unit> {
            // Mirror PeopleRepositoryImpl: this is a no-op once people are already loaded.
            if (hasLoadedPeople) return Result.success(Unit)
            ensureCalls++
            events?.add("ensure")
            val result = ensureResult
            peopleLoadState.value = if (result.isSuccess) {
                PeopleLoadState.Loaded
            } else {
                PeopleLoadState.Error("offline")
            }
            return result
        }

        override suspend fun refreshPersonMedia(personId: String, force: Boolean): Result<PersonMedia> = Result.failure(UnsupportedOperationException("not used"))

        override fun observePersonMedia(personId: String): Flow<PersonMedia?> = flowOf(null)

        override suspend fun updatePersonName(personId: String, name: String?): Result<Unit> {
            events?.add("update:$personId")
            updateCalls += personId to name
            return updateHandler(personId, name)
        }

        override suspend fun updatePersonCover(personId: String, clusterId: String): Result<Unit> = Result.success(Unit)

        override suspend fun mergePeople(sourcePersonId: String, targetPersonId: String): Result<Unit> {
            events?.add("merge:$sourcePersonId>$targetPersonId")
            mergeCalls += sourcePersonId to targetPersonId
            return mergeHandler(sourcePersonId, targetPersonId)
        }

        override suspend fun unmergePerson(personId: String): Result<Unit> = Result.success(Unit)

        override fun clearAll() = Unit
    }
}
