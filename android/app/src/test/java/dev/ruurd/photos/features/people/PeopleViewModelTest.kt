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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PeopleViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `init performs no network call and derives sections from repository emissions`() =
        runTest(testDispatcher) {
            val repo = FakePeopleRepository()
            val viewModel = PeopleViewModel(repo)
            val states = mutableListOf<PeopleUiState>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect { states += it }
            }
            runCurrent()

            assertEquals(0, repo.refreshCalls)
            assertEquals(0, repo.ensureCalls)

            repo.people.value = listOf(
                person("u1", null, 2),
                person("a", "Alice", 5),
            ).toImmutableList()
            repo.peopleLoadState.value = PeopleLoadState.Loaded
            runCurrent()

            val current = viewModel.uiState.value
            assertEquals(2, current.totalCount)
            assertEquals(2, current.sections.size)
            assertEquals(listOf("a", "u1"), current.carouselPeople.map { it.id })
            assertEquals(listOf("person:a", "unnamed_header", "person:u1"), current.gridEntries.map { it.key })
        }

    @Test
    fun `drop opens merge with dropped-on as survivor and name-merge when both are unnamed`() =
        runTest(testDispatcher) {
            val repo = FakePeopleRepository().apply {
                people.value = listOf(
                    person("named1", "Alice", 5),
                    person("named2", "Bob", 3),
                    person("u1", null, 4),
                    person("u2", null, 2),
                ).toImmutableList()
                peopleLoadState.value = PeopleLoadState.Loaded
            }
            val viewModel = PeopleViewModel(repo)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect {}
            }
            runCurrent()

            viewModel.onPersonDropped(draggedId = "named2", droppedOnId = "named1")
            runCurrent()
            val merge = viewModel.uiState.value.editState.dialog as PeopleEditDialog.Merge
            assertEquals("named1", merge.source.id)
            assertEquals("named2", merge.target.id)

            viewModel.onDismissEdit()
            runCurrent()

            viewModel.onPersonDropped(draggedId = "u2", droppedOnId = "u1")
            runCurrent()
            val nameMerge = viewModel.uiState.value.editState.dialog as PeopleEditDialog.NameMerge
            assertEquals("u1", nameMerge.source.id)
            assertEquals("u2", nameMerge.target.id)
        }

    @Test
    fun `drop ignores self and emits message when a person disappeared`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            people.value = listOf(person("a", "Alice", 2)).toImmutableList()
            peopleLoadState.value = PeopleLoadState.Loaded
        }
        val viewModel = PeopleViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.messages.collect { messages += it }
        }
        runCurrent()

        viewModel.onPersonDropped(draggedId = "a", droppedOnId = "a")
        runCurrent()
        assertEquals(PeopleEditDialog.None, viewModel.uiState.value.editState.dialog)
        assertTrue(messages.isEmpty())

        viewModel.onPersonDropped(draggedId = "a", droppedOnId = "missing")
        runCurrent()
        assertEquals(PeopleEditDialog.None, viewModel.uiState.value.editState.dialog)
        assertEquals(listOf("That person is no longer available."), messages)
    }

    @Test
    fun `offline and active mutations block drag starts and accessibility merge`() =
        runTest(testDispatcher) {
            val gate = CompletableDeferred<Result<Unit>>()
            val repo = FakePeopleRepository().apply {
                people.value = listOf(
                    person("a", "Alice", 2),
                    person("b", "Bob", 3),
                ).toImmutableList()
                peopleLoadState.value = PeopleLoadState.Loaded
                mergeHandler = { _, _ -> gate.await() }
            }
            val viewModel = PeopleViewModel(repo)
            val messages = mutableListOf<String>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect {}
            }
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.messages.collect { messages += it }
            }
            runCurrent()

            assertFalse(viewModel.canStartDrag(isOnline = false))
            viewModel.notifyDragBlocked(isOnline = false)
            viewModel.onAccessibilityMerge("a", isOnline = false)
            runCurrent()
            assertEquals(listOf("Connect to merge people.", "Connect to merge people."), messages)

            assertTrue(viewModel.canStartDrag(isOnline = true))
            viewModel.onPersonDropped(draggedId = "b", droppedOnId = "a")
            runCurrent()
            assertFalse(viewModel.canStartDrag(isOnline = true))

            viewModel.onConfirmEdit()
            runCurrent()
            assertTrue(viewModel.uiState.value.isMutating)
            assertFalse(viewModel.canStartDrag(isOnline = true))

            gate.complete(Result.success(Unit))
            runCurrent()
            assertFalse(viewModel.uiState.value.isMutating)
            assertTrue(viewModel.canStartDrag(isOnline = true))
        }

    @Test
    fun `both-unnamed merge emits confirmation snackbar message`() = runTest(testDispatcher) {
        val repo = FakePeopleRepository().apply {
            people.value = listOf(
                person("u1", null, 3),
                person("u2", null, 2),
            ).toImmutableList()
            peopleLoadState.value = PeopleLoadState.Loaded
        }
        val viewModel = PeopleViewModel(repo)
        val messages = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.messages.collect { messages += it }
        }
        runCurrent()

        viewModel.onPersonDropped(draggedId = "u2", droppedOnId = "u1")
        viewModel.onDraftChanged("Cara")
        viewModel.onConfirmEdit()
        runCurrent()

        assertEquals(listOf("Merged into Cara"), messages)
    }

    private fun person(id: String, name: String?, count: Int): Person = Person(
        id = id,
        name = name,
        photoCount = count,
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

        var refreshCalls = 0
        var ensureCalls = 0
        var mergeHandler: suspend (String, String) -> Result<Unit> = { _, _ -> Result.success(Unit) }

        override suspend fun refreshPeople(force: Boolean): Result<Unit> {
            refreshCalls++
            return Result.success(Unit)
        }

        override suspend fun ensurePeopleLoaded(): Result<Unit> {
            ensureCalls++
            return Result.success(Unit)
        }

        override suspend fun refreshPersonMedia(personId: String, force: Boolean): Result<PersonMedia> =
            Result.failure(UnsupportedOperationException("not used"))

        override fun observePersonMedia(personId: String): Flow<PersonMedia?> = flowOf(null)

        override suspend fun updatePersonName(personId: String, name: String?): Result<Unit> =
            Result.success(Unit)

        override suspend fun updatePersonCover(personId: String, clusterId: String): Result<Unit> =
            Result.success(Unit)

        override suspend fun mergePeople(sourcePersonId: String, targetPersonId: String): Result<Unit> =
            mergeHandler(sourcePersonId, targetPersonId)

        override suspend fun unmergePerson(personId: String): Result<Unit> = Result.success(Unit)

        override fun clearAll() = Unit
    }
}
