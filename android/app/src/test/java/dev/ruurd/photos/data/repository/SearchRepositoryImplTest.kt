package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.CloudItemsChange
import dev.ruurd.photos.core.common.MediaRefreshCoordinator
import dev.ruurd.photos.core.network.InMemorySearchPreferencesSource
import dev.ruurd.photos.core.network.dto.SearchFilterRangesDto
import dev.ruurd.photos.core.network.proto.SearchResponse
import dev.ruurd.photos.core.network.proto.SearchSuggestion
import dev.ruurd.photos.core.network.proto.SearchSuggestionsResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.core.network.proto.SuggestionType
import dev.ruurd.photos.domain.model.SearchException
import dev.ruurd.photos.domain.model.SearchQueryRequest
import dev.ruurd.photos.domain.model.SearchSuggestionItem
import dev.ruurd.photos.domain.model.SearchSuggestionKind
import dev.ruurd.photos.testing.StubPhotosApiService
import dev.ruurd.photos.testing.TestAppDispatchers
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SearchRepositoryImplTest {

    private class FakeRefreshCoordinator : MediaRefreshCoordinator {
        val cloudChanges = MutableSharedFlow<CloudItemsChange>(extraBufferCapacity = 16)
        val redirects = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)

        override val cloudItemsChanges: Flow<CloudItemsChange> = cloudChanges
        override val redirectedMediaIds: Flow<Pair<String, String>> = redirects

        override fun onCloudItemsChanged(upserted: Collection<String>, deleted: Collection<String>) {
            cloudChanges.tryEmit(CloudItemsChange(upserted.toSet(), deleted.toSet()))
        }

        override fun onItemIdRedirected(oldMediaId: String, newMediaId: String) {
            redirects.tryEmit(oldMediaId to newMediaId)
        }
    }

    private fun createRepo(
        scope: TestScope,
        api: StubPhotosApiService,
        prefs: InMemorySearchPreferencesSource = InMemorySearchPreferencesSource(),
        coordinator: FakeRefreshCoordinator = FakeRefreshCoordinator(),
        isOnline: () -> Boolean = { true },
    ): SearchRepositoryImpl {
        val dispatchers = TestAppDispatchers(StandardTestDispatcher(scope.testScheduler))
        return SearchRepositoryImpl(
            apiService = api,
            searchPreferencesSource = prefs,
            mediaRefreshCoordinator = coordinator,
            isOnline = isOnline,
            scope = scope.backgroundScope,
            dispatchers = dispatchers,
        )
    }

    @Test
    fun `getSuggestions merges local history before api suggestions and suppresses SEARCH dupes`() = runTest {
        val prefs = InMemorySearchPreferencesSource(
            initialHistory = persistentListOf("beach day", "beach sunset", "beach walk", "beach party"),
        )
        val api = object : StubPhotosApiService() {
            override suspend fun getSearchSuggestions(
                query: String,
                limit: Int,
            ): Response<SearchSuggestionsResponse> = Response.success(
                SearchSuggestionsResponse.newBuilder()
                    .addSuggestions(
                        SearchSuggestion.newBuilder()
                            .setText("BEACH DAY")
                            .setSuggestionType(SuggestionType.SEARCH),
                    )
                    .addSuggestions(
                        SearchSuggestion.newBuilder()
                            .setText("Beach Day")
                            .setSuggestionType(SuggestionType.ALBUM)
                            .setId("alb-1"),
                    )
                    .addSuggestions(
                        SearchSuggestion.newBuilder()
                            .setText("Beach")
                            .setSuggestionType(SuggestionType.LOCATION)
                            .setId("place:123"),
                    )
                    .addSuggestions(
                        SearchSuggestion.newBuilder()
                            .setText("beach ball")
                            .setSuggestionType(SuggestionType.SEARCH),
                    )
                    .build(),
            )
        }
        val repo = createRepo(this, api, prefs)

        val suggestions = repo.getSuggestions("beach", limit = 10).getOrThrow()

        assertEquals(
            listOf(
                SearchSuggestionItem("beach day", SearchSuggestionKind.HISTORY),
                SearchSuggestionItem("beach sunset", SearchSuggestionKind.HISTORY),
                SearchSuggestionItem("beach walk", SearchSuggestionKind.HISTORY),
                SearchSuggestionItem("Beach Day", SearchSuggestionKind.ALBUM, "alb-1"),
                SearchSuggestionItem("Beach", SearchSuggestionKind.LOCATION, "place:123"),
                SearchSuggestionItem("beach ball", SearchSuggestionKind.SEARCH),
            ),
            suggestions,
        )
    }

    @Test
    fun `search uses LRU cache unless useCache is false and prunes deleted or redirected ids`() = runTest {
        val calls = AtomicInteger(0)
        val coordinator = FakeRefreshCoordinator()
        val api = object : StubPhotosApiService() {
            override suspend fun search(
                query: String?,
                limit: Int?,
                offset: Int?,
                startDate: String?,
                endDate: String?,
                mediaType: String?,
                sortBy: String?,
                negativeQuery: String?,
                countryCodes: String?,
                personIds: String?,
                allFacesRequired: Boolean?,
            ): Response<SearchResponse> {
                calls.incrementAndGet()
                return Response.success(
                    SearchResponse.newBuilder()
                        .addItems(SimpleTimelineItem.newBuilder().setId("c1"))
                        .addItems(SimpleTimelineItem.newBuilder().setId("c2"))
                        .addItems(SimpleTimelineItem.newBuilder().setId("c3"))
                        .build(),
                )
            }
        }
        val repo = createRepo(this, api, coordinator = coordinator)
        val req = SearchQueryRequest(text = "dog")

        val first = repo.search(req, limit = 10, offset = 0).getOrThrow()
        assertEquals(listOf("c1", "c2", "c3"), first.items.map { it.id })
        assertEquals(1, calls.get())

        val cached = repo.search(req, limit = 10, offset = 0).getOrThrow()
        assertEquals(listOf("c1", "c2", "c3"), cached.items.map { it.id })
        assertEquals(1, calls.get())

        coordinator.onCloudItemsChanged(upserted = emptyList(), deleted = listOf("c2"))
        coordinator.onItemIdRedirected("cloud_c3", "cloud_c3_rot")
        advanceUntilIdle()

        val afterPrune = repo.search(req, limit = 10, offset = 0).getOrThrow()
        assertEquals(listOf("c1"), afterPrune.items.map { it.id })
        assertEquals(1, calls.get())

        val refreshed = repo.search(req, limit = 10, offset = 0, useCache = false).getOrThrow()
        assertEquals(listOf("c1", "c2", "c3"), refreshed.items.map { it.id })
        assertEquals(2, calls.get())
    }

    @Test
    fun `search omits blank query and negativeQuery and maps 404 in similar mode to AnalysisNotReady`() = runTest {
        var capturedQuery: String? = "unset"
        var capturedNegative: String? = "unset"
        var capturedIds = ""
        val api = object : StubPhotosApiService() {
            override suspend fun searchByMediaItems(
                mediaItemIds: String,
                query: String?,
                limit: Int?,
                offset: Int?,
                startDate: String?,
                endDate: String?,
                mediaType: String?,
                sortBy: String?,
                negativeQuery: String?,
                countryCodes: String?,
                personIds: String?,
                allFacesRequired: Boolean?,
            ): Response<SearchResponse> {
                capturedIds = mediaItemIds
                capturedQuery = query
                capturedNegative = negativeQuery
                return Response.error(404, "not ready".toResponseBody("text/plain".toMediaType()))
            }
        }
        val repo = createRepo(this, api)
        val manyIds = (1..60).map { "id$it" }.toImmutableList()

        val result = repo.search(SearchQueryRequest(text = "  ", similarIds = manyIds))

        assertTrue(result.exceptionOrNull() is SearchException.AnalysisNotReady)
        assertNull(capturedQuery)
        assertNull(capturedNegative)
        assertEquals(50, capturedIds.split(',').size)
    }

    @Test
    fun `ensureFilterRangesLoaded deduplicates concurrent calls and keeps cache on failure`() = runTest {
        val calls = AtomicInteger(0)
        var shouldFail = false
        val api = object : StubPhotosApiService() {
            override suspend fun getSearchFilterRanges(): Response<SearchFilterRangesDto> {
                val attempt = calls.incrementAndGet()
                delay(50)
                return if (shouldFail) {
                    Response.error(500, "boom".toResponseBody("text/plain".toMediaType()))
                } else {
                    Response.success(
                        SearchFilterRangesDto(
                            availableMonths = listOf("2024-0$attempt-01"),
                            people = listOf(listOf("Ada", "p1")),
                            countries = listOf(listOf("NL", "Netherlands")),
                        ),
                    )
                }
            }
        }
        val repo = createRepo(this, api)

        val a = async { repo.ensureFilterRangesLoaded() }
        val b = async { repo.ensureFilterRangesLoaded() }
        val resA = a.await().getOrThrow()
        val resB = b.await().getOrThrow()

        assertEquals(1, calls.get())
        assertEquals(listOf(YearMonth.of(2024, 1)), resA.availableMonths)
        assertEquals(resA, resB)

        shouldFail = true
        val forceRes = repo.ensureFilterRangesLoaded(force = true)
        assertTrue(forceRes.isFailure)
        assertEquals(listOf(YearMonth.of(2024, 1)), repo.filterRanges.value?.availableMonths)
    }

    @Test
    fun `clearSessionState clears filter ranges, cache, and preferences`() = runTest {
        val prefs = InMemorySearchPreferencesSource(
            initialHistory = persistentListOf("cats"),
            initialPlaceholder = "dogs",
        )
        val calls = AtomicInteger(0)
        val api = object : StubPhotosApiService() {
            override suspend fun getSearchFilterRanges(): Response<SearchFilterRangesDto> = Response.success(
                SearchFilterRangesDto(availableMonths = listOf("2024-05-01")),
            )

            override suspend fun search(
                query: String?,
                limit: Int?,
                offset: Int?,
                startDate: String?,
                endDate: String?,
                mediaType: String?,
                sortBy: String?,
                negativeQuery: String?,
                countryCodes: String?,
                personIds: String?,
                allFacesRequired: Boolean?,
            ): Response<SearchResponse> {
                calls.incrementAndGet()
                return Response.success(
                    SearchResponse.newBuilder()
                        .addItems(SimpleTimelineItem.newBuilder().setId("x1"))
                        .build(),
                )
            }
        }
        val repo = createRepo(this, api, prefs)
        repo.ensureFilterRangesLoaded()
        repo.search(SearchQueryRequest(text = "cats"))
        assertEquals(1, calls.get())

        repo.clearSessionState()

        assertNull(repo.filterRanges.value)
        assertEquals(emptyList<String>(), prefs.history.value)
        assertNull(prefs.placeholderSuggestion.value)

        repo.search(SearchQueryRequest(text = "cats"))
        assertEquals(2, calls.get())
    }
}
