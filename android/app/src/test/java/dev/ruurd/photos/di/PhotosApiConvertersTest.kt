package dev.ruurd.photos.di

import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.MergePersonRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdatePersonRequestDto
import dev.ruurd.photos.core.network.dto.ValidateMediaRequestDto
import dev.ruurd.photos.core.network.proto.FullPersonMediaResponse
import dev.ruurd.photos.core.network.proto.ListPeopleResponse
import dev.ruurd.photos.core.network.proto.LocationDetailsResponse
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.core.network.proto.MapPhotoItem
import dev.ruurd.photos.core.network.proto.MapPhotosResponse
import dev.ruurd.photos.core.network.proto.PersonInfo
import dev.ruurd.photos.core.network.proto.SearchResponse
import dev.ruurd.photos.core.network.proto.SearchSuggestion
import dev.ruurd.photos.core.network.proto.SearchSuggestionsResponse
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import dev.ruurd.photos.core.network.proto.SuggestionType
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import dev.ruurd.photos.core.network.proto.VisitedLocation
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit

class PhotosApiConvertersTest {
    /**
     * Retrofit resolves the response converter on the first call, so this fails with a
     * SerializationException if kotlinx-serialization is registered before the protobuf one.
     */
    @Test
    fun `sync response decodes as protobuf`() = runBlocking {
        val payload = TimelineSyncResponse.getDefaultInstance().toByteArray()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/x-protobuf".toMediaType()))
                    .build()
            }
            .build()
        val service = Retrofit.Builder()
            .baseUrl("http://localhost/")
            .client(client)
            .apply { photosApiConverterFactories().forEach { addConverterFactory(it) } }
            .build()
            .create(PhotosApiService::class.java)

