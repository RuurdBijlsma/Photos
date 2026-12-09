package dev.ruurd.photos.features.albums

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumPublicLinkTest {
    @Test
    fun `link is built from the stored server address`() {
        assertEquals(
            "https://photos.ruurd.dev/album/xurIryn4rV",
            publicAlbumLink("https://photos.ruurd.dev", "xurIryn4rV"),
        )
    }

    @Test
    fun `self-hosted address with port and trailing slash keeps a single slash`() {
        assertEquals(
            "http://192.168.1.20:8080/album/abc",
            publicAlbumLink("  http://192.168.1.20:8080/  ", "abc"),
        )
    }

    @Test
    fun `unknown server address produces no link`() {
        assertNull(publicAlbumLink("", "abc"))
        assertNull(publicAlbumLink("   ", "abc"))
    }
}
