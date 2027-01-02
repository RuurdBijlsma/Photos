package dev.ruurd.photos.testing

import dev.ruurd.photos.core.database.entity.AlbumSort
import dev.ruurd.photos.core.network.api.PhotosApiService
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
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response

/** Default-success no-op [PhotosApiService] for JVM tests that only override a few endpoints. */
open class StubPhotosApiService : PhotosApiService {
    override suspend fun login(request: RequestBody): Response<ResponseBody> = Response.success(null)

    override suspend fun getMe(): Response<ResponseBody> = Response.success(null)

    override suspend fun getTimelineSync(since: Long?): Response<TimelineSyncResponse> = Response.success(TimelineSyncResponse.getDefaultInstance())

    override suspend fun getGeoPhotos(
        startDate: String?,
        endDate: String?,
        includeTimestamps: Boolean,
    ): Response<MapPhotosResponse> = Response.success(MapPhotosResponse.getDefaultInstance())

    override suspend fun getMediaItem(cloudId: String): Response<MediaItemWithAlbumsDto> = Response.success(MediaItemWithAlbumsDto())

    override suspend fun updateMediaItem(
        cloudId: String,
        request: UpdateMediaItemRequestDto,
    ): Response<UpdateMediaItemResponseDto> = Response.success(UpdateMediaItemResponseDto())

    override suspend fun reprocessMediaItem(cloudId: String): Response<Unit> = Response.success(Unit)

    override suspend fun softDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

    override suspend fun restoreMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

    override suspend fun hardDeleteMedia(request: TrashBatchRequestDto): Response<Unit> = Response.success(Unit)

    override suspend fun getTrash(): Response<OrderedMediaResponse> = Response.success(OrderedMediaResponse.getDefaultInstance())

    override suspend fun listPeople(): Response<ListPeopleResponse> = Response.success(ListPeopleResponse.getDefaultInstance())

    override suspend fun getPersonMedia(personId: String): Response<FullPersonMediaResponse> = Response.success(FullPersonMediaResponse.getDefaultInstance())

    override suspend fun updatePerson(
        personId: String,
        request: UpdatePersonRequestDto,
    ): Response<Unit> = Response.success(Unit)

    override suspend fun mergePerson(
        personId: String,
        request: MergePersonRequestDto,
    ): Response<Unit> = Response.success(Unit)

    override suspend fun unmergePerson(personId: String): Response<Unit> = Response.success(Unit)

    override suspend fun listCameras(): Response<ListCameraResponse> = Response.success(ListCameraResponse.getDefaultInstance())

    override suspend fun getCameraPhotos(
        make: String,
        model: String,
    ): Response<FullCameraPhotosResponse> = Response.success(FullCameraPhotosResponse.getDefaultInstance())

    override suspend fun getSystemStats(): Response<SystemStatsDto> = Response.success(SystemStatsDto())

    override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> = Response.success(CheckHashesResponseDto())

    override suspend fun getUploadJwt(): Response<ResponseBody> = Response.success("".toResponseBody())

    override suspend fun getUserAlbums(
        sortField: AlbumSortField,
        sortDirection: SortDirection,
    ): Response<List<UserAlbumDto>> = Response.success(emptyList())

    override suspend fun createAlbum(request: CreateAlbumRequestDto): Response<AlbumDto> = Response.success(AlbumDto())

    override suspend fun getAlbumMedia(albumId: String): Response<FullAlbumMediaResponse> = Response.success(FullAlbumMediaResponse.getDefaultInstance())

    override suspend fun updateAlbum(
        albumId: String,
        request: UpdateAlbumRequestDto,
    ): Response<AlbumDto> = Response.success(AlbumDto())

    override suspend fun deleteAlbum(albumId: String): Response<Unit> = Response.success(Unit)

    override suspend fun addMediaToAlbum(
        albumId: String,
        request: AddMediaToAlbumRequestDto,
    ): Response<Unit> = Response.success(Unit)

    override suspend fun removeMediaFromAlbum(
        albumId: String,
        mediaItemIds: String,
    ): Response<Unit> = Response.success(Unit)

    override suspend fun getSortedAlbumMedia(
        albumId: String,
        sortMode: AlbumSort,
    ): Response<OrderedMediaResponse> = Response.success(OrderedMediaResponse.getDefaultInstance())

    override suspend fun reorderAlbumMedia(
        albumId: String,
        request: ReorderMediaRequestDto,
    ): Response<Unit> = Response.success(Unit)

    override suspend fun listUsers(): Response<List<SmallUserDto>> = Response.success(emptyList())

    override suspend fun addCollaborator(
        albumId: String,
        request: AddCollaboratorRequestDto,
    ): Response<AlbumCollaboratorDto> = Response.success(AlbumCollaboratorDto())

    override suspend fun removeCollaborator(
        albumId: String,
        collaboratorId: Long,
    ): Response<Unit> = Response.success(Unit)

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
    ): Response<SearchResponse> = Response.success(SearchResponse.getDefaultInstance())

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
    ): Response<SearchResponse> = Response.success(SearchResponse.getDefaultInstance())

    override suspend fun getSearchFilterRanges(): Response<SearchFilterRangesDto> = Response.success(SearchFilterRangesDto())

    override suspend fun getSearchSuggestions(
        query: String,
        limit: Int,
    ): Response<SearchSuggestionsResponse> = Response.success(SearchSuggestionsResponse.getDefaultInstance())

    override suspend fun getRandomSearchSuggestion(): Response<String> = Response.success("")

    override suspend fun getVisitedPlaces(): Response<List<VisitedLocationDto>> = Response.success(emptyList())

    override suspend fun getLocationDetails(locationKey: String): Response<LocationDetailsResponse> = Response.success(LocationDetailsResponse.getDefaultInstance())

    override suspend fun getExploreHistograms(): Response<HistogramResponseDto> = Response.success(HistogramResponseDto())

    override suspend fun getExploreTable(
        limit: Int?,
        offset: Int?,
        sort: List<String>?,
        includeTotal: Boolean?,
    ): Response<PaginatedExploreTableResponseDto> = Response.success(PaginatedExploreTableResponseDto())

    override suspend fun getDailyCards(date: String?): Response<List<DailyCardResponseDto>> = Response.success(emptyList())

    override suspend fun validateDailyCardMedia(
        request: ValidateMediaRequestDto,
    ): Response<List<String>> = Response.success(emptyList())
}
