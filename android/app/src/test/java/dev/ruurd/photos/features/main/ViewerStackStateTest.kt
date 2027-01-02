package dev.ruurd.photos.features.main

import androidx.compose.runtime.saveable.SaverScope
import dev.ruurd.photos.core.image.TileCornerRadii
import dev.ruurd.photos.core.navigation.MapRoute
import dev.ruurd.photos.core.navigation.ViewerSource
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
    fun `location source round-trips keys containing colons and rejects blank payloads`() {
        val keys = listOf("place:123", "admin1:NL:Noord-Holland", "country:NL")
        for (key in keys) {
            val source = ViewerSource.Location(locationKey = key)
            assertEquals(source, decodeViewerSource(source.encode()))
        }
        assertNull(decodeViewerSource("location:"))
        assertNull(decodeViewerSource("location:   "))
    }

    @Test
    fun `ephemeral session sources and malformed camera payloads decode to null`() {
        assertNull(decodeViewerSource(ViewerSource.Search.encode()))
        assertNull(decodeViewerSource(ViewerSource.Map.encode()))
        assertNull(decodeViewerSource(ViewerSource.Explore.encode()))
        assertNull(decodeViewerSource("camera:bad"))
        assertNull(decodeViewerSource("camera:5:short"))
        assertNull(decodeViewerSource("person:"))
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
        state.open(
            entryId = "e4",
            mediaId = "m4",
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            source = ViewerSource.Person(personId = "person-4"),
        )
        state.open(
            entryId = "e5",
            mediaId = "m5",
            sourceRect = null,
            sourceCorners = TileCornerRadii.Zero,
            source = ViewerSource.Map,
        )
        state.updateActiveMediaId("e4", "m4-latest")

        val saved = with(ViewerStackState.Saver) { SaverScope { true }.save(state) }
        val restored = requireNotNull(ViewerStackState.Saver.restore(requireNotNull(saved)))

        assertTrue("e1" in restored)
        assertFalse("e2" in restored)
        assertTrue("e3" in restored)
        assertTrue("e4" in restored)
        assertFalse("e5" in restored)
        assertEquals(ViewerSource.Camera(make = "Make", model = "Model"), restored["e1"]?.source)
        assertFalse(restored["e1"]?.animateOnAppear ?: true)
        assertEquals(ViewerSource.Bin, restored["e3"]?.source)
        assertEquals(ViewerSource.Person(personId = "person-4"), restored["e4"]?.source)
        assertEquals("m4-latest", restored["e4"]?.mediaId)
        assertFalse(restored["e4"]?.animateOnAppear ?: true)
    }

    @Test
    fun `map route remains serializable for process-death restore`() {
        val route = MapRoute(focusLat = 52.1, focusLon = 4.9)
        assertEquals(route, Json.decodeFromString<MapRoute>(Json.encodeToString(route)))
        val boundsRoute = MapRoute(focusWest = 19.9, focusSouth = 36.4, focusEast = 26.6, focusNorth = 40.6)
        assertEquals(boundsRoute, Json.decodeFromString<MapRoute>(Json.encodeToString(boundsRoute)))
    }
}
