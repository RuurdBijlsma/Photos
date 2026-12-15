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
        val Default = JUSTIFIED_SMALL

        fun fromStorageKey(key: String?): TimelineGridScale = entries.firstOrNull { it.storageKey == key } ?: Default
    }
}
