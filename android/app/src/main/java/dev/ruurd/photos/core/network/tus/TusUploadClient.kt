package dev.ruurd.photos.core.network.tus

import dev.ruurd.photos.core.database.entity.UploadQueueEntity
import dev.ruurd.photos.core.network.UploadTicketSource
import dev.ruurd.photos.core.network.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.util.Base64

/**
 * Read access to the local bytes being uploaded. [openStream] must start at [offset] and be
 * re-openable, so an OkHttp retry or an `AuthAuthenticator` 401 refresh can replay a chunk.
 */
interface UploadSource {
    /** Exact length of the opened file, or a negative value when the provider cannot tell. */
    val lengthBytes: Long

    fun openStream(offset: Long): InputStream
}

/** What TUS needs to announce a file: `Upload-Metadata` plus the bytes themselves. */
data class UploadFile(
    val filename: String,
    val mimeType: String?,
    val source: UploadSource,
)

data class TusProgress(
    val tusUploadUrl: String,
    val bytesUploaded: Long,
    val totalBytes: Long,
)

sealed interface TusUploadResult {
    data class Completed(val tusUploadUrl: String, val totalBytes: Long) : TusUploadResult

    /** Nothing to send; the queue row can be dropped instead of retried. */
    data object Empty : TusUploadResult
}

/** [httpCode] is null for IO or protocol failures, so callers can classify retryable errors. */
class TusUploadException(
    message: String,
    val httpCode: Int? = null,
    cause: Throwable? = null,
) : IOException(message, cause)

interface TusUploader {
    suspend fun upload(
        entry: UploadQueueEntity,
        file: UploadFile,
        onProgress: suspend (TusProgress) -> Unit = {},
    ): TusUploadResult
}

/**
 * Minimal TUS 1.0.0 client (create, `HEAD` resume, `PATCH` chunks) for the server's `fileloft`
 * endpoints. Progress is reported per acknowledged chunk so the caller can persist the offset and
 * resume after the process is killed.
 */
