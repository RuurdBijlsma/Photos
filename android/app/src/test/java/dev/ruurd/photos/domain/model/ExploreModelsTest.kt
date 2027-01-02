package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.network.dto.DayOfWeekBucketDto
import dev.ruurd.photos.core.network.dto.ExploreMediaItemDto
import dev.ruurd.photos.core.network.dto.HistogramResponseDto
import dev.ruurd.photos.core.network.dto.HourOfDayBucketDto
import dev.ruurd.photos.core.network.dto.SortDirection
import dev.ruurd.photos.core.network.dto.VisitedLocationDto
import dev.ruurd.photos.core.network.dto.WeekOfYearBucketDto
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

    @Test
    fun `explore sort fields expose wire names and default directions`() {
        assertEquals("takenAtLocal", ExploreSortField.DATE.wireField)
        assertEquals(SortDirection.Desc, ExploreSortField.DATE.defaultDirection)
        assertEquals(SortDirection.Asc, ExploreSortField.SHUTTER.defaultDirection)
        assertEquals("aperture", ExploreSortField.APERTURE.wireField)
        assertEquals(SortDirection.Asc, ExploreSortField.APERTURE.defaultDirection)
        assertEquals("temperature:asc", ExploreSortField.TEMPERATURE.wireSort(SortDirection.Asc))
        assertEquals(
            listOf(
                "takenAtLocal",
                "temperature",
                "windSpeed",
                "relativeHumidity",
                "precipitation",
                "snow",
                "iso",
                "exposureTime",
                "aperture",
                "focalLength",
                "altitude",
                "sizeBytes",
            ),
            ExploreSortField.entries.map { it.wireField },
        )
    }

    @Test
    fun `metric formatters match web ExploreTable formatting`() {
        assertEquals("34.2°C", formatTemperature(34.2f))
        assertEquals("-3.0°C", formatTemperature(-3f))
        assertEquals("125.0 km/h", formatWindSpeed(125f))
        assertEquals("50.0%", formatHumidity(50))
        assertEquals("1.7 mm", formatPrecipitation(1.74f))
        assertEquals("2.0 mm", formatSnow(2))
        assertEquals("12800", formatIso(12800))
        assertEquals("1/250s", formatShutterSpeed(0.004f))
        assertEquals("1/2s", formatShutterSpeed(0.5f))
        assertEquals("1.0s", formatShutterSpeed(0.9999f))
        assertEquals("2.0s", formatShutterSpeed(2f))
        assertEquals("f/1.4", formatAperture(1.4f))
        assertEquals("35mm", formatFocalLength(34.6f))
        assertEquals("4120m", formatAltitude(4120.4))
        assertEquals("0 B", formatFileSize(0))
        assertEquals("1.5 KB", formatFileSize(1536))
        assertEquals("1 GB", formatFileSize(1024L * 1024 * 1024))
        assertEquals("1.2 GB", formatFileSize(1_288_490_188))
        assertEquals("2025-03-04", formatDate("2025-03-04T05:06:07"))
    }

    @Test
    fun `metric formatters return dash for null non-finite and invalid values`() {
        assertEquals("-", formatTemperature(null))
        assertEquals("-", formatTemperature(Float.NaN))
        assertEquals("-", formatWindSpeed(Float.POSITIVE_INFINITY))
        assertEquals("-", formatHumidity(null))
        assertEquals("-", formatPrecipitation(null))
        assertEquals("-", formatSnow(null))
        assertEquals("-", formatIso(null))
        assertEquals("-", formatShutterSpeed(null))
        assertEquals("-", formatShutterSpeed(0f))
        assertEquals("-", formatShutterSpeed(Float.NaN))
        assertEquals("-", formatAperture(null))
        assertEquals("-", formatFocalLength(Float.NaN))
        assertEquals("-", formatAltitude(Double.NaN))
        assertEquals("-", formatFileSize(null))
        assertEquals("-", formatFileSize(-1))
        assertEquals("-", formatDate(""))
    }

    @Test
    fun `formatExploreMetric dispatches every field and handles nulls`() {
        val item = ExploreMediaItem(
            id = "abc",
            filename = "IMG.jpg",
            isVideo = false,
            hasThumbnails = true,
            takenAtLocal = "2025-03-04T05:06:07",
            temperature = 34.2f,
            windSpeed = 125f,
            relativeHumidity = 50,
            precipitation = 1.7f,
            snow = 2,
            iso = 12800,
            exposureTime = 0.004f,
            aperture = 1.4f,
            focalLength = 34.6f,
            altitude = 4120.4,
            sizeBytes = 1536,
        )
        val expected = mapOf(
            ExploreSortField.DATE to "2025-03-04",
            ExploreSortField.TEMPERATURE to "34.2°C",
            ExploreSortField.WIND to "125.0 km/h",
            ExploreSortField.HUMIDITY to "50.0%",
            ExploreSortField.PRECIPITATION to "1.7 mm",
            ExploreSortField.SNOW to "2.0 mm",
            ExploreSortField.ISO to "12800",
            ExploreSortField.SHUTTER to "1/250s",
            ExploreSortField.APERTURE to "f/1.4",
            ExploreSortField.FOCAL_LENGTH to "35mm",
            ExploreSortField.ALTITUDE to "4120m",
            ExploreSortField.FILE_SIZE to "1.5 KB",
        )
        expected.forEach { (field, value) ->
            assertEquals(value, formatExploreMetric(field, item))
        }

        val empty = item.copy(
            takenAtLocal = "",
            temperature = null,
            windSpeed = null,
            relativeHumidity = null,
            precipitation = null,
            snow = null,
            iso = null,
            exposureTime = null,
            aperture = null,
            focalLength = null,
            altitude = null,
            sizeBytes = null,
        )
        ExploreSortField.entries.filter { it != ExploreSortField.DATE }.forEach { field ->
            assertEquals("-", formatExploreMetric(field, empty))
        }
    }

    @Test
    fun `normalizeHistograms reorders Monday to Sunday with zero filling and static labels`() {
        val result = normalizeHistograms(
            HistogramResponseDto(
                dayOfWeek = listOf(
                    DayOfWeekBucketDto(day = 0, label = "", count = 5),
                    DayOfWeekBucketDto(day = 1, label = "Monday", count = 2),
                    DayOfWeekBucketDto(day = 3, label = "Wed", count = 4),
                ),
            ),
        )
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 0), result.dayOfWeek.map { it.key })
        assertEquals(
            listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"),
            result.dayOfWeek.map { it.label },
        )
        assertEquals(listOf(2L, 0L, 4L, 0L, 0L, 0L, 5L), result.dayOfWeek.map { it.count })
        assertEquals(5L, result.maxDayCount)

        val empty = normalizeHistograms(HistogramResponseDto())
        assertEquals(7, empty.dayOfWeek.size)
        assertEquals(
            listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"),
            empty.dayOfWeek.map { it.label },
        )
        assertTrue(empty.dayOfWeek.all { it.count == 0L })
        assertEquals(1L, empty.maxDayCount)
    }

    @Test
    fun `normalizeHistograms fills hours 0 to 23`() {
        val result = normalizeHistograms(
            HistogramResponseDto(hourOfDay = listOf(HourOfDayBucketDto(hour = 23, count = 3))),
        )
        assertEquals(24, result.hourOfDay.size)
        assertEquals(0, result.hourOfDay.first().key)
        assertEquals("0:00 - 1:00", result.hourOfDay.first().label)
        assertEquals(23, result.hourOfDay.last().key)
        assertEquals("23:00 - 0:00", result.hourOfDay.last().label)
        assertEquals(3L, result.hourOfDay.last().count)
        assertTrue(result.hourOfDay.dropLast(1).all { it.count == 0L })
        assertEquals(3L, result.maxHourCount)

        val empty = normalizeHistograms(HistogramResponseDto())
        assertEquals(24, empty.hourOfDay.size)
        assertTrue(empty.hourOfDay.all { it.count == 0L })
        assertEquals(1L, empty.maxHourCount)
    }

    @Test
    fun `normalizeHistograms merges week 53 into week 52 and fills weeks 1 to 52`() {
        val result = normalizeHistograms(
            HistogramResponseDto(
                weekOfYear = listOf(
                    WeekOfYearBucketDto(week = 1, count = 2),
                    WeekOfYearBucketDto(week = 52, count = 3),
                    WeekOfYearBucketDto(week = 53, count = 4),
                ),
            ),
        )
        assertEquals(52, result.weekOfYear.size)
        assertEquals(2L, result.weekOfYear.first().count)
        assertEquals("Week 52", result.weekOfYear.last().label)
        assertEquals(7L, result.weekOfYear.last().count)
        assertTrue(result.weekOfYear.drop(1).dropLast(1).all { it.count == 0L })
        assertEquals(7L, result.maxWeekCount)

        val only53 = normalizeHistograms(
            HistogramResponseDto(weekOfYear = listOf(WeekOfYearBucketDto(week = 53, count = 4))),
        )
        assertEquals(4L, only53.weekOfYear.last().count)

        val empty = normalizeHistograms(HistogramResponseDto())
        assertEquals(52, empty.weekOfYear.size)
        assertTrue(empty.weekOfYear.all { it.count == 0L })
        assertEquals(1L, empty.maxWeekCount)
    }

    @Test
    fun `normalizeHistograms ignores out-of-range buckets and sums duplicate keys`() {
        val result = normalizeHistograms(
            HistogramResponseDto(
                dayOfWeek = listOf(
                    DayOfWeekBucketDto(day = 7, count = 99),
                    DayOfWeekBucketDto(day = -1, count = 99),
                    DayOfWeekBucketDto(day = 1, count = 2),
                    DayOfWeekBucketDto(day = 1, count = 3),
                ),
                hourOfDay = listOf(
                    HourOfDayBucketDto(hour = 24, count = 99),
                    HourOfDayBucketDto(hour = -1, count = 99),
                ),
                weekOfYear = listOf(
                    WeekOfYearBucketDto(week = 0, count = 99),
                    WeekOfYearBucketDto(week = 54, count = 99),
                ),
            ),
        )
        assertEquals(7, result.dayOfWeek.size)
        assertEquals(24, result.hourOfDay.size)
        assertEquals(52, result.weekOfYear.size)
        assertEquals(5L, result.dayOfWeek.first().count)
        assertEquals(5L, result.maxDayCount)
        assertEquals(1L, result.maxHourCount)
        assertEquals(1L, result.maxWeekCount)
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
