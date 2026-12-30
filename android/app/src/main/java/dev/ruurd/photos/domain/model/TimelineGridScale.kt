package dev.ruurd.photos.domain.model

/**
 * Timeline density, ordered from the smallest tiles to the biggest rows. Pinch-to-zoom walks this
 * list one step at a time, so a pinch-out shows fewer, larger tiles.
 */
enum class TimelineGridScale(val storageKey: String) {
    SMALL_SQUARES("small_squares"),
    NORMAL_SQUARES("normal_squares"),
    JUSTIFIED_SMALL("justified_small"),
    JUSTIFIED_BIG("justified_big"),
    ;

    /** Square tiles use a uniform 1:1 column grid instead of justified rows. */
    val isSquares: Boolean get() = this == SMALL_SQUARES || this == NORMAL_SQUARES

    /** The neighbouring step, clamped at both ends. */
    fun stepped(zoomIn: Boolean): TimelineGridScale {
        val index = entries.indexOf(this) + if (zoomIn) 1 else -1
        return entries[index.coerceIn(entries.indices)]
    }

    companion object {
        val Default = NORMAL_SQUARES

        fun fromStorageKey(
            key: String?,
            fallback: TimelineGridScale = Default,
        ): TimelineGridScale = entries.firstOrNull { it.storageKey == key } ?: fallback
    }
}

/** Viewer types that persist independent grid scales; pinching one never changes another. */
enum class GridScaleViewer(
    val preferenceKey: String,
    val defaultScale: TimelineGridScale,
) {
    TIMELINE("grid_scale", TimelineGridScale.NORMAL_SQUARES),
    ALBUM("grid_scale_album", TimelineGridScale.JUSTIFIED_BIG),
    DEVICE_FOLDER("grid_scale_device_folder", TimelineGridScale.NORMAL_SQUARES),
    BIN("grid_scale_bin", TimelineGridScale.NORMAL_SQUARES),
    CAMERA("grid_scale_camera", TimelineGridScale.NORMAL_SQUARES),
    PERSON("grid_scale_person", TimelineGridScale.JUSTIFIED_SMALL),
    SEARCH("grid_scale_search", TimelineGridScale.NORMAL_SQUARES),
    MAP("grid_scale_map", TimelineGridScale.NORMAL_SQUARES),
    LOCATION("grid_scale_location", TimelineGridScale.NORMAL_SQUARES),
}
