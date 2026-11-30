package dev.ruurd.photos.core.network

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.network.api.PhotosApiService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * The upload ticket TUS embeds in `Upload-Metadata`. Split from [UploadTicketProvider] so the TUS
 * client can be tested without a Retrofit service.
 */
interface UploadTicketSource {
    suspend fun current(): String

    /** Drops the cached ticket after the server rejected it. */
    suspend fun invalidate()
}

/**
 * Fetches the upload JWT from `GET /api/upload/jwt` and caches it for less than the server's
 * five-minute expiry, so a batch of uploads does not pay for a token round-trip each. TUS only
 * checks the ticket when the upload is created, so [invalidate] is called when that is rejected.
 */
class UploadTicketProvider(
    private val apiService: PhotosApiService,
    private val dispatchers: AppDispatchers,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : UploadTicketSource {
    private val mutex = Mutex()

    private var ticket: String? = null
    private var fetchedAtMs = 0L

    override suspend fun current(): String = mutex.withLock {
        val cached = ticket
        if (cached != null && nowMs() - fetchedAtMs < TTL_MS) return cached
        fetch()
    }

    override suspend fun invalidate() = mutex.withLock {
        ticket = null
        fetchedAtMs = 0L
    }

    private suspend fun fetch(): String = withContext(dispatchers.io) {
        val response = apiService.getUploadJwt()
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            throw IOException("Upload ticket request failed: HTTP ${response.code()}")
        }
        // A JSON string literal; decoding strips the quotes the scalars converter would keep.
        val value = json.decodeFromString<String>(body.use { it.string() })
        ticket = value
        fetchedAtMs = nowMs()
        value
    }

    private companion object {
        /** Comfortably inside the server's five minutes so the ticket is fresh at upload creation. */
        const val TTL_MS = 150_000L
        val json = Json { ignoreUnknownKeys = true }
    }
}
