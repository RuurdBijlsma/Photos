package dev.ruurd.photos.core.network

import dev.ruurd.photos.core.network.api.PhotosApiService
import dev.ruurd.photos.core.network.dto.CheckHashesRequestDto
import dev.ruurd.photos.core.network.dto.CheckHashesResponseDto
import dev.ruurd.photos.core.network.dto.MediaItemWithAlbumsDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemRequestDto
import dev.ruurd.photos.core.network.dto.UpdateMediaItemResponseDto
import dev.ruurd.photos.core.network.proto.TimelineSyncResponse
import kotlinx.coroutines.test.runTest
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.io.IOException

class UploadTicketProviderTest {

    private class FakeUploadApi : PhotosApiService {
        var response: () -> Response<ResponseBody> = { Response.success("\"token-1\"".toResponseBody()) }
        var calls = 0

        override suspend fun getUploadJwt(): Response<ResponseBody> {
            calls++
            return response()
        }

        override suspend fun healthCheck(): Response<String> = Response.success("OK")
        override suspend fun login(request: RequestBody): Response<ResponseBody> = Response.success(null)
        override suspend fun getMe(): Response<ResponseBody> = Response.success(null)
        override suspend fun getTimelineSync(since: Long?): Response<TimelineSyncResponse> = Response.success(TimelineSyncResponse.getDefaultInstance())
        override suspend fun getMediaItem(cloudId: String): Response<MediaItemWithAlbumsDto> = Response.success(MediaItemWithAlbumsDto())
        override suspend fun updateMediaItem(
            cloudId: String,
            request: UpdateMediaItemRequestDto,
        ): Response<UpdateMediaItemResponseDto> = Response.success(UpdateMediaItemResponseDto())

        override suspend fun reprocessMediaItem(cloudId: String): Response<Unit> = Response.success(Unit)
        override suspend fun checkHashes(request: CheckHashesRequestDto): Response<CheckHashesResponseDto> = Response.success(CheckHashesResponseDto())
    }

    @Test
    fun `strips the json quotes from the ticket`() = runTest {
        val provider = UploadTicketProvider(FakeUploadApi())

        assertEquals("token-1", provider.current())
    }

    @Test
    fun `caches the ticket for less than five minutes`() = runTest {
        val api = FakeUploadApi()
        var now = 1_000L
        val provider = UploadTicketProvider(api) { now }

        provider.current()
        now += 100_000L
        provider.current()
        assertEquals(1, api.calls)

        now += 100_000L
        provider.current()
        assertEquals(2, api.calls)
    }

    @Test
    fun `invalidate forces a fresh ticket`() = runTest {
        val api = FakeUploadApi()
        api.response = { Response.success("\"token-${api.calls}\"".toResponseBody()) }
        val provider = UploadTicketProvider(api)

        assertEquals("token-1", provider.current())
        provider.invalidate()
        assertEquals("token-2", provider.current())
    }

    @Test
    fun `a failed request is not cached`() = runTest {
        val api = FakeUploadApi()
        api.response = { Response.error(500, "".toResponseBody()) }
        val provider = UploadTicketProvider(api)

        val error = runCatching { provider.current() }.exceptionOrNull()

        assertEquals(IOException::class.java, error!!::class.java)
        assertEquals(1, api.calls)
    }
}
