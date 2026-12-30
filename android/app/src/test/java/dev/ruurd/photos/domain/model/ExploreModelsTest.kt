package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.dto.ExploreMediaItemDto
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.proto.LocationMediaItem
import dev.ruurd.photos.core.network.proto.VisitedLocation
import dev.ruurd.photos.data.repository.RemoteMediaSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreModelsTest {
    @Test
    fun `optional strings normalize blank to null in dto and proto mappings`() {
        val dto = VisitedLocationDto(
            id = "place:1",
            name = "Amsterdam",
            admin1 = " ",
            admin2 = "",
            countryCode = "NL",
            countryName = "Netherlands",
            photoCount = 2,
            thumbnailId = " ",
        )
        val fromDto = dto.toDomain()
        assertNull(fromDto.admin1)
        assertNull(fromDto.admin2)
        assertNull(fromDto.thumbnailId)

        val proto = VisitedLocation.newBuilder()
            .setId("place:1")
            .setName("Amsterdam")
            .setAdmin1("")
            .setAdmin2("  ")
            .setCountryCode("NL")
            .setCountryName("Netherlands")
            .setPhotoCount(2)
            .setThumbnailId("")
            .build()
        val fromProto = proto.toDomain()
        assertNull(fromProto.admin1)
        assertNull(fromProto.admin2)
        assertNull(fromProto.thumbnailId)

        val withValues = dto.copy(
            admin1 = "North Holland",
            admin2 = "Amstelland",
            thumbnailId = "thumb",
        ).toDomain()
        assertEquals("North Holland", withValues.admin1)
        assertEquals("Amstelland", withValues.admin2)
        assertEquals("thumb", withValues.thumbnailId)
    }

    @Test
    fun `secondaryLabel matches web fallback rules`() {
        assertEquals(
            "California",
            place(name = "Los Angeles", admin1 = "California", countryCode = "US", countryName = "United States")
                .secondaryLabel(),
        )
        assertEquals(
            "Ontario",
            place(name = "Toronto", admin1 = "Ontario", countryCode = "CA", countryName = "Canada")
                .secondaryLabel(),
        )
        assertEquals(
            "Netherlands",
            place(name = "Amsterdam", admin1 = "Amsterdam", countryCode = "NL", countryName = "Netherlands")
                .secondaryLabel(),
        )
        assertEquals(
            "Netherlands",
            place(name = "Amsterdam", admin1 = "North Holland", countryCode = "NL", countryName = "Netherlands")
                .secondaryLabel(),
        )
        assertEquals(
            "North Holland",
            place(name = "Amsterdam", admin1 = "North Holland", countryCode = "NL", countryName = "")
                .secondaryLabel(),
        )
        assertEquals(
            "",
            place(name = "Somewhere", admin1 = null, countryCode = "NL", countryName = "")
                .secondaryLabel(),
        )
    }

    @Test
    fun `isPlaceScope accepts place prefix and bare digits`() {
        assertTrue(isPlaceScope("place:123"))
        assertTrue(isPlaceScope("123"))
        assertFalse(isPlaceScope("admin1:NL:Noord-Holland"))
        assertFalse(isPlaceScope("country:NL"))
        assertFalse(isPlaceScope(""))
        assertFalse(isPlaceScope("abc"))
        assertFalse(isPlaceScope("-1"))
        assertFalse(isPlaceScope("12a"))
    }

    @Test
    fun `locationContextLinks emits uppercase admin1 then country links only when distinct`() {
        val full = place(
            id = "place:1",
            name = "Amsterdam",
            admin1 = "North Holland",
            countryCode = "nl",
            countryName = "Netherlands",
        )
        assertEquals(
            listOf(
                LocationContextLink("North Holland", "admin1:NL:North Holland"),
                LocationContextLink("Netherlands", "country:NL"),
            ),
            locationContextLinks(full),
        )
        assertEquals(
            listOf(LocationContextLink("Netherlands", "country:NL")),
            locationContextLinks(full.copy(name = "North Holland")),
        )
        assertEquals(
            listOf(LocationContextLink("North Holland", "admin1:NL:North Holland")),
            locationContextLinks(full.copy(countryName = "Amsterdam")),
        )
        assertEquals(
            emptyList<LocationContextLink>(),
            locationContextLinks(full.copy(admin1 = null, countryName = "Amsterdam")),
        )
        assertEquals(
            emptyList<LocationContextLink>(),
            locationContextLinks(full.copy(countryCode = " ")),
        )
    }

    @Test
    fun `placeKeyFromLocationId prefixes place`() {
        assertEquals("place:42", placeKeyFromLocationId(42))
    }

    @Test
    fun `location media item maps optional timestamp fields to seed`() {
        val full = LocationMediaItem.newBuilder()
            .setId("abc")
            .setIsVideo(true)
            .setHasThumbnails(true)
            .setDurationMs(1500)
            .setRatio(1.5f)
            .setSortTimestamp(1741064767000L)
            .setTimezoneOffsetMinutes(60)
            .build()
        assertEquals(
            RemoteMediaSeed(
                cloudId = "abc",
                isVideo = true,
                hasThumbnails = true,
                durationMs = 1500,
                ratio = 1.5f,
                sortTimestamp = 1741064767000L,
                timezoneOffsetMinutes = 60,
            ),
            full.toRemoteMediaSeed(),
        )

        val minimal = LocationMediaItem.newBuilder().setId("abc").build().toRemoteMediaSeed()
        assertNull(minimal.durationMs)
        assertEquals(1f, minimal.ratio)
        assertEquals(0L, minimal.sortTimestamp)
        assertEquals(0, minimal.timezoneOffsetMinutes)
    }

    @Test
    fun `explore media item dto maps all fields and coerces duration safely`() {
        val dto = ExploreMediaItemDto(
            id = "abc",
            filename = "IMG_0001.jpg",
            isVideo = true,
            hasThumbnails = true,
            durationMs = 1500,
            takenAtLocal = "2025-03-04T05:06:07",
            latitude = 52.37,
            longitude = 4.9,
            altitude = 12.5,
            temperature = 12.3f,
            windSpeed = 4.5f,
            relativeHumidity = 80,
            precipitation = 0.2f,
            snow = 1,
            iso = 400,
            exposureTime = 0.004f,
            aperture = 2.8f,
            focalLength = 35f,
            sizeBytes = 1234567L,
            ratio = 1.5f,
            sortTimestamp = 1741064767000L,
            timezoneOffsetMinutes = 60,
        )
        val item = dto.toDomain()
        assertEquals(
            ExploreMediaItem(
                id = "abc",
                filename = "IMG_0001.jpg",
                isVideo = true,
                hasThumbnails = true,
                durationMs = 1500,
                takenAtLocal = "2025-03-04T05:06:07",
                latitude = 52.37,
                longitude = 4.9,
                altitude = 12.5,
                temperature = 12.3f,
                windSpeed = 4.5f,
                relativeHumidity = 80,
                precipitation = 0.2f,
                snow = 1,
                iso = 400,
                exposureTime = 0.004f,
                aperture = 2.8f,
                focalLength = 35f,
                sizeBytes = 1234567L,
                ratio = 1.5f,
                sortTimestamp = 1741064767000L,
                timezoneOffsetMinutes = 60,
            ),
            item,
        )
        assertEquals(
            RemoteMediaSeed(
                cloudId = "abc",
                isVideo = true,
                hasThumbnails = true,
                durationMs = 1500,
                ratio = 1.5f,
                sortTimestamp = 1741064767000L,
                timezoneOffsetMinutes = 60,
            ),
            item.toRemoteMediaSeed(),
        )
        assertEquals(1500, item.toRemoteMediaSeed().durationMs)
        assertEquals(Int.MAX_VALUE, item.copy(durationMs = Long.MAX_VALUE).toRemoteMediaSeed().durationMs)
        assertEquals(0, item.copy(durationMs = -5).toRemoteMediaSeed().durationMs)
        assertNull(item.copy(durationMs = null).toRemoteMediaSeed().durationMs)
    }

    private fun place(
        id: String = "place:1",
        name: String,
        admin1: String? = null,
        admin2: String? = null,
        countryCode: String,
        countryName: String,
        photoCount: Long = 1,
        thumbnailId: String? = null,
    ) = VisitedPlace(
        id = id,
        name = name,
        admin1 = admin1,
        admin2 = admin2,
        countryCode = countryCode,
        countryName = countryName,
        photoCount = photoCount,
        thumbnailId = thumbnailId,
    )
}
