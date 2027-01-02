package dev.ruurd.photos.core.network.dto

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExploreDtosTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `visited location dto decodes server camelCase json`() {
        val payload = """
            [{"id":"place:1","name":"Amsterdam","admin1":"North Holland","admin2":null,
              "countryCode":"NL","countryName":"Netherlands","photoCount":42,"thumbnailId":"thumb-1"},
             {"id":"place:2","name":"Leiden","countryCode":"NL","countryName":"Netherlands","photoCount":3}]
        """.trimIndent()
        val decoded = json.decodeFromString<List<VisitedLocationDto>>(payload)
        assertEquals("place:1", decoded[0].id)
        assertEquals("North Holland", decoded[0].admin1)
        assertEquals(42L, decoded[0].photoCount)
        assertNull(decoded[1].admin1)
        assertNull(decoded[1].thumbnailId)
    }

    @Test
    fun `explore media item dto decodes all metric and parity fields`() {
        val payload = """
            {"id":"abc","filename":"IMG_0001.jpg","isVideo":false,"hasThumbnails":true,
             "durationMs":1500,"takenAtLocal":"2025-03-04T05:06:07",
             "latitude":52.37,"longitude":4.9,"altitude":12.5,
             "temperature":12.3,"windSpeed":4.5,"relativeHumidity":80,
             "precipitation":0.2,"snow":1,"iso":400,"exposureTime":0.004,
             "aperture":2.8,"focalLength":35.0,"sizeBytes":1234567,
             "ratio":1.5,"sortTimestamp":1741064767000,"timezoneOffsetMinutes":60,
             "unknownField":"ignored"}
        """.trimIndent()
        val decoded = json.decodeFromString<ExploreMediaItemDto>(payload)

        assertEquals("abc", decoded.id)
        assertEquals("IMG_0001.jpg", decoded.filename)
        assertEquals(false, decoded.isVideo)
        assertEquals(true, decoded.hasThumbnails)
        assertEquals(1500L, decoded.durationMs)
        assertEquals("2025-03-04T05:06:07", decoded.takenAtLocal)
        assertEquals(52.37, decoded.latitude!!, 0.0001)
        assertEquals(4.9, decoded.longitude!!, 0.0001)
        assertEquals(12.5, decoded.altitude!!, 0.0001)
        assertEquals(12.3f, decoded.temperature!!, 0.001f)
        assertEquals(4.5f, decoded.windSpeed!!, 0.001f)
        assertEquals(80, decoded.relativeHumidity)
        assertEquals(0.2f, decoded.precipitation!!, 0.001f)
        assertEquals(1, decoded.snow)
        assertEquals(400, decoded.iso)
        assertEquals(0.004f, decoded.exposureTime!!, 0.0001f)
        assertEquals(2.8f, decoded.aperture!!, 0.001f)
        assertEquals(35.0f, decoded.focalLength!!, 0.001f)
        assertEquals(1234567L, decoded.sizeBytes)
        assertEquals(1.5f, decoded.ratio, 0.001f)
        assertEquals(1741064767000L, decoded.sortTimestamp)
        assertEquals(60, decoded.timezoneOffsetMinutes)

        val minimal = json.decodeFromString<ExploreMediaItemDto>(
            """{"id":"only","takenAtLocal":"2025-01-01T00:00:00"}""",
        )
        assertNull(minimal.durationMs)
        assertNull(minimal.snow)
        assertNull(minimal.relativeHumidity)
        assertEquals(1f, minimal.ratio)
        assertEquals(0L, minimal.sortTimestamp)
        assertEquals(0, minimal.timezoneOffsetMinutes)
    }

    @Test
    fun `explore table page decodes data and pagination`() {
        val decoded = json.decodeFromString<PaginatedExploreTableResponseDto>(
            """{"data":[{"id":"abc","takenAtLocal":"2025-03-04T05:06:07"}],"total":3,"limit":50,"offset":100}""",
        )
        assertEquals(1, decoded.data.size)
        assertEquals("abc", decoded.data[0].id)
        assertEquals(3L, decoded.total)
        assertEquals(50L, decoded.limit)
        assertEquals(100L, decoded.offset)
    }

    @Test
    fun `histogram response decodes buckets and defaults missing lists`() {
        val decoded = json.decodeFromString<HistogramResponseDto>(
            """{"dayOfWeek":[{"day":1,"label":"Monday","count":2}],
                "weekOfYear":[{"week":52,"count":7}],
                "hourOfDay":[{"hour":14,"count":9}]}""",
        )
        assertEquals(1, decoded.dayOfWeek.single().day)
        assertEquals("Monday", decoded.dayOfWeek.single().label)
        assertEquals(2L, decoded.dayOfWeek.single().count)
        assertEquals(52, decoded.weekOfYear.single().week)
        assertEquals(7L, decoded.weekOfYear.single().count)
        assertEquals(14, decoded.hourOfDay.single().hour)
        assertEquals(9L, decoded.hourOfDay.single().count)

        val fromEmpty = json.decodeFromString<HistogramResponseDto>("{}")
        assertEquals(emptyList<DayOfWeekBucketDto>(), fromEmpty.dayOfWeek)
        assertEquals(emptyList<WeekOfYearBucketDto>(), fromEmpty.weekOfYear)
        assertEquals(emptyList<HourOfDayBucketDto>(), fromEmpty.hourOfDay)
        val default = HistogramResponseDto()
        assertEquals(emptyList<DayOfWeekBucketDto>(), default.dayOfWeek)
        assertEquals(emptyList<WeekOfYearBucketDto>(), default.weekOfYear)
        assertEquals(emptyList<HourOfDayBucketDto>(), default.hourOfDay)
    }
}
