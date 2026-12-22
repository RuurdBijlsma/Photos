package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.network.dto.MergePersonRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdatePersonRequestDto
import dev.ruurd.photos.core.network.proto.FullPersonMediaResponse
import dev.ruurd.photos.core.network.proto.ListPeopleResponse
import dev.ruurd.photos.core.network.proto.PersonInfo
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.PeopleInvalidation
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.PersonNotFoundException
import dev.ruurd.photos.domain.repository.MediaDetailsRepository
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PeopleRepositoryImplTest {

    private val testDispatcher = StandardTestDispatcher()
    private val dispatchers = TestAppDispatchers(testDispatcher)

    private inner class FakePeopleApiService : StubPhotosApiService() {
        var listCalls = 0
        var listGate: CompletableDeferred<Response<ListPeopleResponse>>? = null
        var listResponse: () -> Response<ListPeopleResponse> = {
            Response.success(ListPeopleResponse.getDefaultInstance())
        }

        var events: MutableList<String>? = null
        val detailCalls = mutableMapOf<String, Int>()
        var detailHandler: suspend (String) -> Response<FullPersonMediaResponse> = { id ->
            Response.success(FullPersonMediaResponse.newBuilder().setPerson(personInfo(id)).build())
        }

        var updateGate: CompletableDeferred<Unit>? = null
        var updateResponse: (String, UpdatePersonRequestDto) -> Response<Unit> = { _, _ ->
            Response.success(Unit)
        }
        var lastUpdate: Pair<String, UpdatePersonRequestDto>? = null

        var mergeResponse: (String, String) -> Response<Unit> = { _, _ -> Response.success(Unit) }
        val mergeCalls = mutableListOf<Pair<String, String>>()

        var unmergeResponse: (String) -> Response<Unit> = { Response.success(Unit) }
        val unmergeCalls = mutableListOf<String>()

        override suspend fun listPeople(): Response<ListPeopleResponse> {
            listCalls++
            events?.add("listPeople")
            return listGate?.await() ?: listResponse()
        }

        override suspend fun getPersonMedia(personId: String): Response<FullPersonMediaResponse> {
            detailCalls[personId] = (detailCalls[personId] ?: 0) + 1
            events?.add("getPersonMedia:$personId")
            return detailHandler(personId)
        }

        override suspend fun updatePerson(
            personId: String,
            request: UpdatePersonRequestDto,
        ): Response<Unit> {
            events?.add("updatePerson:$personId")
            lastUpdate = personId to request
            updateGate?.await()
            return updateResponse(personId, request)
        }

        override suspend fun mergePerson(
            personId: String,
            request: MergePersonRequestDto,
        ): Response<Unit> {
            events?.add("mergePerson:$personId")
            mergeCalls += personId to request.targetPersonId
            return mergeResponse(personId, request.targetPersonId)
        }

        override suspend fun unmergePerson(personId: String): Response<Unit> {
            events?.add("unmergePerson:$personId")
            unmergeCalls += personId
            return unmergeResponse(personId)
        }
    }

    private class RecordingMediaDetailsRepository(
        val events: MutableList<String> = mutableListOf(),
    ) : MediaDetailsRepository {
        var clearCalls = 0

        override fun peek(cloudId: String): MediaDetails? = null

        override suspend fun get(cloudId: String): MediaDetails? = null

        override fun evict(cloudIds: Collection<String>) = Unit

        override fun clear() {
            clearCalls++
            events += "clear"
        }
    }

    private fun TestScope.createRepo(
        api: FakePeopleApiService,
        details: RecordingMediaDetailsRepository = RecordingMediaDetailsRepository(),
    ): PeopleRepositoryImpl = PeopleRepositoryImpl(
        apiService = api,
        mediaDetailsRepository = details,
        scope = backgroundScope,
        dispatchers = dispatchers,
    )

    private fun personInfo(
        id: String,
        name: String? = null,
        photoCount: Int = 0,
        faceThumbId: String? = null,
        clusters: List<String> = emptyList(),
    ): PersonInfo = PersonInfo.newBuilder().apply {
        setId(id)
        if (name != null) setName(name)
        setPhotoCount(photoCount)
        if (faceThumbId != null) setFaceThumbId(faceThumbId)
        addAllFaceClusterIds(clusters)
    }.build()

    @Test
    fun `refreshPeople maps responses and publishes loaded state`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 3, "c1", listOf("c1", "c2")))
                        .addPeople(personInfo("p2", "", 0, "", emptyList()))
                        .build(),
                )
            }
        }
        val repo = createRepo(api)

        assertEquals(PeopleLoadState.Idle, repo.peopleLoadState.value)
        val result = repo.refreshPeople()

        assertTrue(result.isSuccess)
        assertEquals(listOf("p1", "p2"), repo.people.value.map { it.id })
        assertEquals("Ada", repo.people.value[0].name)
        assertEquals(listOf("c1", "c2"), repo.people.value[0].faceClusterIds)
        assertNull(repo.people.value[1].name)
        assertNull(repo.people.value[1].faceThumbId)
        assertEquals(PeopleLoadState.Loaded, repo.peopleLoadState.value)
        assertEquals(1, api.listCalls)
    }

    @Test
    fun `concurrent refreshes coalesce into one request`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Response<ListPeopleResponse>>()
        val api = FakePeopleApiService().apply { listGate = gate }
        val repo = createRepo(api)

        val first = async { repo.refreshPeople() }
        val second = async { repo.refreshPeople() }
        runCurrent()

        assertEquals(1, api.listCalls)
        assertEquals(PeopleLoadState.Loading, repo.peopleLoadState.value)

        gate.complete(
            Response.success(
                ListPeopleResponse.newBuilder()
                    .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                    .build(),
            ),
        )

        assertTrue(first.await().isSuccess)
        assertTrue(second.await().isSuccess)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        assertEquals(1, api.listCalls)
    }

    @Test
    fun `force false and ensurePeopleLoaded skip network when cache is ready`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                        .build(),
                )
            }
        }
        val repo = createRepo(api)

        assertTrue(repo.refreshPeople().isSuccess)
        assertTrue(repo.refreshPeople(force = false).isSuccess)
        assertTrue(repo.ensurePeopleLoaded().isSuccess)

        assertEquals(1, api.listCalls)
    }

    @Test
    fun `failure keeps cached people and exposes error`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                        .build(),
                )
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()
        api.listResponse = { Response.error(500, "".toResponseBody()) }

        val result = repo.refreshPeople(force = true)

        assertTrue(result.isFailure)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        val state = repo.peopleLoadState.value
        assertTrue(state is PeopleLoadState.Error)
        assertEquals("HTTP 500", (state as PeopleLoadState.Error).message)
        assertEquals(2, api.listCalls)
    }

    @Test
    fun `ensurePeopleLoaded retries after a failed initial load`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = { Response.error(503, "".toResponseBody()) }
        }
        val repo = createRepo(api)

        assertTrue(repo.ensurePeopleLoaded().isFailure)
        assertTrue(repo.peopleLoadState.value is PeopleLoadState.Error)

        api.listResponse = {
            Response.success(
                ListPeopleResponse.newBuilder()
                    .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                    .build(),
            )
        }
        assertTrue(repo.ensurePeopleLoaded().isSuccess)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        assertEquals(PeopleLoadState.Loaded, repo.peopleLoadState.value)
        assertEquals(2, api.listCalls)
    }

    @Test
    fun `detail refresh caches items and merges summary into people list`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Old", 1, null, listOf("c1")))
                        .addPeople(personInfo("p2", "Bob", 2, null, listOf("c2")))
                        .build(),
                )
            }
            detailHandler = { id ->
                Response.success(
                    FullPersonMediaResponse.newBuilder()
                        .setPerson(personInfo(id, "Ada", 5, "c1", listOf("c1", "c3")))
                        .addItems(SimpleTimelineItem.newBuilder().setId("m1").setIsVideo(true))
                        .build(),
                )
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()

        val result = repo.refreshPersonMedia("p1")

        assertTrue(result.isSuccess)
        val media = result.getOrThrow()
        assertEquals("Ada", media.person.name)
        assertEquals(listOf("m1"), media.items.map { it.id })
        assertEquals("Ada", repo.personMedia.value["p1"]?.person?.name)
        assertEquals(listOf("p1", "p2"), repo.people.value.map { it.id })
        assertEquals("Ada", repo.people.value[0].name)
        assertEquals(5, repo.people.value[0].photoCount)
        assertEquals("Bob", repo.people.value[1].name)
    }

    @Test
    fun `non-forced detail refreshes cache and coalesce concurrent callers`() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Response<FullPersonMediaResponse>>()
        val api = FakePeopleApiService().apply {
            detailHandler = { gate.await() }
        }
        val repo = createRepo(api)

        val first = async { repo.refreshPersonMedia("p1") }
        val second = async { repo.refreshPersonMedia("p1") }
        runCurrent()

        assertEquals(1, api.detailCalls["p1"])
        gate.complete(
            Response.success(
                FullPersonMediaResponse.newBuilder().setPerson(personInfo("p1", "Ada", 1)).build(),
            ),
        )
        assertTrue(first.await().isSuccess)
        assertTrue(second.await().isSuccess)
        assertTrue(repo.refreshPersonMedia("p1").isSuccess)
        assertEquals(1, api.detailCalls["p1"])
        assertTrue(repo.refreshPersonMedia("p1", force = true).isSuccess)
        assertEquals(2, api.detailCalls["p1"])
    }

    @Test
    fun `404 detail removes person from list and cache`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                        .addPeople(personInfo("p2", "Bob", 1, null, listOf("c2")))
                        .build(),
                )
            }
            detailHandler = {
                Response.success(
                    FullPersonMediaResponse.newBuilder().setPerson(personInfo("p1", "Ada", 1)).build(),
                )
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()
        assertTrue(repo.refreshPersonMedia("p1").isSuccess)
        assertTrue(repo.personMedia.value.containsKey("p1"))

        api.detailHandler = { Response.error(404, "".toResponseBody()) }
        val result = repo.refreshPersonMedia("p1", force = true)

        assertTrue(result.exceptionOrNull() is PersonNotFoundException)
        assertEquals(listOf("p2"), repo.people.value.map { it.id })
        assertFalse(repo.personMedia.value.containsKey("p1"))
    }

    @Test
    fun `network failure keeps cached detail and people`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                        .build(),
                )
            }
            detailHandler = {
                Response.success(
                    FullPersonMediaResponse.newBuilder().setPerson(personInfo("p1", "Ada", 1)).build(),
                )
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()
        assertTrue(repo.refreshPersonMedia("p1").isSuccess)
        api.detailHandler = { throw IOException("offline") }

        val result = repo.refreshPersonMedia("p1", force = true)

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals("Ada", repo.personMedia.value["p1"]?.person?.name)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
    }

    @Test
    fun `stale forced detail response cannot overwrite refreshed cache`() = runTest(testDispatcher) {
        val staleGate = CompletableDeferred<Response<FullPersonMediaResponse>>()
        val staleStarted = CompletableDeferred<Unit>()
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Initial", 1, null, listOf("c1")))
                        .build(),
                )
            }
            detailHandler = { id ->
                if ((detailCalls[id] ?: 0) == 1) {
                    staleStarted.complete(Unit)
                    withContext(NonCancellable) { staleGate.await() }
                } else {
                    Response.success(
                        FullPersonMediaResponse.newBuilder()
                            .setPerson(personInfo(id, "Fresh", 2, null, listOf("c1")))
                            .build(),
                    )
                }
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()

        val stale = async { repo.refreshPersonMedia("p1") }
        runCurrent()
        staleStarted.await()
        val forced = async { repo.refreshPersonMedia("p1", force = true) }
        runCurrent()
        assertTrue(forced.await().isSuccess)
        assertEquals("Fresh", repo.personMedia.value["p1"]?.person?.name)

        staleGate.complete(
            Response.success(
                FullPersonMediaResponse.newBuilder()
                    .setPerson(personInfo("p1", "Stale", 9, null, listOf("c1")))
                    .build(),
            ),
        )
        runCurrent()

        assertTrue(stale.await().isFailure)
        assertEquals("Fresh", repo.personMedia.value["p1"]?.person?.name)
        assertEquals("Fresh", repo.people.value.first { it.id == "p1" }.name)
        assertEquals(2, api.detailCalls["p1"])
    }

    @Test
    fun `detail cache evicts oldest entries beyond capacity`() = runTest(testDispatcher) {
        val api = FakePeopleApiService()
        val repo = createRepo(api)

        for (i in 0 until 9) {
            assertTrue(repo.refreshPersonMedia("p$i").isSuccess)
        }

        assertEquals(8, repo.personMedia.value.size)
        assertFalse(repo.personMedia.value.containsKey("p0"))
        assertTrue(repo.personMedia.value.containsKey("p8"))
    }

    @Test
    fun `detail cache evicts entries beyond item budget`() = runTest(testDispatcher) {
        val api = FakePeopleApiService().apply {
            detailHandler = { id ->
                val builder = FullPersonMediaResponse.newBuilder().setPerson(personInfo(id))
                val count = if (id == "p1") 20_000 else 1
                repeat(count) { index ->
                    builder.addItems(SimpleTimelineItem.newBuilder().setId("$id-$index"))
                }
                Response.success(builder.build())
            }
        }
        val repo = createRepo(api)

        assertTrue(repo.refreshPersonMedia("p1").isSuccess)
        assertTrue(repo.refreshPersonMedia("p2").isSuccess)

        assertEquals(setOf("p2"), repo.personMedia.value.keys)
    }

    @Test
    fun `updatePersonName trims, clears details before invalidation, then refreshes`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val details = RecordingMediaDetailsRepository(events)
        var renamed = false
        val api = FakePeopleApiService().apply {
            this.events = events
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", if (renamed) "Ada" else "Old", 1, null, listOf("c1")))
                        .build(),
                )
            }
            detailHandler = { id ->
                Response.success(
                    FullPersonMediaResponse.newBuilder()
                        .setPerson(personInfo(id, "Ada", 1, null, listOf("c1")))
                        .build(),
                )
            }
            updateResponse = { _, _ ->
                renamed = true
                Response.success(Unit)
            }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch {
            repo.invalidations.collect {
                invalidations += it
                events += "invalidation:${it.personId}"
            }
        }
        runCurrent()
        events.clear()

        val result = repo.updatePersonName("p1", "  Ada  ")

        assertTrue(result.isSuccess)
        assertEquals(
            UpdatePersonRequestDto(name = PatchField.Value("Ada")),
            api.lastUpdate?.second,
        )
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        assertEquals("Ada", repo.people.value.single().name)
        assertEquals(1, details.clearCalls)
        assertEquals(1, invalidations.size)
        assertEquals("p1", invalidations.single().personId)
        assertEquals(1L, invalidations.single().revision)
        assertEquals("updatePerson:p1", events.first())
        val clearIndex = events.indexOf("clear")
        val invalidationIndex = events.indexOf("invalidation:p1")
        assertTrue(clearIndex in 1 until invalidationIndex)
        assertTrue(events.indexOf("getPersonMedia:p1") > invalidationIndex)
        assertTrue(events.lastIndexOf("listPeople") > invalidationIndex)
        assertEquals(2, api.listCalls)
        assertEquals(1, api.detailCalls["p1"])
    }

    @Test
    fun `updatePersonName sends SetNull for blank or null names`() = runTest(testDispatcher) {
        val api = FakePeopleApiService()
        val repo = createRepo(api)

        assertTrue(repo.updatePersonName("p1", "   ").isSuccess)
        assertEquals(
            UpdatePersonRequestDto(name = PatchField.SetNull),
            api.lastUpdate?.second,
        )
        assertTrue(repo.updatePersonName("p1", null).isSuccess)
        assertEquals(
            UpdatePersonRequestDto(name = PatchField.SetNull),
            api.lastUpdate?.second,
        )
        assertTrue(repo.updatePersonName("p1", "Ada").isSuccess)
        assertEquals(
            UpdatePersonRequestDto(name = PatchField.Value("Ada")),
            api.lastUpdate?.second,
        )
        assertEquals(PatchField.Ignore, api.lastUpdate?.second?.faceThumbId)
    }

    @Test
    fun `failed or cancelled mutation has no side effects`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val details = RecordingMediaDetailsRepository(events)
        val api = FakePeopleApiService().apply {
            this.events = events
            updateResponse = { _, _ -> Response.error(500, "".toResponseBody()) }
        }
        val repo = createRepo(api, details)
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch { repo.invalidations.collect { invalidations += it } }
        runCurrent()

        val httpFailure = repo.updatePersonName("p1", "Ada")

        assertTrue(httpFailure.exceptionOrNull() is MutationException)
        assertEquals(500, (httpFailure.exceptionOrNull() as MutationException).httpCode)
        assertEquals(0, details.clearCalls)
        assertTrue(invalidations.isEmpty())
        assertEquals(0, api.detailCalls.size)
        assertEquals(0, api.listCalls)

        api.updateResponse = { _, _ -> throw IOException("offline") }
        val offlineFailure = repo.updatePersonName("p1", "Ada")
        assertTrue(offlineFailure.exceptionOrNull() is IOException)
        assertEquals(0, details.clearCalls)
        assertTrue(invalidations.isEmpty())

        val gate = CompletableDeferred<Unit>()
        api.updateGate = gate
        api.updateResponse = { _, _ -> Response.success(Unit) }
        val cancelled = async { repo.updatePersonName("p1", "Ada") }
        runCurrent()
        cancelled.cancel()
        runCurrent()
        assertTrue(cancelled.isCancelled)
        assertEquals(0, details.clearCalls)
        assertTrue(invalidations.isEmpty())
        assertFalse(events.contains("clear"))
    }

    @Test
    fun `failed post-mutation refresh does not fail the mutation`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val details = RecordingMediaDetailsRepository(events)
        val api = FakePeopleApiService().apply {
            this.events = events
            listResponse = { Response.error(500, "".toResponseBody()) }
            detailHandler = { Response.error(500, "".toResponseBody()) }
        }
        val repo = createRepo(api, details)
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch { repo.invalidations.collect { invalidations += it } }
        runCurrent()

        val result = repo.updatePersonName("p1", "Ada")

        assertTrue(result.isSuccess)
        assertEquals(1, details.clearCalls)
        assertEquals(1, invalidations.size)
        assertEquals("p1", invalidations.single().personId)
        assertEquals(1, api.listCalls)
        assertEquals(1, api.detailCalls["p1"])
    }

    @Test
    fun `updatePersonCover validates cached clusters and no-ops for current cover`() = runTest(testDispatcher) {
        val details = RecordingMediaDetailsRepository()
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 2, "c2", listOf("c1", "c2")))
                        .build(),
                )
            }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()

        val invalid = repo.updatePersonCover("p1", "unknown")
        assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
        assertNull(api.lastUpdate)
        assertEquals(0, details.clearCalls)

        val unknownPerson = repo.updatePersonCover("missing", "c1")
        assertTrue(unknownPerson.exceptionOrNull() is IllegalArgumentException)
        assertNull(api.lastUpdate)

        val same = repo.updatePersonCover("p1", "c2")
        assertTrue(same.isSuccess)
        assertNull(api.lastUpdate)
        assertEquals(0, details.clearCalls)

        val changed = repo.updatePersonCover("p1", "c1")
        assertTrue(changed.isSuccess)
        assertEquals(
            UpdatePersonRequestDto(faceThumbId = PatchField.Value("c1")),
            api.lastUpdate?.second,
        )
        assertEquals(1, details.clearCalls)
    }

    @Test
    fun `updatePersonCover no-ops when selecting the fallback main cluster`() = runTest(testDispatcher) {
        val details = RecordingMediaDetailsRepository()
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 2, null, listOf("c1", "c2")))
                        .build(),
                )
            }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()

        assertTrue(repo.updatePersonCover("p1", "c1").isSuccess)

        assertNull(api.lastUpdate)
        assertEquals(0, details.clearCalls)
    }

    @Test
    fun `mergePeople removes target, clears, emits source invalidation and refreshes`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val details = RecordingMediaDetailsRepository(events)
        var merged = false
        val api = FakePeopleApiService().apply {
            this.events = events
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 2, null, listOf("c1")))
                        .apply {
                            if (!merged) addPeople(personInfo("p2", "Bob", 1, null, listOf("c2")))
                        }
                        .build(),
                )
            }
            detailHandler = { id ->
                Response.success(
                    FullPersonMediaResponse.newBuilder()
                        .setPerson(personInfo(id, "Ada", 2, null, listOf("c1")))
                        .build(),
                )
            }
            mergeResponse = { _, _ ->
                merged = true
                Response.success(Unit)
            }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()
        assertTrue(repo.refreshPersonMedia("p2").isSuccess)
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch {
            repo.invalidations.collect {
                invalidations += it
                events += "invalidation:${it.personId}"
            }
        }
        runCurrent()
        events.clear()

        val result = repo.mergePeople("p1", "p2")

        assertTrue(result.isSuccess)
        assertEquals(listOf("p1" to "p2"), api.mergeCalls)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        assertFalse(repo.personMedia.value.containsKey("p2"))
        assertEquals(1, details.clearCalls)
        assertEquals("p1", invalidations.single().personId)
        assertEquals("mergePerson:p1", events.first())
        val clearIndex = events.indexOf("clear")
        val invalidationIndex = events.indexOf("invalidation:p1")
        assertTrue(clearIndex in 1 until invalidationIndex)
        assertTrue(events.indexOf("getPersonMedia:p1") > invalidationIndex)
        assertTrue(events.lastIndexOf("listPeople") > invalidationIndex)
        assertEquals(2, api.listCalls)
        assertEquals(1, api.detailCalls["p1"])
    }

    @Test
    fun `failed merge keeps target and has no side effects`() = runTest(testDispatcher) {
        val details = RecordingMediaDetailsRepository()
        var merged = false
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 2, null, listOf("c1")))
                        .addPeople(personInfo("p2", "Bob", 1, null, listOf("c2")))
                        .build(),
                )
            }
            mergeResponse = { _, _ -> Response.error(409, "".toResponseBody()) }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()
        assertTrue(repo.refreshPersonMedia("p2").isSuccess)
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch { repo.invalidations.collect { invalidations += it } }
        runCurrent()

        val result = repo.mergePeople("p1", "p2")

        assertTrue(result.exceptionOrNull() is MutationException)
        assertEquals(409, (result.exceptionOrNull() as MutationException).httpCode)
        assertFalse(merged)
        assertEquals(listOf("p1", "p2"), repo.people.value.map { it.id })
        assertTrue(repo.personMedia.value.containsKey("p2"))
        assertEquals(0, details.clearCalls)
        assertTrue(invalidations.isEmpty())
    }

    @Test
    fun `unmergePerson clears, emits invalidation and refreshes kept person and list`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val details = RecordingMediaDetailsRepository(events)
        var unmerged = false
        val api = FakePeopleApiService().apply {
            this.events = events
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 2, null, listOf("c1")))
                        .apply {
                            if (unmerged) addPeople(personInfo("p3", null, 1, null, listOf("c2")))
                        }
                        .build(),
                )
            }
            detailHandler = { id ->
                Response.success(
                    FullPersonMediaResponse.newBuilder()
                        .setPerson(personInfo(id, "Ada", 2, null, listOf("c1")))
                        .build(),
                )
            }
            unmergeResponse = {
                unmerged = true
                Response.success(Unit)
            }
        }
        val repo = createRepo(api, details)
        repo.refreshPeople()
        val invalidations = mutableListOf<PeopleInvalidation>()
        backgroundScope.launch {
            repo.invalidations.collect {
                invalidations += it
                events += "invalidation:${it.personId}"
            }
        }
        runCurrent()
        events.clear()

        val result = repo.unmergePerson("p1")

        assertTrue(result.isSuccess)
        assertEquals(listOf("p1"), api.unmergeCalls)
        assertEquals(listOf("p1", "p3"), repo.people.value.map { it.id })
        assertEquals(1, details.clearCalls)
        assertEquals("p1", invalidations.single().personId)
        assertEquals("unmergePerson:p1", events.first())
        val clearIndex = events.indexOf("clear")
        val invalidationIndex = events.indexOf("invalidation:p1")
        assertTrue(clearIndex in 1 until invalidationIndex)
        assertTrue(events.indexOf("getPersonMedia:p1") > invalidationIndex)
        assertTrue(events.lastIndexOf("listPeople") > invalidationIndex)
        assertEquals(2, api.listCalls)
        assertEquals(1, api.detailCalls["p1"])
    }

    @Test
    fun `clearAll cancels in-flight requests and empties caches`() = runTest(testDispatcher) {
        val staleStarted = CompletableDeferred<Unit>()
        val staleGate = CompletableDeferred<Response<FullPersonMediaResponse>>()
        val listGate = CompletableDeferred<Response<ListPeopleResponse>>()
        val api = FakePeopleApiService().apply {
            listResponse = {
                Response.success(
                    ListPeopleResponse.newBuilder()
                        .addPeople(personInfo("p1", "Ada", 1, null, listOf("c1")))
                        .build(),
                )
            }
            detailHandler = { id ->
                if (detailCalls[id] == 2) {
                    staleStarted.complete(Unit)
                    withContext(NonCancellable) { staleGate.await() }
                } else {
                    Response.success(
                        FullPersonMediaResponse.newBuilder()
                            .setPerson(personInfo(id, "Ada", 1, null, listOf("c1")))
                            .build(),
                    )
                }
            }
        }
        val repo = createRepo(api)
        repo.refreshPeople()
        assertTrue(repo.refreshPersonMedia("p1").isSuccess)

        api.listGate = listGate
        val inFlightList = async { repo.refreshPeople(force = true) }
        val inFlightDetail = async { repo.refreshPersonMedia("p1", force = true) }
        runCurrent()
        staleStarted.await()

        repo.clearAll()
        runCurrent()

        assertTrue(repo.people.value.isEmpty())
        assertEquals(PeopleLoadState.Idle, repo.peopleLoadState.value)
        assertTrue(repo.personMedia.value.isEmpty())
        assertTrue(inFlightList.await().isFailure)

        api.detailHandler = { id ->
            Response.success(
                FullPersonMediaResponse.newBuilder()
                    .setPerson(personInfo(id, "Fresh", 3, null, listOf("c1")))
                    .build(),
            )
        }
        assertTrue(repo.refreshPersonMedia("p1").isSuccess)
        staleGate.complete(
            Response.success(
                FullPersonMediaResponse.newBuilder()
                    .setPerson(personInfo("p1", "Late", 9, null, listOf("c1")))
                    .build(),
            ),
        )
        runCurrent()

        assertTrue(inFlightDetail.await().isFailure)
        assertEquals("Fresh", repo.personMedia.value["p1"]?.person?.name)

        api.listGate = null
        assertTrue(repo.refreshPeople().isSuccess)
        assertEquals(listOf("p1"), repo.people.value.map { it.id })
        assertEquals(PeopleLoadState.Loaded, repo.peopleLoadState.value)
    }
}
