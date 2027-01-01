package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.time.LocalDate
import java.time.YearMonth

@Immutable
enum class MapLayerMode(val storageKey: String) {
    MARKERS("markers"),
    DOTS("dots"),
    HEATMAP("heatmap"),
    ;

    companion object {
        val Default = MARKERS

        fun fromStorageKey(key: String?): MapLayerMode = entries.firstOrNull { it.storageKey == key } ?: Default
    }
}

@Immutable
enum class MapStylePreset(
    val storageKey: String,
    val styleUrl: String?,
    val glyphFont: String,
    val isDark: Boolean,
) {
    LIBERTY(
        storageKey = "liberty",
        styleUrl = "https://tiles.openfreemap.org/styles/liberty",
        glyphFont = "Noto Sans Bold",
        isDark = false,
    ),
    DARK_COLORFUL(
        storageKey = "dark_colorful",
        styleUrl = "https://tiles.versatiles.org/assets/styles/eclipse/style.json",
        glyphFont = "noto_sans_bold",
        isDark = true,
    ),
    SATELLITE(
        storageKey = "satellite",
        styleUrl = null,
        glyphFont = "Noto Sans Bold",
        isDark = true,
    ),
    ;

    companion object {
        fun fromStorageKey(key: String?): MapStylePreset? = entries.firstOrNull { it.storageKey == key }

        fun defaultForDarkTheme(isDark: Boolean): MapStylePreset = if (isDark) DARK_COLORFUL else LIBERTY
    }
}

fun resolveMapStylePreset(preferred: MapStylePreset?, isDark: Boolean): MapStylePreset = preferred ?: MapStylePreset.defaultForDarkTheme(isDark)

val SATELLITE_STYLE_JSON: String = """
    {
      "version": 8,
      "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
      "sources": {
        "satellite": {
          "type": "raster",
          "tiles": [
            "https://mt0.google.com/vt/lyrs=s&x={x}&y={y}&z={z}",
            "https://mt1.google.com/vt/lyrs=s&x={x}&y={y}&z={z}",
            "https://mt2.google.com/vt/lyrs=s&x={x}&y={y}&z={z}",
            "https://mt3.google.com/vt/lyrs=s&x={x}&y={y}&z={z}"
          ],
          "tileSize": 256,
          "maxzoom": 22,
          "attribution": "Imagery © Google"
        }
      },
      "layers": [
        {
          "id": "satellite",
          "type": "raster",
          "source": "satellite"
        }
      ]
    }
""".trimIndent()

@Immutable
data class MapPhotoPoint(
    val cloudId: String,
    val latitude: Double,
    val longitude: Double,
    val isVideo: Boolean,
    val hasThumbnails: Boolean,
    val durationMs: Int? = null,
    val ratio: Float = 1f,
    val sortTimestamp: Long = 0L,
    val timezoneOffsetMinutes: Int = 0,
    val yearMonth: Int = 0,
)

