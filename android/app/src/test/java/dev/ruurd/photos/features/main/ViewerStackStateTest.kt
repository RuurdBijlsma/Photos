package dev.ruurd.photos.features.main

import androidx.compose.runtime.saveable.SaverScope
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.navigation.ViewerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerStackStateTest {

    @Test
    fun `route-reconstructible sources round-trip through encode and decode`() {
        val sources = listOf(
            ViewerSource.Timeline,
            ViewerSource.DeviceFolder(bucketId = "bucket:1"),
            ViewerSource.Album(albumId = "album:2"),
            ViewerSource.Camera(make = "Canon: EOS", model = "R5: Mark II"),
            ViewerSource.Bin,
            ViewerSource.Person(personId = "person:3"),
            ViewerSource.Location(locationKey = "place:4"),
        )

        for (source in sources) {
            assertEquals(source, decodeViewerSource(source.encode()))
        }
    }

    @Test
    fun `ephemeral session sources and malformed camera payloads decode to null`() {
        assertNull(decodeViewerSource(ViewerSource.Search.encode()))
        assertNull(decodeViewerSource(ViewerSource.Map.encode()))
        assertNull(decodeViewerSource(ViewerSource.Explore.encode()))
        assertNull(decodeViewerSource("camera:bad"))
        assertNull(decodeViewerSource("camera:5:short"))
        assertNull(decodeViewerSource("unknown"))
    }

    @Test
    fun `saver restores persistent entries and drops ephemeral ones`() {
        val state = ViewerStackState()
        state.open(
            entryId = "e1",
            mediaId = "m1",
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            source = ViewerSource.Camera(make = "Make", model = "Model"),
        )
        state.open(
            entryId = "e2",
            mediaId = "m2",
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            source = ViewerSource.Search,
        )
        state.open(
            entryId = "e3",
            mediaId = "m3",
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            source = ViewerSource.Bin,
        )

        val saved = with(ViewerStackState.Saver) { SaverScope { true }.save(state) }
        val restored = requireNotNull(ViewerStackState.Saver.restore(requireNotNull(saved)))

        assertTrue("e1" in restored)
        assertFalse("e2" in restored)
        assertTrue("e3" in restored)
        assertEquals(ViewerSource.Camera(make = "Make", model = "Model"), restored["e1"]?.source)
        assertFalse(restored["e1"]?.animateOnAppear ?: true)
        assertEquals(ViewerSource.Bin, restored["e3"]?.source)
    }
}