        assertTrue(service.getTimelineSync().isSuccessful)
    }

    @Test
    fun `people endpoints decode protobuf responses`() = runBlocking {
        val listPayload = ListPeopleResponse.newBuilder()
            .addPeople(
                PersonInfo.newBuilder()
                    .setId("p1")
                    .setName("Ada")
                    .setPhotoCount(3)
                    .setFaceThumbId("cluster-1")
                    .addFaceClusterIds("cluster-1")
                    .build(),
            )
            .build()
            .toByteArray()
        val detailPayload = FullPersonMediaResponse.newBuilder()
            .setPerson(
                PersonInfo.newBuilder()
                    .setId("p1")
                    .setName("Ada")
                    .setPhotoCount(3)
                    .build(),
            )
            .build()
            .toByteArray()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val bytes = when (chain.request().url.encodedPath) {
                    "/api/people" -> listPayload
                    "/api/people/p1" -> detailPayload
                    else -> error("unexpected path ${chain.request().url.encodedPath}")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bytes.toResponseBody("application/x-protobuf".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val list = service.listPeople().body()
        val detail = service.getPersonMedia("p1").body()

        assertEquals("Ada", list?.peopleList?.single()?.name)
        assertEquals(listOf("cluster-1"), list?.peopleList?.single()?.faceClusterIdsList)
        assertEquals("Ada", detail?.person?.name)
    }

    @Test
    fun `people mutation requests encode as JSON`() = runBlocking {
        val bodies = mutableListOf<Pair<String, String>>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                bodies += "${chain.request().method} ${chain.request().url.encodedPath}" to buffer.readUtf8()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        service.updatePerson("p1", UpdatePersonRequestDto(name = PatchField.Value("Ada")))
        service.updatePerson("p1", UpdatePersonRequestDto(name = PatchField.SetNull))
        service.mergePerson("p1", MergePersonRequestDto(targetPersonId = "p2"))

        assertEquals(
            listOf(
                "PATCH /api/people/p1" to """{"name":"Ada"}""",
                "PATCH /api/people/p1" to """{"name":null}""",
                "POST /api/people/p1/merge" to """{"targetPersonId":"p2"}""",
            ),
            bodies,
        )
    }

    @Test
    fun `search endpoints route through scalars, proto, and json converters`() = runBlocking {
        val searchPayload = SearchResponse.newBuilder()
            .addItems(SimpleTimelineItem.newBuilder().setId("img1").setRatio(1.5f).build())
            .setSessionId("sess-1")
            .build()
            .toByteArray()
        val suggestionsPayload = SearchSuggestionsResponse.newBuilder()
            .addSuggestions(
                SearchSuggestion.newBuilder()
                    .setText("Ada")
                    .setSuggestionType(SuggestionType.PERSON)
                    .setId("p1")
                    .build(),
            )
            .build()
            .toByteArray()
        val paramsJson = """{"availableMonths":["2024-05-01"],"people":[["Ada","p1"]],"countries":[["NL","Netherlands"]]}"""
        val randomPlain = "beach sunset"

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val (contentType, bytes) = when (chain.request().url.encodedPath) {
                    "/api/search" -> "application/x-protobuf" to searchPayload
                    "/api/search/suggestions" -> "application/x-protobuf" to suggestionsPayload
                    "/api/search/params" -> "application/json" to paramsJson.toByteArray()
                    "/api/search/suggestions/random" -> "text/plain" to randomPlain.toByteArray()
                    else -> error("unexpected path ${chain.request().url.encodedPath}")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bytes.toResponseBody(contentType.toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val searchBody = service.search(query = "sunset").body()
        val suggestionsBody = service.getSearchSuggestions(query = "ad").body()
        val paramsBody = service.getSearchFilterRanges().body()
        val randomBody = service.getRandomSearchSuggestion().body()

        assertEquals(listOf("img1"), searchBody?.itemsList?.map { it.id })
        assertEquals("sess-1", searchBody?.sessionId)
        assertEquals("Ada", suggestionsBody?.suggestionsList?.single()?.text)
        assertEquals(listOf("2024-05-01"), paramsBody?.availableMonths)
        assertEquals(listOf(listOf("Ada", "p1")), paramsBody?.people)
        assertEquals(listOf(listOf("NL", "Netherlands")), paramsBody?.countries)
        assertEquals("beach sunset", randomBody)
    }

    @Test
    fun `geo photos endpoint decodes protobuf and sends default timestamps flag`() = runBlocking {
        val payload = MapPhotosResponse.newBuilder()
            .addItems(
                MapPhotoItem.newBuilder()
                    .setLatitude(52.37)
                    .setLongitude(4.91)
                    .setItem(
                        SimpleTimelineItem.newBuilder()
                            .setId("cloud-1")
                            .setIsVideo(false)
                            .setHasThumbnails(true)
                            .setSortTimestamp(1234L)
                            .build(),
                    )
                    .build(),
            )
            .build()
            .toByteArray()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                assertEquals("/api/photos/geo", chain.request().url.encodedPath)
                assertEquals("true", chain.request().url.queryParameter("includeTimestamps"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/x-protobuf".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val item = service.getGeoPhotos().body()?.itemsList?.single()

        assertEquals(52.37, item?.latitude ?: 0.0, 0.0)
        assertEquals(4.91, item?.longitude ?: 0.0, 0.0)
        assertEquals("cloud-1", item?.item?.id)
        assertEquals(true, item?.item?.hasThumbnails)
        assertEquals(1234L, item?.item?.sortTimestamp)
    }

    @Test
    fun `explore location details decodes as protobuf and routes colons in path`() = runBlocking {
        val payload = LocationDetailsResponse.newBuilder()
            .setLocation(VisitedLocation.newBuilder().setId("place:1").setName("Amsterdam").setCountryCode("NL"))
            .addItems(LocationMediaItem.newBuilder().setId("cloud-a").setRatio(1.5f))
            .build()
            .toByteArray()
        var seenPathSegment = ""
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                seenPathSegment = chain.request().url.pathSegments.last()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/x-protobuf".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val response = service.getLocationDetails("admin1:NL:Noord-Holland")

        assertEquals("admin1:NL:Noord-Holland", seenPathSegment)
        assertEquals("Amsterdam", response.body()?.location?.name)
        assertEquals("cloud-a", response.body()?.itemsList?.single()?.id)
    }

    @Test
    fun `explore json endpoints decode as json and encode repeated sort params`() = runBlocking {
        var limit: String? = null
        var offset: String? = null
        var sort: List<String?>? = null
        var includeTotal: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                val body = when (url.encodedPath) {
                    "/api/explore/locations" ->
                        """[{"id":"place:1","name":"Amsterdam","countryCode":"NL","countryName":"Netherlands","photoCount":2}]"""

                    "/api/explore/histograms" ->
                        """{"dayOfWeek":[{"day":1,"label":"Monday","count":2}],"weekOfYear":[],"hourOfDay":[{"hour":14,"count":9}]}"""

                    "/api/explore/table" -> {
                        limit = url.queryParameter("limit")
                        offset = url.queryParameter("offset")
                        sort = url.queryParameterValues("sort")
                        includeTotal = url.queryParameter("includeTotal")
                        """{"data":[{"id":"abc","takenAtLocal":"2025-03-04T05:06:07","ratio":1.5,"sortTimestamp":123,"timezoneOffsetMinutes":60}],"total":1,"limit":50,"offset":100}"""
                    }

                    else -> error("unexpected path ${url.encodedPath}")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val locations = service.getVisitedPlaces().body()
        val histograms = service.getExploreHistograms().body()
        val table = service.getExploreTable(
            limit = 50,
            offset = 100,
            sort = listOf("temperature:desc", "iso:asc"),
            includeTotal = false,
        ).body()

        assertEquals("Amsterdam", locations?.single()?.name)
        assertEquals(2L, locations?.single()?.photoCount)
        assertEquals(2L, histograms?.dayOfWeek?.single()?.count)
        assertEquals(9L, histograms?.hourOfDay?.single()?.count)
        assertEquals("50", limit)
        assertEquals("100", offset)
        assertEquals(listOf("temperature:desc", "iso:asc"), sort)
        assertEquals("false", includeTotal)
        assertEquals("abc", table?.data?.single()?.id)
        assertEquals(1.5f, table?.data?.single()?.ratio)
        assertEquals(123L, table?.data?.single()?.sortTimestamp)
    }

    @Test
    fun `daily card endpoints route through json converter`() = runBlocking {
        var seenDate: String? = null
        var seenValidateBody = ""
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                val body = when (url.encodedPath) {
                    "/api/daily-cards" -> {
                        seenDate = url.queryParameter("date")
                        """[{"id":7,"cardDate":"2026-12-30","cardType":"on_this_day","title":"1 year ago","subtitle":"Dec 30","thumbnailMediaItemId":"m1","payload":{"mediaItems":[{"id":"m1","ratio":1.5,"durationMs":null,"hasThumbnails":true,"isVideo":false,"width":3000,"height":2000,"usePanoramaViewer":false,"takenAtLocal":"2025-12-30T12:00:00"}]}}]"""
                    }

                    "/api/daily-cards/validate-media" -> {
                        val buffer = Buffer()
                        chain.request().body?.writeTo(buffer)
                        seenValidateBody = buffer.readUtf8()
                        """["m1"]"""
                    }

                    else -> error("unexpected path ${url.encodedPath}")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val service = createService(client)

        val cards = service.getDailyCards(date = "2026-12-30").body()
        val valid = service.validateDailyCardMedia(ValidateMediaRequestDto(listOf("m1", "m2"))).body()

        assertEquals("2026-12-30", seenDate)
        assertEquals(1, cards?.size)
        assertEquals(7, cards?.single()?.id)
        assertEquals("on_this_day", cards?.single()?.cardType)
        assertEquals("""{"mediaItemIds":["m1","m2"]}""", seenValidateBody)
        assertEquals(listOf("m1"), valid)
    }

    private fun createService(client: OkHttpClient): PhotosApiService = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .client(client)
        .apply { photosApiConverterFactories().forEach { addConverterFactory(it) } }
        .build()
        .create(PhotosApiService::class.java)
}