@Immutable
data class MapBounds(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

@Immutable
sealed interface MapInitialCamera {
    @Immutable
    data class Center(
        val latitude: Double,
        val longitude: Double,
        val zoom: Double,
    ) : MapInitialCamera

    @Immutable
    data class FitBounds(
        val bounds: MapBounds,
        val paddingPx: Int = 80,
        val maxZoom: Double = 14.0,
    ) : MapInitialCamera
}

fun filterMapPointsByDateRange(
    points: List<MapPhotoPoint>,
    startDate: LocalDate?,
    endDate: LocalDate?,
    startGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
    endGranularity: DateFilterGranularity = DateFilterGranularity.MONTH,
): ImmutableList<MapPhotoPoint> {
    if (startDate == null && endDate == null) return points.toImmutableList()

    return points.filter { point ->
        val matchesStart = startDate == null || when (startGranularity) {
            DateFilterGranularity.MONTH -> pointYearMonth(point)?.let { !it.isBefore(YearMonth.from(startDate)) } ?: false
            DateFilterGranularity.DAY -> pointLocalDate(point)?.let { !it.isBefore(startDate) } ?: false
        }
        val matchesEnd = endDate == null || when (endGranularity) {
            DateFilterGranularity.MONTH -> pointYearMonth(point)?.let { !it.isAfter(YearMonth.from(endDate)) } ?: false
            DateFilterGranularity.DAY -> pointLocalDate(point)?.let { !it.isAfter(endDate) } ?: false
        }
        matchesStart && matchesEnd
    }.toImmutableList()
}

fun deriveMapMonthCounts(points: List<MapPhotoPoint>): ImmutableMap<YearMonth, Int> {
    if (points.isEmpty()) return persistentMapOf()
    // Group by packed YYYYMM Int first so we only instantiate YearMonth for unique months.
    val countsByInt = HashMap<Int, Int>()
    for (point in points) {
        val ym = pointYearMonthInt(point) ?: continue
        countsByInt[ym] = (countsByInt[ym] ?: 0) + 1
    }
    if (countsByInt.isEmpty()) return persistentMapOf()
    val sorted = LinkedHashMap<YearMonth, Int>(countsByInt.size)
    countsByInt.keys.sorted().forEach { ym ->
        sorted[YearMonth.of(ym / 100, ym % 100)] = countsByInt.getValue(ym)
    }
    return sorted.toImmutableMap()
}

fun deriveAvailableMapMonths(points: List<MapPhotoPoint>): ImmutableList<YearMonth> = deriveMapMonthCounts(points)
    .keys
    .toImmutableList()

fun filterMapPointsByBounds(
    points: List<MapPhotoPoint>,
    west: Double,
    south: Double,
    east: Double,
    north: Double,
): ImmutableList<MapPhotoPoint> {
    if (south > north) return persistentListOf()
    return points.filter { point ->
        val inLatitude = point.latitude in south..north
        val inLongitude = if (west <= east) {
            point.longitude in west..east
        } else {
            point.longitude >= west || point.longitude <= east
        }
        inLatitude && inLongitude
    }.toImmutableList()
}

fun computeInitialMapCamera(
    points: List<MapPhotoPoint>,
    focusLatitude: Double? = null,
    focusLongitude: Double? = null,
    focusBounds: MapBounds? = null,
): MapInitialCamera {
    if (focusBounds != null) {
        return MapInitialCamera.FitBounds(bounds = focusBounds)
    }
    if (focusLatitude != null && focusLongitude != null) {
        return MapInitialCamera.Center(latitude = focusLatitude, longitude = focusLongitude, zoom = 16.0)
    }
    if (points.isEmpty()) {
        return MapInitialCamera.Center(latitude = 40.0, longitude = 0.0, zoom = 3.0)
    }
    if (points.size == 1) {
        val point = points.first()
        return MapInitialCamera.Center(latitude = point.latitude, longitude = point.longitude, zoom = 11.0)
    }
    return MapInitialCamera.FitBounds(
        bounds = MapBounds(
            west = points.minOf { it.longitude },
            south = points.minOf { it.latitude },
            east = points.maxOf { it.longitude },
            north = points.maxOf { it.latitude },
        ),
    )
}

fun areMapCoordinatesCoLocated(
    coordinates: List<Pair<Double, Double>>,
    epsilonDegrees: Double = CO_LOCATED_DEGREES_EPS,
): Boolean {
    if (coordinates.size < 2) return true
    val minLat = coordinates.minOf { it.first }
    val maxLat = coordinates.maxOf { it.first }
    val minLon = coordinates.minOf { it.second }
    val maxLon = coordinates.maxOf { it.second }
    if (maxLat - minLat > epsilonDegrees) return false
    val lonSpan = maxLon - minLon
    return lonSpan <= epsilonDegrees || (360.0 - lonSpan) <= epsilonDegrees
}

const val CO_LOCATED_DEGREES_EPS = 5e-5

fun buildMapPhotoFeatureCollection(points: List<MapPhotoPoint>): FeatureCollection = FeatureCollection.fromFeatures(
    points.map { point ->
        Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).apply {
            addStringProperty("id", point.cloudId)
            addBooleanProperty("isVideo", point.isVideo)
            addBooleanProperty("hasThumbnails", point.hasThumbnails)
        }
    },
)

object MapHeatmapConfig {
    val pointMinZoom: Int = 13
    val heatmapMaxZoom: Int = 16

    val intensity: List<Pair<Double, Double>> = listOf(
        0.0 to 0.018,
        4.0 to 0.028,
        6.0 to 0.045,
        8.0 to 0.08,
        10.0 to 0.15,
        12.0 to 0.28,
        14.0 to 0.55,
    )

    val radius: List<Pair<Double, Double>> = listOf(
        0.0 to 10.0,
        5.0 to 16.0,
        8.0 to 20.0,
        11.0 to 24.0,
        16.0 to 20.0,
    )

    val opacity: List<Pair<Double, Double>> = listOf(
        0.0 to 0.88,
        12.0 to 0.85,
        16.0 to 0.0,
    )

    // Google Photos-inspired ramp: front-loaded so sparse points remain softly visible as
    // translucent lavender while dense clusters transition smoothly through cyan, yellow,
    // and coral to soft magenta-pink without saturating into flat red plateaus.
    val colorStops: List<Pair<Double, String>> = listOf(
        0.0 to "rgba(0, 0, 0, 0)",
        0.012 to "rgba(135, 98, 240, 0.40)",
        0.05 to "rgba(102, 132, 248, 0.48)",
        0.13 to "rgba(80, 200, 236, 0.54)",
        0.27 to "rgba(158, 234, 128, 0.58)",
        0.46 to "rgba(255, 224, 78, 0.62)",
        0.70 to "rgba(255, 138, 108, 0.68)",
        1.0 to "rgba(226, 86, 178, 0.72)",
    )
}

private fun pointYearMonthInt(point: MapPhotoPoint): Int? {
    if (point.yearMonth > 0) {
        val month = point.yearMonth % 100
        if (month in 1..12) return point.yearMonth
    }
    if (point.sortTimestamp <= 0L) return null
    val computed = computeYearMonth(point.sortTimestamp, point.timezoneOffsetMinutes)
    if (computed <= 0) return null
    val month = computed % 100
    return computed.takeIf { month in 1..12 }
}

private fun pointYearMonth(point: MapPhotoPoint): YearMonth? {
    val ym = pointYearMonthInt(point) ?: return null
    return YearMonth.of(ym / 100, ym % 100)
}

private fun pointLocalDate(point: MapPhotoPoint): LocalDate? {
    if (point.sortTimestamp <= 0L) return null
    return wallClockLocalDateTime(point.sortTimestamp, point.timezoneOffsetMinutes).toLocalDate()
}
