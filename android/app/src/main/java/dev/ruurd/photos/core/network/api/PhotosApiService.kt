package dev.ruurd.photos.core.network.api

import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.network.dto.AddCollaboratorRequestDto
import dev.ruurd.photos.core.network.dto.AddMediaToAlbumRequestDto
import dev.ruurd.photos.core.network.dto.AlbumCollaboratorDto
import dev.ruurd.photos.core.network.dto.AlbumDto
import dev.ruurd.photos.core.network.dto.AlbumSortField
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.dto.CreateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.DailyCardResponseDto
import dev.ruurd.photos.core.network.dto.HistogramResponseDto
import dev.ruurd.photos.core.network.dto.MediaItemWithAlbumsDto
import dev.ruurd.photos.core.network.dto.MergePersonRequestDto
import dev.ruurd.photos.core.network.dto.PaginatedExploreTableResponseDto
import dev.ruurd.photos.core.network.dto.ReorderMediaRequestDto
import dev.ruurd.photos.core.network.dto.SearchFilterRangesDto
import dev.ruurd.photos.core.network.dto.SmallUserDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.SystemStatsDto
import dev.ruurd.photos.core.network.dto.TrashBatchRequestDto
import dev.ruurd.photos.core.network.dto.UpdateAlbumRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemResponseDto
import dev.ruurd.photos.core.network.dto.UpdatePersonRequestDto
import dev.ruurd.photos.core.network.dto.UserAlbumDto
import dev.ruurd.photos.core.network.dto.ValidateMediaRequestDto
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.proto.FullAlbumMediaResponse
import dev.ruurd.photos.core.network.proto.FullCameraPhotosResponse
import dev.ruurd.photos.core.network.proto.FullPersonMediaResponse
import dev.ruurd.photos.core.network.proto.ListCameraResponse
import dev.ruurd.photos.core.network.proto.ListPeopleResponse
import dev.ruurd.photos.core.network.proto.LocationDetailsResponse
import dev.ruurd.photos.core.network.proto.MapPhotosResponse
import dev.ruurd.photos.core.network.proto.OrderedMediaResponse
import dev.ruurd.photos.core.network.proto.SearchResponse
import dev.ruurd.photos.core.network.proto.SearchSuggestionsResponse
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Headers
import retrofit2.http.PATCH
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

    @GET("api/photos/geo")
    suspend fun getGeoPhotos(
        @Query("startDate") startDate: String? = null,
        @Query("endDate") endDate: String? = null,
        @Query("includeTimestamps") includeTimestamps: Boolean = true,
    ): Response<MapPhotosResponse>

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

    /** Retrofit's `@DELETE` forbids a body, so permanent deletion goes through `@HTTP`. */
    @Headers("Content-Type: application/json")
    @HTTP(method = "DELETE", path = "api/trash/hard-delete", hasBody = true)
    suspend fun hardDeleteMedia(
        @Body request: TrashBatchRequestDto,
    ): Response<Unit>

    @GET("api/trash")
    suspend fun getTrash(): Response<OrderedMediaResponse>

    @GET("api/people")
    suspend fun listPeople(): Response<ListPeopleResponse>

    @GET("api/people/{personId}")
    suspend fun getPersonMedia(
        @Path("personId") personId: String,
    ): Response<FullPersonMediaResponse>

    @Headers("Content-Type: application/json")
    @PATCH("api/people/{personId}")
    suspend fun updatePerson(
        @Path("personId") personId: String,
        @Body request: UpdatePersonRequestDto,
    ): Response<Unit>

    @Headers("Content-Type: application/json")
    @POST("api/people/{personId}/merge")
    suspend fun mergePerson(
        @Path("personId") personId: String,
        @Body request: MergePersonRequestDto,
    ): Response<Unit>

    @POST("api/people/{personId}/unmerge")
    suspend fun unmergePerson(
        @Path("personId") personId: String,
    ): Response<Unit>

    @GET("api/camera")
    suspend fun listCameras(): Response<ListCameraResponse>

    @GET("api/camera/{make}/{model}")
    suspend fun getCameraPhotos(
        @Path("make") make: String,
        @Path("model") model: String,
    ): Response<FullCameraPhotosResponse>

    @GET("api/system/stats")
    suspend fun getSystemStats(): Response<SystemStatsDto>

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

    @GET("api/album")
    suspend fun getUserAlbums(
        @Query("sortField") sortField: AlbumSortField = AlbumSortField.UpdatedAt,
        @Query("sortDirection") sortDirection: SortDirection = SortDirection.Desc,
    ): Response<List<UserAlbumDto>>

    @Headers("Content-Type: application/json")
    @POST("api/album")
    suspend fun createAlbum(
        @Body request: CreateAlbumRequestDto,
    ): Response<AlbumDto>

    @GET("api/album/{albumId}")
    suspend fun getAlbumMedia(
        @Path("albumId") albumId: String,
    ): Response<FullAlbumMediaResponse>

    @Headers("Content-Type: application/json")
    @PUT("api/album/{albumId}")
    suspend fun updateAlbum(
        @Path("albumId") albumId: String,
        @Body request: UpdateAlbumRequestDto,
    ): Response<AlbumDto>

    @DELETE("api/album/{albumId}")
    suspend fun deleteAlbum(
        @Path("albumId") albumId: String,
    ): Response<Unit>

    @Headers("Content-Type: application/json")
    @POST("api/album/{albumId}/media")
    suspend fun addMediaToAlbum(
        @Path("albumId") albumId: String,
        @Body request: AddMediaToAlbumRequestDto,
    ): Response<Unit>

    @DELETE("api/album/{albumId}/media/{mediaItemIds}")
    suspend fun removeMediaFromAlbum(
        @Path("albumId") albumId: String,
        @Path("mediaItemIds") mediaItemIds: String,
    ): Response<Unit>

    @GET("api/album/{albumId}/media/sorted")
    suspend fun getSortedAlbumMedia(
        @Path("albumId") albumId: String,
        @Query("sortMode") sortMode: AlbumSort,
    ): Response<OrderedMediaResponse>

    @Headers("Content-Type: application/json")
    @PUT("api/album/{albumId}/media/reorder")
    suspend fun reorderAlbumMedia(
        @Path("albumId") albumId: String,
        @Body request: ReorderMediaRequestDto,
    ): Response<Unit>

    @GET("api/user")
    suspend fun listUsers(): Response<List<SmallUserDto>>

    @Headers("Content-Type: application/json")
    @POST("api/album/{albumId}/collaborators")
    suspend fun addCollaborator(
        @Path("albumId") albumId: String,
        @Body request: AddCollaboratorRequestDto,
    ): Response<AlbumCollaboratorDto>

    @DELETE("api/album/{albumId}/collaborators/{collaboratorId}")
    suspend fun removeCollaborator(
        @Path("albumId") albumId: String,
        @Path("collaboratorId") collaboratorId: Long,
    ): Response<Unit>

    @GET("api/search")
    suspend fun search(
        @Query("query") query: String? = null,
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int? = null,
        @Query("startDate") startDate: String? = null,
        @Query("endDate") endDate: String? = null,
        @Query("mediaType") mediaType: String? = null,
        @Query("sortBy") sortBy: String? = null,
        @Query("negativeQuery") negativeQuery: String? = null,
        @Query("countryCodes") countryCodes: String? = null,
        @Query("personIds") personIds: String? = null,
        @Query("allFacesRequired") allFacesRequired: Boolean? = null,
    ): Response<SearchResponse>

    @GET("api/search/media-items/{mediaItemIds}")
    suspend fun searchByMediaItems(
        @Path("mediaItemIds") mediaItemIds: String,
        @Query("query") query: String? = null,
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int? = null,
        @Query("startDate") startDate: String? = null,
        @Query("endDate") endDate: String? = null,
        @Query("mediaType") mediaType: String? = null,
        @Query("sortBy") sortBy: String? = null,
        @Query("negativeQuery") negativeQuery: String? = null,
        @Query("countryCodes") countryCodes: String? = null,
        @Query("personIds") personIds: String? = null,
        @Query("allFacesRequired") allFacesRequired: Boolean? = null,
    ): Response<SearchResponse>

    @GET("api/search/params")
    suspend fun getSearchFilterRanges(): Response<SearchFilterRangesDto>

    @GET("api/search/suggestions")
    suspend fun getSearchSuggestions(
        @Query("query") query: String,
        @Query("limit") limit: Int = 10,
    ): Response<SearchSuggestionsResponse>

    /** Plain `text/plain` body (not JSON-quoted), decoded by `ScalarsConverterFactory`. */
    @GET("api/search/suggestions/random")
    suspend fun getRandomSearchSuggestion(): Response<String>

    @GET("api/explore/locations")
    suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>>

    @GET("api/explore/locations/{locationKey}")
    suspend fun getLocationDetails(
        @Path("locationKey") locationKey: String,
    ): Response<LocationDetailsResponse>

    @GET("api/explore/histograms")
    suspend fun getExploreHistograms(): Response<HistogramResponseDto>

    @GET("api/explore/table")
    suspend fun getExploreTable(
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int? = null,
        @Query("sort") sort: List<String>? = null,
        @Query("includeTotal") includeTotal: Boolean? = null,
    ): Response<PaginatedExploreTableResponseDto>

    @GET("api/daily-cards")
    suspend fun getDailyCards(
        @Query("date") date: String? = null,
    ): Response<List<DailyCardResponseDto>>

    @Headers("Content-Type: application/json")
    @POST("api/daily-cards/validate-media")
    suspend fun validateDailyCardMedia(
        @Body request: ValidateMediaRequestDto,
    ): Response<List<String>>
}
