package dev.ruurd.photos.domain.model

import dev.ruurd.photos.core.database.entity.SyncStatus
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class MediaInfoFormatTest {

    private val english = Locale.ENGLISH

    @Test
    fun `capture date renders the naive local timestamp in compact format`() {
        val details = MediaDetails(cloudId = "c1", takenAtLocal = "2020-08-09T13:42:05")
        val resolved = MediaInfoFormat.resolveLocalDateTime(details, null, null)!!

        assertEquals(
            "Sun, 9 Aug 2020 • 13:42",
            MediaInfoFormat.formatCompactDateTime(resolved, english),
        )
    }

    @Test
    fun `offline capture date applies the stored timezone offset`() {
        val utcMay3At17 = 1_714_755_600_000L
        val projection = TimelineMediaProjection(
            id = "cloud_c1",
            cloudId = "c1",
            localContentUri = null,
            yearMonth = 202405,
            ratio = 1.5f,
            isVideo = false,
            durationMs = null,
            hasThumbnails = true,
            syncStatus = SyncStatus.CLOUD_ONLY,
            sortTimestamp = utcMay3At17,
            timezoneOffsetMinutes = 120,
        )
        val resolved = MediaInfoFormat.resolveLocalDateTime(null, projection, null)!!

        assertEquals(
            "Fri, 3 May 2024 • 19:00",
            MediaInfoFormat.formatCompactDateTime(resolved, english),
        )
    }

    @Test
    fun `viewer top title and subtitle format date, time, and location name`() {
        val detailsWithPlace = MediaDetails(
            cloudId = "c1",
            takenAtLocal = "2020-08-09T20:20:00",
            place = PlaceDetails(
                latitude = 36.14,
                longitude = -5.35,
                name = "Gibraltar",
            ),
        )
        assertEquals("9 Aug 2020", MediaInfoFormat.viewerTopTitle(detailsWithPlace, null, null, english))
        assertEquals(
            "20:20 • Gibraltar",
            MediaInfoFormat.viewerTopSubtitle(detailsWithPlace, null, null, english),
        )

        val detailsWithoutPlace = MediaDetails(
            cloudId = "c1",
            takenAtLocal = "2020-08-09T20:20:00",
        )
        assertEquals("9 Aug 2020", MediaInfoFormat.viewerTopTitle(detailsWithoutPlace, null, null, english))
        assertEquals("20:20", MediaInfoFormat.viewerTopSubtitle(detailsWithoutPlace, null, null, english))

        val offlineProjection = TimelineMediaProjection(
            id = "cloud_c1",
            cloudId = "c1",
            localContentUri = null,
            yearMonth = 202405,
            ratio = 1.5f,
            isVideo = false,
            durationMs = null,
            hasThumbnails = true,
            syncStatus = SyncStatus.CLOUD_ONLY,
            sortTimestamp = 1_714_755_600_000L,
            timezoneOffsetMinutes = 120,
        )
        assertEquals("3 May 2024", MediaInfoFormat.viewerTopTitle(null, offlineProjection, null, english))
        assertEquals("19:00", MediaInfoFormat.viewerTopSubtitle(null, offlineProjection, null, english))

        val missingDateWithPlace = MediaDetails(
            cloudId = "c2",
            place = PlaceDetails(latitude = 36.14, longitude = -5.35, name = "Gibraltar"),
        )
        assertEquals("Gibraltar", MediaInfoFormat.viewerTopTitle(missingDateWithPlace, null, null, english))
        assertNull(MediaInfoFormat.viewerTopSubtitle(missingDateWithPlace, null, null, english))

        assertNull(MediaInfoFormat.viewerTopTitle(null, null, null, english))
        assertNull(MediaInfoFormat.viewerTopSubtitle(null, null, null, english))
    }

    @Test
    fun `formats offsets and timezone labels`() {
        assertEquals("GMT+02:00", MediaInfoFormat.formatOffset(7200))
        assertEquals("GMT-05:30", MediaInfoFormat.formatOffset(-19_800))
        assertEquals("GMT+01:00 · Europe/Amsterdam", MediaInfoFormat.timezoneLabel(3600, "Europe/Amsterdam"))
        assertEquals("GMT+01:00", MediaInfoFormat.timezoneLabel(3600, null))
        assertNull(MediaInfoFormat.timezoneLabel(null, null))
    }

    @Test
    fun `formats size resolution and duration`() {
        assertNull(MediaInfoFormat.formatSize(0))
        assertEquals("512 B", MediaInfoFormat.formatSize(512))
        assertEquals("1.5 KB", MediaInfoFormat.formatSize(1536))
        assertEquals("5.0 MB", MediaInfoFormat.formatSize(5L * 1024 * 1024))
        assertEquals("4000 × 3000", MediaInfoFormat.formatResolution(4000, 3000))
        assertNull(MediaInfoFormat.formatResolution(0, 3000))
        assertEquals("1:05", MediaInfoFormat.formatDuration(65_000))
        assertEquals("1:01:01", MediaInfoFormat.formatDuration(3_661_000))
    }

    @Test
    fun `weather renders a freezing zero degrees reading and wind speed`() {
        assertEquals(
            "0 °C · Clear",
            MediaInfoFormat.weatherSummary(WeatherDetails(temperature = 0f, condition = "Clear")),
        )
        assertNull(MediaInfoFormat.weatherSummary(WeatherDetails()))
        assertEquals("Wind 12.3 km/h", MediaInfoFormat.windSpeedLabel(12.34f))
        assertNull(MediaInfoFormat.windSpeedLabel(null))
        assertNull(MediaInfoFormat.windSpeedLabel(-1f))
    }

    @Test
    fun `camera pills use photographic notation`() {
        assertEquals("1/250 s", MediaInfoFormat.exposureLabel(0.004f))
        assertEquals("2.5 s", MediaInfoFormat.exposureLabel(2.5f))
        assertEquals("f/1.8", MediaInfoFormat.apertureLabel(1.8f))
        assertEquals("ISO 400", MediaInfoFormat.isoLabel(400))
        assertNull(MediaInfoFormat.isoLabel(0))
        assertEquals("35 mm", MediaInfoFormat.focalLabel(null, 35f))
        assertEquals("Sony A7 III", MediaInfoFormat.cameraName(CameraDetails(make = "Sony", model = "A7 III")))
        assertEquals("Sony A7 III", MediaInfoFormat.cameraName(CameraDetails(make = "Sony", model = "Sony A7 III")))
    }

    @Test
    fun `normalizeCameraRouteTarget strips trailing parenthetical suffix and rejects placeholders`() {
        assertEquals(
            "Google" to "Pixel 8 Pro",
            MediaInfoFormat.normalizeCameraRouteTarget(
                CameraDetails(make = " Google ", model = "Pixel 8 Pro (USA)"),
            ),
        )
        assertEquals(
            "Apple" to "iPhone 15 Pro",
            MediaInfoFormat.normalizeCameraRouteTarget(
                CameraDetails(make = "Apple", model = "iPhone 15 Pro"),
            ),
        )
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(null))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = null, model = "Pixel 8")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "Google", model = null)))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = " ", model = "Pixel 8")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "Google", model = " (USA)")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "--", model = "Pixel 8")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "Google", model = "--")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "Google", model = "-- (USA)")))
        assertNull(MediaInfoFormat.normalizeCameraRouteTarget(CameraDetails(make = "UnKnOwN", model = "Camera")))
    }

    @Test
    fun `location label and map links`() {
        val place = PlaceDetails(
            latitude = 52.09,
            longitude = 5.12,
            name = "Utrecht",
            admin1 = "Utrecht",
            countryName = "Netherlands",
        )

        assertEquals("Utrecht, Netherlands", MediaInfoFormat.locationLabel(place))
        assertEquals("52.09000, 5.12000", MediaInfoFormat.coordinates(52.09, 5.12))
        assertEquals("geo:52.09,5.12?q=52.09,5.12", MediaInfoFormat.geoUri(52.09, 5.12))
    }
}
