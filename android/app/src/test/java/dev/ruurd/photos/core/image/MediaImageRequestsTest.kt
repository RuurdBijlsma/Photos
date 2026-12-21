package dev.ruurd.photos.core.image

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaImageRequestsTest {

    @Test
    fun `snapToThumbnailLadder snaps non-ladder heights up to the server AVIF ladder`() {
        assertEquals(144, MediaImageRequests.snapToThumbnailLadder(100))
        assertEquals(144, MediaImageRequests.snapToThumbnailLadder(144))
        assertEquals(240, MediaImageRequests.snapToThumbnailLadder(168))
        assertEquals(360, MediaImageRequests.snapToThumbnailLadder(360))
        assertEquals(480, MediaImageRequests.snapToThumbnailLadder(420))
        assertEquals(480, MediaImageRequests.snapToThumbnailLadder(480))
        assertEquals(720, MediaImageRequests.snapToThumbnailLadder(720))
        assertEquals(1440, MediaImageRequests.snapToThumbnailLadder(1440))
        assertEquals(1440, MediaImageRequests.snapToThumbnailLadder(2000))
    }

    @Test
    fun `previewModel uses ladder height for pre-generated cloud thumbnails and preserves size on demand`() {
        assertEquals(
            "http://example.test/thumbnails/abc/480p.avif",
            MediaImageRequests.previewModel(
                localContentUri = null,
                cloudId = "abc",
                isVideo = false,
                hasThumbnails = true,
                baseUrl = "http://example.test",
                heightPx = 420,
            ),
        )
        assertEquals(
            "http://example.test/api/photos/abc/thumbnail?size=420",
            MediaImageRequests.previewModel(
                localContentUri = null,
                cloudId = "abc",
                isVideo = false,
                hasThumbnails = false,
                baseUrl = "http://example.test",
                heightPx = 420,
            ),
        )
    }
}
