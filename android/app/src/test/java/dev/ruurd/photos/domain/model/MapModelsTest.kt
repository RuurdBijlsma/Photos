package dev.ruurd.photos.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class MapModelsTest {

    private fun point(
        cloudId: String,
        latitude: Double = 52.0,
        longitude: Double = 4.0,
        sortTimestamp: Long = 0L,
        timezoneOffsetMinutes: Int = 0,
        yearMonth: Int = 0,
        isVideo: Boolean = false,
        hasThumbnails: Boolean = true,
        ratio: Float = 1f,
    ): MapPhotoPoint = MapPhotoPoint(
        cloudId = cloudId,
        latitude = latitude,
        longitude = longitude,
        isVideo = isVideo,
        hasThumbnails = hasThumbnails,
        durationMs = null,
        ratio = ratio,
        sortTimestamp = sortTimestamp,
        timezoneOffsetMinutes = timezoneOffsetMinutes,
        yearMonth = yearMonth,
    )

    @Test
    fun `style presets match web urls and satellite style omits terrain`() {
        assertEquals("https://tiles.openfreemap.org/styles/liberty", MapStylePreset.LIBERTY.styleUrl)
        assertEquals(
            "https://tiles.versatiles.org/assets/styles/eclipse/style.json",
            MapStylePreset.DARK_COLORFUL.styleUrl,
        )
        assertEquals(null, MapStylePreset.SATELLITE.styleUrl)

        val satellite = SATELLITE_STYLE_JSON
        for (index in 0..3) {
            assertTrue(
                satellite.contains("https://mt$index.google.com/vt/lyrs=s&x={x}&y={y}&z={z}"),
            )
        }
        assertTrue(satellite.contains("\"tileSize\": 256"))
        assertTrue(satellite.contains("Imagery © Google"))
        assertTrue(satellite.contains("\"maxzoom\": 22"))
        assertFalse(satellite.contains("terrarium"))
        assertFalse(satellite.contains("terrain"))
    }

    @Test
    fun `style resolution follows theme only without explicit preference`() {
        assertEquals(MapStylePreset.DARK_COLORFUL, resolveMapStylePreset(null, isDark = true))
        assertEquals(MapStylePreset.LIBERTY, resolveMapStylePreset(null, isDark = false))
        assertEquals(MapStylePreset.SATELLITE, resolveMapStylePreset(MapStylePreset.SATELLITE, isDark = true))
        assertEquals(MapStylePreset.LIBERTY, resolveMapStylePreset(MapStylePreset.LIBERTY, isDark = true))
    }

    @Test
    fun `map photo point stores precomputed year month`() {
        val point = point(cloudId = "cloud-a", latitude = 52.37, longitude = 4.91, yearMonth = 202405)

        assertEquals("cloud-a", point.cloudId)
        assertEquals(52.37, point.latitude, 0.0)
        assertEquals(4.91, point.longitude, 0.0)
        assertEquals(202405, point.yearMonth)
    }

    @Test
    fun `date filtering returns all without bounds and applies month bounds inclusively`() {
        val january = point("jan", sortTimestamp = utcMillis(2024, 1, 10), yearMonth = 202401)
        val february = point("feb", sortTimestamp = utcMillis(2024, 2, 10), yearMonth = 202402)
        val march = point("mar", sortTimestamp = utcMillis(2024, 3, 10), yearMonth = 202403)

        assertEquals(
            listOf("jan", "feb", "mar"),
            filterMapPointsByDateRange(listOf(january, february, march), null, null).map { it.cloudId },
        )
        assertEquals(
            listOf("feb", "mar"),
            filterMapPointsByDateRange(
                listOf(january, february, march),
                startDate = LocalDate.of(2024, 2, 15),
                endDate = null,
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ).map { it.cloudId },
        )
        assertEquals(
            listOf("feb"),
            filterMapPointsByDateRange(
                listOf(january, february, march),
                startDate = LocalDate.of(2024, 2, 15),
                endDate = LocalDate.of(2024, 2, 1),
                startGranularity = DateFilterGranularity.MONTH,
                endGranularity = DateFilterGranularity.MONTH,
            ).map { it.cloudId },
        )
    }

    @Test
    fun `day filtering uses wall clock date from timestamp and timezone offset`() {
        val timestamp = utcMillis(2024, 5, 1, hour = 23, minute = 30)
        val localNextDay = point(
            "next-day",
            sortTimestamp = timestamp,
            timezoneOffsetMinutes = 60,
            yearMonth = 202405,
        )
        val missingTimestamp = point("missing", sortTimestamp = 0L, timezoneOffsetMinutes = 0, yearMonth = 202405)

        assertEquals(
            listOf("next-day"),
            filterMapPointsByDateRange(
                listOf(localNextDay, missingTimestamp),
                startDate = LocalDate.of(2024, 5, 2),
                endDate = LocalDate.of(2024, 5, 2),
                startGranularity = DateFilterGranularity.DAY,
                endGranularity = DateFilterGranularity.DAY,
            ).map { it.cloudId },
        )
        assertTrue(
            filterMapPointsByDateRange(
                listOf(localNextDay),
                startDate = null,
                endDate = LocalDate.of(2024, 5, 1),
                startGranularity = DateFilterGranularity.DAY,
                endGranularity = DateFilterGranularity.DAY,
            ).isEmpty(),
        )
    }

    @Test
    fun `available months are distinct ascending and derive missing year month from timestamp`() {
        val points = listOf(
            point("mar", sortTimestamp = utcMillis(2024, 3, 2), yearMonth = 202403),
            point("jan", sortTimestamp = utcMillis(2024, 1, 2), yearMonth = 202401),
            point("mar-dup", sortTimestamp = utcMillis(2024, 3, 3), yearMonth = 202403),
            point("feb", sortTimestamp = utcMillis(2024, 2, 2), yearMonth = 0),
            point("none", sortTimestamp = 0L, yearMonth = 0),
        )

        assertEquals(
            listOf(YearMonth.of(2024, 1), YearMonth.of(2024, 2), YearMonth.of(2024, 3)),
            deriveAvailableMapMonths(points),
        )
        assertEquals(
            mapOf(
                YearMonth.of(2024, 1) to 1,
                YearMonth.of(2024, 2) to 1,
                YearMonth.of(2024, 3) to 2,
            ),
            deriveMapMonthCounts(points),
        )
    }

    @Test
    fun `bounds filtering handles normal and anti meridian boxes inclusively`() {
        val inside = point("inside", latitude = 52.0, longitude = 5.0)
        val edge = point("edge", latitude = 51.0, longitude = 4.0)
        val outsideLat = point("outside-lat", latitude = 60.0, longitude = 5.0)
        val outsideLon = point("outside-lon", latitude = 52.0, longitude = 10.0)

        assertEquals(
            listOf("inside", "edge"),
            filterMapPointsByBounds(listOf(inside, edge, outsideLat, outsideLon), 4.0, 51.0, 6.0, 53.0)
                .map { it.cloudId },
        )

        val westSide = point("west", latitude = 10.0, longitude = 175.0)
        val eastSide = point("east", latitude = 10.0, longitude = -175.0)
        val middle = point("middle", latitude = 10.0, longitude = 0.0)
        assertEquals(
            listOf("west", "east"),
            filterMapPointsByBounds(listOf(westSide, eastSide, middle), 170.0, -20.0, -170.0, 20.0)
                .map { it.cloudId },
        )

        assertTrue(filterMapPointsByBounds(listOf(inside), 0.0, 60.0, 10.0, 50.0).isEmpty())
    }

    @Test
    fun `initial camera handles focus empty single and multiple points`() {
        val points = listOf(
            point("a", latitude = 52.0, longitude = 4.0),
            point("b", latitude = 48.0, longitude = 2.0),
            point("c", latitude = 55.0, longitude = 10.0),
        )

        val focusBounds = MapBounds(west = 19.9, south = 36.4, east = 26.6, north = 40.6)
        assertEquals(
            MapInitialCamera.FitBounds(bounds = focusBounds, paddingPx = 80, maxZoom = 14.0),
            computeInitialMapCamera(
                points = points,
                focusLatitude = 52.37,
                focusLongitude = 4.91,
                focusBounds = focusBounds,
            ),
        )
        assertEquals(
            MapInitialCamera.Center(latitude = 52.37, longitude = 4.91, zoom = 16.0),
            computeInitialMapCamera(points, focusLatitude = 52.37, focusLongitude = 4.91),
        )
        assertEquals(
            MapInitialCamera.Center(latitude = 40.0, longitude = 0.0, zoom = 3.0),
            computeInitialMapCamera(emptyList()),
        )
        assertEquals(
            MapInitialCamera.Center(latitude = 52.0, longitude = 4.0, zoom = 11.0),
            computeInitialMapCamera(listOf(points.first())),
        )
        assertEquals(
            MapInitialCamera.FitBounds(
                bounds = MapBounds(west = 2.0, south = 48.0, east = 10.0, north = 55.0),
                paddingPx = 80,
                maxZoom = 14.0,
            ),
            computeInitialMapCamera(points),
        )
    }

    @Test
    fun `co-located coordinates helper handles empty single tight spread and anti meridian`() {
        assertTrue(areMapCoordinatesCoLocated(emptyList()))
        assertTrue(areMapCoordinatesCoLocated(listOf(52.37000 to 4.90000)))
        assertTrue(
            areMapCoordinatesCoLocated(
                listOf(
                    52.37000 to 4.90000,
                    52.37003 to 4.90004,
                ),
            ),
        )
        assertFalse(
            areMapCoordinatesCoLocated(
                listOf(
                    52.37000 to 4.90000,
                    52.37100 to 4.90000,
                ),
            ),
        )
        assertTrue(
            areMapCoordinatesCoLocated(
                listOf(
                    10.0 to 179.99999,
                    10.0 to -179.99999,
                ),
            ),
        )
        assertFalse(
            areMapCoordinatesCoLocated(
                listOf(
                    10.0 to 179.9,
                    10.0 to -179.9,
                ),
            ),
        )
    }

    @Test
    fun `feature collection preserves order and carries only minimal properties`() {
        val collection = buildMapPhotoFeatureCollection(
            listOf(
                point("cloud-a", latitude = 52.0, longitude = 4.0, isVideo = true, hasThumbnails = false, ratio = 1.5f),
                point("cloud-b", latitude = 48.0, longitude = 2.0),
            ),
        )

        val features = requireNotNull(collection.features())
        assertEquals(listOf("cloud-a", "cloud-b"), features.map { it.getStringProperty("id") })
        val first = features.first()
        val coordinates = (first.geometry() as org.maplibre.geojson.Point).coordinates()
        assertEquals(4.0, coordinates[0], 0.0)
        assertEquals(52.0, coordinates[1], 0.0)
        assertEquals(true, first.getBooleanProperty("isVideo"))
        assertEquals(false, first.getBooleanProperty("hasThumbnails"))
        assertEquals(setOf("id", "isVideo", "hasThumbnails"), requireNotNull(first.properties()).keySet())
    }

    @Test
    fun `heatmap constants match configured values`() {
        assertEquals(13, MapHeatmapConfig.pointMinZoom)
        assertEquals(16, MapHeatmapConfig.heatmapMaxZoom)
        assertEquals(
            listOf(
                0.0 to 0.010,
                4.0 to 0.015,
                6.0 to 0.028,
                8.0 to 0.055,
                10.0 to 0.11,
                12.0 to 0.22,
                14.0 to 0.45,
            ),
            MapHeatmapConfig.intensity,
        )
        assertEquals(
            listOf(
                0.0 to 12.0,
                4.0 to 16.0,
                6.0 to 19.0,
                8.0 to 22.0,
                11.0 to 24.0,
                16.0 to 20.0,
            ),
            MapHeatmapConfig.radius,
        )
        assertEquals(listOf(0.0 to 0.95, 12.0 to 0.92, 16.0 to 0.0), MapHeatmapConfig.opacity)
        assertEquals(
            listOf(
                0.0 to "rgba(0, 0, 0, 0)",
                0.015 to "rgba(145, 102, 242, 0.46)",
                0.06 to "rgba(104, 138, 248, 0.54)",
                0.16 to "rgba(88, 202, 232, 0.58)",
                0.34 to "rgba(242, 224, 96, 0.62)",
                0.58 to "rgba(246, 150, 128, 0.66)",
                0.82 to "rgba(222, 108, 182, 0.70)",
                1.0 to "rgba(196, 94, 178, 0.74)",
            ),
            MapHeatmapConfig.colorStops,
        )
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long = java.time.LocalDate.of(year, month, day)
        .atTime(hour, minute)
        .toInstant(java.time.ZoneOffset.UTC)
        .toEpochMilli()
}
