package dev.ruurd.photos.di

import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.MergePersonRequestDto
import dev.ruurd.photos.core.network.dto.PatchField
import dev.ruurd.photos.core.network.dto.UpdatePersonRequestDto
import dev.ruurd.photos.core.network.proto.FullPersonMediaResponse
import dev.ruurd.photos.core.network.proto.ListPeopleResponse
import dev.ruurd.photos.core.network.proto.PersonInfo
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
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

    private fun createService(client: OkHttpClient): PhotosApiService = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .client(client)
        .apply { photosApiConverterFactories().forEach { addConverterFactory(it) } }
        .build()
        .create(PhotosApiService::class.java)
}
