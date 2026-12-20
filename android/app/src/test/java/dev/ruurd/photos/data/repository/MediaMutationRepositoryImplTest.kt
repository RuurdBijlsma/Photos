package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.testing.StubPhotosApiService
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class MediaMutationRepositoryImplTest {

    private fun errorResponse(code: Int, body: String): Response<Unit> = Response.error(code, body.toResponseBody("application/json".toMediaType()))

    @Test
    fun `hardDelete chunks at 500 and confirms each successful chunk after its request`() = runTest {
        val events = mutableListOf<String>()
        val requests = mutableListOf<List<String>>()
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> {
                requests += request.ids
                events += "request:${request.ids.size}"
                return Response.success(Unit)
            }
        }
        val repository = MediaMutationRepositoryImpl(api)
        val ids = (1..1200).map { "id$it" }
        val confirmed = mutableListOf<List<String>>()

        val result = repository.hardDelete(ids) { chunk ->
            confirmed += chunk
            events += "confirmed:${chunk.size}"
        }

        assertTrue(result.isSuccess)
        assertEquals(listOf(500, 500, 200), requests.map { it.size })
        assertEquals(requests, confirmed)
        assertEquals(ids, confirmed.flatten())
        assertEquals(
            listOf(
                "request:500",
                "confirmed:500",
                "request:500",
                "confirmed:500",
                "request:200",
                "confirmed:200",
            ),
            events,
        )
    }

    @Test
    fun `hardDelete keeps earlier confirmations and stops when a later chunk returns 403`() = runTest {
        val requests = mutableListOf<List<String>>()
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> {
                requests += request.ids
                return if (requests.size == 1) {
                    Response.success(Unit)
                } else {
                    errorResponse(403, """{"error":"File deletion not permitted."}""")
                }
            }
        }
        val repository = MediaMutationRepositoryImpl(api)
        val ids = (1..1001).map { "id$it" }
        val confirmed = mutableListOf<List<String>>()

        val result = repository.hardDelete(ids) { confirmed += it }

        val failure = result.exceptionOrNull() as MutationException
        assertEquals(403, failure.httpCode)
        assertEquals("File deletion not permitted.", failure.message)
        assertEquals(listOf(500, 500), requests.map { it.size })
        assertEquals(listOf(ids.take(500)), confirmed)
    }

    @Test
    fun `hardDelete parses a 400 error body without confirming the chunk`() = runTest {
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = errorResponse(
                400,
                """{"error":"One or more requested media items are not soft-deleted, do not exist, or do not belong to you."}""",
            )
        }
        val repository = MediaMutationRepositoryImpl(api)
        var confirmations = 0

        val result = repository.hardDelete(listOf("c1")) { confirmations++ }

        val failure = result.exceptionOrNull() as MutationException
        assertEquals(400, failure.httpCode)
        assertEquals(
            "One or more requested media items are not soft-deleted, do not exist, or do not belong to you.",
            failure.message,
        )
        assertEquals(0, confirmations)
    }

    @Test
    fun `hardDelete with empty ids succeeds without a request`() = runTest {
        var calls = 0
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> {
                calls++
                return Response.success(Unit)
            }
        }

        val result = MediaMutationRepositoryImpl(api).hardDelete(emptyList())

        assertTrue(result.isSuccess)
        assertEquals(0, calls)
    }

    @Test
    fun `hardDelete falls back to the HTTP status when the error body is not JSON`() = runTest {
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = errorResponse(403, "")
        }

        val failure = MediaMutationRepositoryImpl(api)
            .hardDelete(listOf("c1"))
            .exceptionOrNull() as MutationException

        assertEquals(403, failure.httpCode)
        assertEquals("HTTP 403", failure.message)
    }

    @Test
    fun `hardDelete does not swallow exceptions thrown by onChunkConfirmed`() = runTest {
        val api = object : StubPhotosApiService() {
            override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)
        }
        val repository = MediaMutationRepositoryImpl(api)
        var caught: IllegalStateException? = null

        try {
            repository.hardDelete(listOf("c1")) {
                throw IllegalStateException("evict failed")
            }
        } catch (e: IllegalStateException) {
            caught = e
        }

        assertEquals("evict failed", caught?.message)
    }
}
