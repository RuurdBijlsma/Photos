package dev.ruurd.photos.core.network.api

import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.dto.MediaItemWithAlbumsDto
import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemResponseDto
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Authenticated Retrofit endpoints. Note that `/api/auth/refresh` and `/api/auth/logout` are
 * called directly via dedicated short-timeout OkHttp clients in `AuthAuthenticator` and
 * `AuthRepositoryImpl` (to avoid recursive 401 loops and offline sign-out hangs).
 */
interface PhotosApiService {

    @Headers("Content-Type: application/json")
    @POST("api/auth/login")
    suspend fun login(
        @Body request: RequestBody,
    ): Response<ResponseBody>

    @GET("api/auth/me")
    suspend fun getMe(): Response<ResponseBody>

    @GET("api/timeline/sync")
    suspend fun getTimelineSync(
        @Query("since") since: Long? = null,
    ): Response<TimelineSyncResponse>

    @GET("api/photos/{cloudId}/item")
    suspend fun getMediaItem(
        @Path("cloudId") cloudId: String,
    ): Response<MediaItemWithAlbumsDto>

    /** Partial update; an orientation change answers with the item's new `cloudId`. */
    @Headers("Content-Type: application/json")
    @PUT("api/photos/{cloudId}/item")
    suspend fun updateMediaItem(
        @Path("cloudId") cloudId: String,
        @Body request: UpdateMediaItemRequestDto,
    ): Response<UpdateMediaItemResponseDto>

    @POST("api/photos/{cloudId}/reprocess")
    suspend fun reprocessMediaItem(
        @Path("cloudId") cloudId: String,
    ): Response<Unit>

    /** Retrofit's `@DELETE` forbids a body, so the delete goes through `@HTTP`. */
    @Headers("Content-Type: application/json")
    @HTTP(method = "DELETE", path = "api/trash/soft-delete", hasBody = true)
    suspend fun softDeleteMedia(
        @Body request: TrashBatchRequestDto,
    ): Response<Unit>

    @Headers("Content-Type: application/json")
    @POST("api/trash/restore")
    suspend fun restoreMedia(
        @Body request: TrashBatchRequestDto,
    ): Response<Unit>

    @Headers("Content-Type: application/json")
    @POST("api/upload/check-hashes")
    suspend fun checkHashes(
        @Body request: CheckHashesRequestDto,
    ): Response<CheckHashesResponseDto>

    /**
     * The upload ticket is a JSON string literal, so it stays a raw body: `ScalarsConverterFactory`
     * runs first and would hand back the value with its surrounding quotes.
     */
    @GET("api/upload/jwt")
    suspend fun getUploadJwt(): Response<ResponseBody>
}
