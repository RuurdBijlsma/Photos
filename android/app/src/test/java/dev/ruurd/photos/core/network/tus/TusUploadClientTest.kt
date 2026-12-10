package dev.ruurd.photos.core.network.tus

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.network.UploadTicketSource
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Base64

class TusUploadClientTest {

    private class BytesSource(
        private val bytes: ByteArray,
        override val lengthBytes: Long = bytes.size.toLong(),
    ) : UploadSource {
        override fun openStream(offset: Long): InputStream = ByteArrayInputStream(bytes, offset.toInt(), bytes.size - offset.toInt())
    }

    private class FakeTickets : UploadTicketSource {
        var calls = 0
        var invalidations = 0

        override suspend fun current(): String {
            calls++
            return "ticket-$calls"
        }

        override suspend fun invalidate() {
            invalidations++
        }
    }

    private data class Recorded(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val contentType: String?,
        val body: ByteArray,
    )

    private data class Harness(
        val client: TusUploadClient,
        val requests: List<Recorded>,
        val tickets: FakeTickets,
    )

    private fun harness(
        serverUrl: String = "http://localhost:5272",
        chunkSizeBytes: Long = 5L * 1024L * 1024L,
        handler: (Recorded) -> Response,
    ): Harness {
        val recorded = mutableListOf<Recorded>()
        val tickets = FakeTickets()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val body = Buffer().also { buffer -> request.body?.writeTo(buffer) }.readByteArray()
                val entry = Recorded(
                    method = request.method,
                    url = request.url.toString(),
                    headers = request.headers.toMap(),
                    contentType = request.header("Content-Type") ?: request.body?.contentType()?.toString(),
                    body = body,
                )
                recorded += entry
                handler(entry)
            }
            .build()
        val client = TusUploadClient(
            client = okHttp,
            serverUrlProvider = { serverUrl },
            ticketProvider = tickets,
            chunkSizeBytes = chunkSizeBytes,
        )
        return Harness(client, recorded, tickets)
    }

    private fun entry(
        totalBytes: Long = 10L,
        tusUploadUrl: String? = null,
        bytesUploaded: Long = 0L,
    ) = UploadQueueEntity(
        mediaId = "local_1",
        localContentUri = "content://media/external/images/media/1",
        totalBytes = totalBytes,
        bytesUploaded = bytesUploaded,
        tusUploadUrl = tusUploadUrl,
    )

    private fun file(bytes: ByteArray) = UploadFile(
        filename = "photo.jpg",
        mimeType = "image/jpeg",
        source = BytesSource(bytes),
    )

    private fun decodeMetadata(value: String): Map<String, String> = value
        .split(',')
        .associate { pair ->
            val parts = pair.trim().split(' ')
            parts[0] to String(Base64.getDecoder().decode(parts[1]), Charsets.UTF_8)
        }

    private fun Recorded.metadata(): Map<String, String> = decodeMetadata(headers.getValue("Upload-Metadata"))

    private fun request(
        method: String,
        code: Int,
        headerMap: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
    ): Response = Response.Builder()
        .request(Request.Builder().url("http://localhost:5272/api/files").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("status $code")
        .apply { headerMap.forEach { (name, value) -> header(name, value) } }
        .body(body.toResponseBody(null))
        .build()

    @Test
    fun `creates an upload and patches the bytes in one chunk`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }
        val progress = mutableListOf<TusProgress>()

        val result = harness.client.upload(entry(), file(bytes)) { progress += it }

        assertTrue(result is TusUploadResult.Completed)
        assertEquals("http://localhost:5272/api/files/upload-1", (result as TusUploadResult.Completed).tusUploadUrl)

        val post = harness.requests.single { it.method == "POST" }
        assertEquals("http://localhost:5272/api/files", post.url)
        assertEquals("1.0.0", post.headers["Tus-Resumable"])
        assertEquals("10", post.headers["Upload-Length"])
        assertEquals(
            mapOf("filename" to "photo.jpg", "filetype" to "image/jpeg", "jwt" to "ticket-1"),
            post.metadata(),
        )

        val patch = harness.requests.single { it.method == "PATCH" }
        assertEquals("http://localhost:5272/api/files/upload-1", patch.url)
        assertEquals("application/offset+octet-stream", patch.contentType)
        assertEquals("0", patch.headers["Upload-Offset"])
        assertArrayEquals(bytes, patch.body)

        assertEquals(listOf(0L, 10L), progress.map { it.bytesUploaded })
        assertEquals(listOf("http://localhost:5272/api/files/upload-1", "http://localhost:5272/api/files/upload-1"), progress.map { it.tusUploadUrl })
    }

    @Test
    fun `location variants are persisted for the following patch`() = runTest {
        val cases = mapOf(
            "https://cdn.example.com/files/abc" to "https://cdn.example.com/files/abc",
            "/uploads/abc" to "http://example.com/sub/uploads/abc",
            "/sub/api/files/abc" to "http://example.com/sub/api/files/abc",
            "abc" to "http://example.com/sub/api/files/abc",
        )

        for ((location, expected) in cases) {
            val harness = harness(serverUrl = "http://example.com/sub") { recorded ->
                when (recorded.method) {
                    "POST" -> request("POST", 201, mapOf("Location" to location))
                    "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "1"))
                    else -> request(recorded.method, 405)
                }
            }

            val result = harness.client.upload(entry(totalBytes = 1), file(byteArrayOf(7)))

            assertEquals(expected, (result as TusUploadResult.Completed).tusUploadUrl)
            assertEquals(expected, harness.requests.single { it.method == "PATCH" }.url)
        }
    }

    @Test
    fun `head resumes from the server offset`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "4", "Upload-Length" to "10"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(
            entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1", bytesUploaded = 4L),
            file(bytes),
        )

        assertTrue(result is TusUploadResult.Completed)
        assertTrue(harness.requests.none { it.method == "POST" })
        val patch = harness.requests.single { it.method == "PATCH" }
        assertEquals("4", patch.headers["Upload-Offset"])
        assertArrayEquals(bytes.copyOfRange(4, 10), patch.body)
    }

    @Test
    fun `head mismatched upload length recreates the session`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "4", "Upload-Length" to "999"))
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-2"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(
            entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1", bytesUploaded = 4L),
            file(bytes),
        )

        assertEquals("http://localhost:5272/api/files/upload-2", (result as TusUploadResult.Completed).tusUploadUrl)
        assertEquals(listOf("HEAD", "POST", "PATCH"), harness.requests.map { it.method })
        assertEquals("0", harness.requests.single { it.method == "PATCH" }.headers["Upload-Offset"])
    }

    @Test
    fun `head at the total length treats the upload as complete`() = runTest {
        val harness = harness { recorded -> request(recorded.method, 200, mapOf("Upload-Offset" to "10")) }

        val result = harness.client.upload(
            entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1"),
            file(ByteArray(10)),
        )

        assertEquals("http://localhost:5272/api/files/upload-1", (result as TusUploadResult.Completed).tusUploadUrl)
        assertEquals(1, harness.requests.size)
        assertEquals("HEAD", harness.requests.single().method)
    }

    @Test
    fun `head offset beyond the total length recreates the session`() = runTest {
        val harness = harness { recorded ->
            when (recorded.method) {
                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "99"))
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-2"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(
            entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1"),
            file(ByteArray(10)),
        )

        assertEquals("http://localhost:5272/api/files/upload-2", (result as TusUploadResult.Completed).tusUploadUrl)
        assertEquals(listOf("HEAD", "POST", "PATCH"), harness.requests.map { it.method })
    }

    @Test
    fun `head 404 or 410 recreates the session`() = runTest {
        for (code in listOf(404, 410)) {
            val harness = harness { recorded ->
                when (recorded.method) {
                    "HEAD" -> request("HEAD", code)
                    "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-2"))
                    "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                    else -> request(recorded.method, 405)
                }
            }

            val result = harness.client.upload(
                entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1"),
                file(ByteArray(10)),
            )

            assertTrue(result is TusUploadResult.Completed)
            assertEquals(listOf("HEAD", "POST", "PATCH"), harness.requests.map { it.method })
        }
    }

    @Test
    fun `patch 410 recreates the session and uploads from zero`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "4", "Upload-Length" to "10"))

                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-2"))

                "PATCH" -> if (recorded.url.endsWith("upload-1")) {
                    request("PATCH", 410)
                } else {
                    request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                }

                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(
            entry(tusUploadUrl = "http://localhost:5272/api/files/upload-1", bytesUploaded = 4L),
            file(bytes),
        )

        assertTrue(result is TusUploadResult.Completed)
        assertEquals("HEAD", harness.requests.first().method)
        assertEquals(2, harness.requests.count { it.method == "PATCH" })
        assertEquals("0", harness.requests.last().headers["Upload-Offset"])
        assertArrayEquals(bytes, harness.requests.last().body)
    }

    @Test
    fun `patch returning non-advancing or out-of-range offset fails`() = runTest {
        for (badOffset in listOf("0", "99")) {
            val harness = harness { recorded ->
                when (recorded.method) {
                    "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                    "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to badOffset))
                    else -> request(recorded.method, 405)
                }
            }

            val error = runCatching { harness.client.upload(entry(totalBytes = 10), file(ByteArray(10))) }
                .exceptionOrNull()

            assertTrue("offset $badOffset", error is TusUploadException)
            assertNull((error as TusUploadException).httpCode.takeIf { it != 204 })
        }
    }

    @Test
    fun `patch conflict resyncs the offset with head`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        var patchCalls = 0
        val harness = harness(chunkSizeBytes = 4) { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))

                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "8"))

                "PATCH" -> {
                    patchCalls++
                    if (patchCalls == 1) {
                        request("PATCH", 409)
                    } else {
                        request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                    }
                }

                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(entry(totalBytes = 10), file(bytes))

        assertTrue(result is TusUploadResult.Completed)
        val patches = harness.requests.filter { it.method == "PATCH" }
        assertEquals(2, patches.size)
        assertEquals("8", patches.last().headers["Upload-Offset"])
        assertArrayEquals(bytes.copyOfRange(8, 10), patches.last().body)
    }

    @Test
    fun `repeated patch conflicts stop retrying after the limit`() = runTest {
        val harness = harness(chunkSizeBytes = 4) { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                "HEAD" -> request("HEAD", 200, mapOf("Upload-Offset" to "0"))
                "PATCH" -> request("PATCH", 409)
                else -> request(recorded.method, 405)
            }
        }

        val error = runCatching { harness.client.upload(entry(totalBytes = 10), file(ByteArray(10))) }
            .exceptionOrNull()

        assertTrue(error is TusUploadException)
        assertEquals(409, (error as TusUploadException).httpCode)
        assertEquals(3, harness.requests.count { it.method == "PATCH" })
    }

    @Test
    fun `expired ticket is refreshed once and the create retried`() = runTest {
        var posts = 0
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> {
                    posts++
                    if (posts == 1) {
                        request("POST", 400)
                    } else {
                        request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                    }
                }

                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))

                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(entry(), file(ByteArray(10)))

        assertTrue(result is TusUploadResult.Completed)
        assertEquals(1, harness.tickets.invalidations)
        val postsSeen = harness.requests.filter { it.method == "POST" }
        assertEquals(2, postsSeen.size)
        assertEquals("ticket-1", postsSeen[0].metadata()["jwt"])
        assertEquals("ticket-2", postsSeen[1].metadata()["jwt"])
    }

    @Test
    fun `a second create rejection is not retried forever`() = runTest {
        val harness = harness { recorded -> request(recorded.method, 422) }

        val error = runCatching { harness.client.upload(entry(), file(ByteArray(10))) }.exceptionOrNull()

        assertEquals(422, (error as TusUploadException).httpCode)
        assertEquals(1, harness.tickets.invalidations)
        assertEquals(2, harness.requests.size)
    }

    @Test
    fun `multi chunk upload splits at five megabytes`() = runTest {
        val bytes = ByteArray(FIVE_MB + 1024) { (it % 251).toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))

                "PATCH" -> request(
                    "PATCH",
                    204,
                    mapOf("Upload-Offset" to (recorded.headers.getValue("Upload-Offset").toLong() + recorded.body.size).toString()),
                )

                else -> request(recorded.method, 405)
            }
        }

        val result = harness.client.upload(entry(totalBytes = bytes.size.toLong()), file(bytes))

        assertTrue(result is TusUploadResult.Completed)
        val patches = harness.requests.filter { it.method == "PATCH" }
        assertEquals(listOf("0", FIVE_MB.toString()), patches.map { it.headers["Upload-Offset"] })
        assertEquals(listOf(FIVE_MB, 1024), patches.map { it.body.size })
        assertArrayEquals(bytes, patches.flatMap { it.body.toList() }.toByteArray())
    }

    @Test
    fun `a chunk request body replays the same range when retried`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness(chunkSizeBytes = 4) { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))

                "PATCH" -> request(
                    "PATCH",
                    204,
                    mapOf("Upload-Offset" to (recorded.headers.getValue("Upload-Offset").toLong() + recorded.body.size).toString()),
                )

                else -> request(recorded.method, 405)
            }
        }

        harness.client.upload(entry(totalBytes = 10), file(bytes))

        val secondChunk = harness.requests.filter { it.method == "PATCH" }[1]
        assertEquals("4", secondChunk.headers["Upload-Offset"])
        assertArrayEquals(bytes.copyOfRange(4, 8), secondChunk.body)
    }

    @Test
    fun `zero byte files are skipped without touching the server`() = runTest {
        val harness = harness { recorded -> request(recorded.method, 500) }

        val result = harness.client.upload(entry(totalBytes = 0), file(ByteArray(0)))

        assertEquals(TusUploadResult.Empty, result)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun `zero byte descriptor wins over a stale queue total`() = runTest {
        val harness = harness { recorded -> request(recorded.method, 500) }

        val result = harness.client.upload(entry(totalBytes = 999L), file(ByteArray(0)))

        assertEquals(TusUploadResult.Empty, result)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun `unknown descriptor length falls back to queue total`() = runTest {
        val bytes = ByteArray(10) { it.toByte() }
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }
        val uploadFile = UploadFile(
            filename = "photo.jpg",
            mimeType = "image/jpeg",
            source = BytesSource(bytes, lengthBytes = -1L),
        )

        val result = harness.client.upload(entry(totalBytes = 10L), uploadFile)

        assertTrue(result is TusUploadResult.Completed)
        assertEquals("10", harness.requests.single { it.method == "POST" }.headers["Upload-Length"])
    }

    @Test
    fun `descriptor length wins over a stale queue total`() = runTest {
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "10"))
                else -> request(recorded.method, 405)
            }
        }

        harness.client.upload(entry(totalBytes = 999L), file(ByteArray(10)))

        assertEquals("10", harness.requests.single { it.method == "POST" }.headers["Upload-Length"])
    }

    @Test
    fun `filetype is omitted when the provider has no mime type`() = runTest {
        val harness = harness { recorded ->
            when (recorded.method) {
                "POST" -> request("POST", 201, mapOf("Location" to "/api/files/upload-1"))
                "PATCH" -> request("PATCH", 204, mapOf("Upload-Offset" to "1"))
                else -> request(recorded.method, 405)
            }
        }

        harness.client.upload(entry(totalBytes = 1), UploadFile("photo.jpg", null, BytesSource(byteArrayOf(1))))

        val metadata = harness.requests.single { it.method == "POST" }.metadata()
        assertEquals(mapOf("filename" to "photo.jpg", "jwt" to "ticket-1"), metadata)
    }

    private companion object {
        const val FIVE_MB = 5 * 1024 * 1024
    }
}