class TusUploadClient(
    private val client: OkHttpClient,
    private val serverUrlProvider: () -> String,
    private val ticketProvider: UploadTicketSource,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_BYTES,
) : TusUploader {

    override suspend fun upload(
        entry: UploadQueueEntity,
        file: UploadFile,
        onProgress: suspend (TusProgress) -> Unit,
    ): TusUploadResult {
        // The descriptor is authoritative (including 0 bytes); fall back only when unknown (< 0).
        val totalBytes = file.source.lengthBytes.takeIf { it >= 0L } ?: entry.totalBytes
        if (totalBytes <= 0L) return TusUploadResult.Empty

        var uploadUrl = entry.tusUploadUrl
        var offset = entry.bytesUploaded
        var restarts = 0

        while (true) {
            if (uploadUrl != null) {
                when (val head = resumeOffset(uploadUrl, totalBytes)) {
                    Head.Complete -> return TusUploadResult.Completed(uploadUrl, totalBytes)

                    Head.Expired -> {
                        uploadUrl = null
                        offset = 0L
                    }

                    is Head.Offset -> offset = head.offset
                }
            }

            if (uploadUrl == null) {
                if (restarts > MAX_RESTARTS) {
                    throw TusUploadException("TUS upload session kept expiring", HTTP_GONE)
                }
                uploadUrl = createUpload(file, totalBytes)
                offset = 0L
                onProgress(TusProgress(uploadUrl, 0L, totalBytes))
            }

            when (val patch = uploadChunks(uploadUrl, offset, totalBytes, file.source, onProgress)) {
                Patch.Done -> return TusUploadResult.Completed(uploadUrl, totalBytes)

                Patch.Expired -> {
                    // Uploads live 72h server-side; a restart must create a fresh session.
                    uploadUrl = null
                    offset = 0L
                    restarts++
                }
            }
        }
    }

    private sealed interface Head {
        data class Offset(val offset: Long) : Head
        data object Complete : Head
        data object Expired : Head
    }

    private enum class Patch { Done, Expired }

    private suspend fun resumeOffset(url: String, totalBytes: Long): Head {
        val request = Request.Builder()
            .url(url)
            .head()
            .header(HEADER_TUS_RESUMABLE, TUS_VERSION)
            .build()
        client.newCall(request).await().use { response ->
            if (response.code == HTTP_GONE || response.code == HTTP_NOT_FOUND) return Head.Expired
            if (!response.isSuccessful) {
                throw TusUploadException("TUS HEAD failed: HTTP ${response.code}", response.code)
            }
            val serverLength = response.header(HEADER_UPLOAD_LENGTH)?.toLongOrNull()
            if (serverLength != null && serverLength != totalBytes) return Head.Expired
            val offset = response.header(HEADER_UPLOAD_OFFSET)?.toLongOrNull()
                ?: throw TusUploadException("TUS HEAD returned no Upload-Offset")
            return when {
                // fileloft can finish while our last PATCH timed out.
                offset == totalBytes -> Head.Complete

                offset > totalBytes -> Head.Expired

                else -> Head.Offset(offset)
            }
        }
    }

    private suspend fun createUpload(file: UploadFile, totalBytes: Long): String {
        val createUrl = "${serverUrlProvider().trimEnd('/')}/api/files"
        var ticketRefreshed = false

        while (true) {
            val request = Request.Builder()
                .url(createUrl)
                .header(HEADER_TUS_RESUMABLE, TUS_VERSION)
                .header(HEADER_UPLOAD_LENGTH, totalBytes.toString())
                .header(HEADER_UPLOAD_METADATA, uploadMetadata(file, ticketProvider.current()))
                .post(EMPTY_BODY)
                .build()

            client.newCall(request).await().use { response ->
                if (response.isSuccessful) {
                    return resolveLocation(createUrl, response.header(HEADER_LOCATION))
                }
                // An expired upload JWT comes back as InvalidMetadata (400/422), never 401/403.
                if (!ticketRefreshed && response.code in TICKET_REJECTED_CODES) {
                    ticketRefreshed = true
                    ticketProvider.invalidate()
                } else {
                    throw TusUploadException(
                        "TUS create failed: HTTP ${response.code}",
                        response.code,
                    )
                }
            }
        }
    }

    private suspend fun uploadChunks(
        url: String,
        startOffset: Long,
        totalBytes: Long,
        source: UploadSource,
        onProgress: suspend (TusProgress) -> Unit,
    ): Patch {
        var offset = startOffset
        var conflictRetries = 0

        while (offset < totalBytes) {
            currentCoroutineContext().ensureActive()
            val length = minOf(chunkSizeBytes, totalBytes - offset)
            val request = Request.Builder()
                .url(url)
                .header(HEADER_TUS_RESUMABLE, TUS_VERSION)
                .header(HEADER_UPLOAD_OFFSET, offset.toString())
                .patch(ChunkRequestBody(source, offset, length))
                .build()

            client.newCall(request).await().use { response ->
                when {
                    response.isSuccessful -> {
                        conflictRetries = 0
                        val nextOffset = response.header(HEADER_UPLOAD_OFFSET)?.toLongOrNull()
                            ?: (offset + length)
                        if (nextOffset <= offset || nextOffset > totalBytes) {
                            throw TusUploadException(
                                "TUS PATCH returned invalid Upload-Offset $nextOffset (was $offset / $totalBytes)",
                                response.code,
                            )
                        }
                        offset = nextOffset
                        onProgress(TusProgress(url, offset, totalBytes))
                    }

                    response.code == HTTP_GONE || response.code == HTTP_NOT_FOUND ->
                        return Patch.Expired

                    // Someone else advanced the session, or our offset went stale.
                    response.code == HTTP_CONFLICT || response.code == HTTP_PRECONDITION_FAILED -> {
                        conflictRetries++
                        if (conflictRetries >= MAX_CONFLICT_RETRIES) {
                            throw TusUploadException(
                                "TUS PATCH kept conflicting at offset $offset",
                                response.code,
                            )
                        }
                        when (val head = resumeOffset(url, totalBytes)) {
                            Head.Complete -> return Patch.Done
                            Head.Expired -> return Patch.Expired
                            is Head.Offset -> offset = head.offset
                        }
                    }

                    else -> throw TusUploadException(
                        "TUS PATCH failed: HTTP ${response.code}",
                        response.code,
                    )
                }
            }
        }
        return Patch.Done
    }

    /** Keeps a reverse proxy's base path, which `HttpUrl.resolve()` would drop. */
    private fun resolveLocation(createUrl: String, location: String?): String {
        val value = location?.takeIf { it.isNotBlank() }
            ?: throw TusUploadException("TUS create returned no Location header")
        val base = serverUrlProvider().trimEnd('/')
        return when {
            value.startsWith("http://", ignoreCase = true) ||
                value.startsWith("https://", ignoreCase = true) -> value

            value.startsWith("/") -> {
                val baseHttpUrl = base.toHttpUrlOrNull()
                val basePath = baseHttpUrl?.encodedPath?.trimEnd('/').orEmpty()
                if (baseHttpUrl != null &&
                    basePath.isNotEmpty() &&
                    (value == basePath || value.startsWith("$basePath/"))
                ) {
                    val portSuffix = if (baseHttpUrl.port != HttpUrl.defaultPort(baseHttpUrl.scheme)) {
                        ":${baseHttpUrl.port}"
                    } else {
                        ""
                    }
                    "${baseHttpUrl.scheme}://${baseHttpUrl.host}$portSuffix$value"
                } else {
                    base + value
                }
            }

            else -> createUrl.trimEnd('/') + "/" + value
        }
    }

    private fun uploadMetadata(file: UploadFile, ticket: String): String = buildList {
        add("filename" to file.filename)
        file.mimeType?.takeIf { it.isNotBlank() }?.let { add("filetype" to it) }
        add("jwt" to ticket)
        // isTakeout stays unset: these are personal uploads, not Google Takeout ZIPs.
    }.joinToString(",") { (key, value) -> "$key ${value.base64()}" }

    private fun String.base64(): String = Base64.getEncoder().encodeToString(toByteArray(Charsets.UTF_8))

    private class ChunkRequestBody(
        private val source: UploadSource,
        private val offset: Long,
        private val length: Long,
    ) : RequestBody() {

        override fun contentType(): MediaType = OCTET_STREAM

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            // Seek inside writeTo, so a retry of this request replays the same range.
            var remaining = length
            source.openStream(offset).use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (remaining > 0L) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    remaining -= read
                }
            }
            if (remaining > 0L) {
                throw IOException("Upload source ended $remaining bytes early")
            }
        }
    }

    private companion object {
        const val TUS_VERSION = "1.0.0"
        const val DEFAULT_CHUNK_BYTES = 5L * 1024L * 1024L
        const val COPY_BUFFER_BYTES = 64 * 1024
        const val MAX_RESTARTS = 2
        const val MAX_CONFLICT_RETRIES = 3

        const val HEADER_TUS_RESUMABLE = "Tus-Resumable"
        const val HEADER_UPLOAD_LENGTH = "Upload-Length"
        const val HEADER_UPLOAD_OFFSET = "Upload-Offset"
        const val HEADER_UPLOAD_METADATA = "Upload-Metadata"
        const val HEADER_LOCATION = "Location"

        const val HTTP_NOT_FOUND = 404
        const val HTTP_CONFLICT = 409
        const val HTTP_GONE = 410
        const val HTTP_PRECONDITION_FAILED = 412

        val TICKET_REJECTED_CODES = setOf(400, 401, 403, 422)
        val OCTET_STREAM = "application/offset+octet-stream".toMediaType()
        val EMPTY_BODY = ByteArray(0).toRequestBody(null)
    }
}
