package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.domain.repository.MediaMutationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import retrofit2.Response
import java.io.IOException

class MediaMutationRepositoryImpl(
    private val apiService: PhotosApiService,
) : MediaMutationRepository {

    override suspend fun updateItem(
        cloudId: String,
        request: UpdateMediaItemRequestDto,
    ): Result<String> = try {
        val response = apiService.updateMediaItem(cloudId, request)
        val body = response.body()
        if (response.isSuccessful && body != null && body.mediaItemId.isNotBlank()) {
            Result.success(body.mediaItemId)
        } else {
            val errorBody = response.errorBody()?.string()
            val parsedMessage = parseErrorMessage(errorBody) ?: "HTTP ${response.code()}"
            Result.failure(MutationException(parsedMessage, httpCode = response.code()))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun reprocess(cloudId: String): Result<Unit> = try {
        val response = apiService.reprocessMediaItem(cloudId)
        if (response.isSuccessful) {
            Result.success(Unit)
        } else {
            val errorBody = response.errorBody()?.string()
            val parsedMessage = parseErrorMessage(errorBody) ?: "HTTP ${response.code()}"
            Result.failure(MutationException(parsedMessage, httpCode = response.code()))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(e)
    }

    override suspend fun softDelete(cloudIds: List<String>): Result<Unit> = trashBatch(
        cloudIds = cloudIds,
        call = apiService::softDeleteMedia,
    )

    override suspend fun restore(cloudIds: List<String>): Result<Unit> = trashBatch(
        cloudIds = cloudIds,
        call = apiService::restoreMedia,
    )

    override suspend fun hardDelete(
        cloudIds: List<String>,
        onChunkConfirmed: suspend (List<String>) -> Unit,
    ): Result<Unit> = trashBatch(
        cloudIds = cloudIds,
        call = apiService::hardDeleteMedia,
        onChunkConfirmed = onChunkConfirmed,
    )

    private suspend fun trashBatch(
        cloudIds: List<String>,
        call: suspend (TrashBatchRequestDto) -> Response<Unit>,
        onChunkConfirmed: suspend (List<String>) -> Unit = {},
    ): Result<Unit> {
        if (cloudIds.isEmpty()) return Result.success(Unit)
        // The server applies the batch in one statement; chunking only bounds the body size.
        for (chunk in cloudIds.chunked(TRASH_BATCH_SIZE)) {
            val failure = try {
                val response = call(TrashBatchRequestDto(chunk))
                if (!response.isSuccessful) {
                    val parsedMessage = parseErrorMessage(response.errorBody()?.string())
                        ?: "HTTP ${response.code()}"
                    MutationException(parsedMessage, httpCode = response.code())
                } else {
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            if (failure != null) return Result.failure(failure)
            onChunkConfirmed(chunk)
        }
        return Result.success(Unit)
    }

    private companion object {
        /** Bounds the JSON body of a large multi-select or "Free up space" batch. */
        const val TRASH_BATCH_SIZE = 500

        val errorJson = Json { ignoreUnknownKeys = true }

        fun parseErrorMessage(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return runCatching {
                errorJson.decodeFromString<ErrorPayload>(trimmed).error?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }
}

@Serializable
private data class ErrorPayload(
    val error: String? = null,
)

class MutationException(
    message: String,
    val httpCode: Int? = null,
) : Exception(message)
