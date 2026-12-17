package dev.ruurd.photos.features.viewer.components

/**
 * Embedded motion video located inside a local still image file, parsed from its XMP packet.
 * The video bytes are the tail of the file: `[startOffset, startOffset + length)`.
 */
data class LocalMotionVideo(
    val startOffset: Long,
    val length: Long,
    /** Presentation timestamp in milliseconds, or null when the XMP carries none. */
    val targetMs: Long?,
)

/**
 * Pure parser for motion photo XMP packets: the new `Container:Directory` container format and the
 * legacy `GCamera:MicroVideo*` format. Attribute namespace prefixes are matched optionally because
 * serialization varies across devices; real Pixel files put the item attributes on a
 * `<Container:Item>` child tag and the presentation timestamp on the outer `rdf:Description`.
 *
 * An invalid container range rejects the whole parse (null) so the still photo stays untouched;
 * a missing container item falls through to the legacy format.
 */
object MotionPhotoXmpParser {

    fun parse(xmp: String?, fileSize: Long): LocalMotionVideo? {
        if (xmp.isNullOrBlank() || fileSize <= 0) return null
        val targetMs = parseTargetMs(xmp)

        val motionItemTag = TAG_REGEX.findAll(xmp).firstOrNull { MOTION_PHOTO_SEMANTIC.containsMatchIn(it.value) }
        if (motionItemTag != null) {
            val tag = motionItemTag.value
            val mime = MIME_REGEX.find(tag)?.groupValues?.get(1)
            val length = LENGTH_REGEX.find(tag)?.groupValues?.get(1)?.toLongOrNull()
            if (mime != "video/mp4" || length == null || length !in 1..fileSize) return null
            return LocalMotionVideo(startOffset = fileSize - length, length = length, targetMs = targetMs)
        }

        if (!MICRO_VIDEO_FLAG.containsMatchIn(xmp)) return null
        val offset = MICRO_VIDEO_OFFSET_REGEX.find(xmp)?.groupValues?.get(1)?.toLongOrNull() ?: return null
        if (offset !in 1..fileSize) return null
        return LocalMotionVideo(startOffset = fileSize - offset, length = offset, targetMs = targetMs)
    }

    // The container format carries `MotionPhotoPresentationTimestampUs`, the legacy format
    // `MicroVideoPresentationTimestampUs`; both are microseconds.
    private fun parseTargetMs(xmp: String): Long? {
        val raw = TIMESTAMP_REGEX.find(xmp)?.groupValues?.get(1)?.toLongOrNull()
            ?: MICRO_VIDEO_TIMESTAMP_REGEX.find(xmp)?.groupValues?.get(1)?.toLongOrNull()
        return raw?.let { it / 1_000L }
    }

    private const val PREFIX = """(?:[A-Za-z_][\w.-]*:)?"""
    private val TAG_REGEX = Regex("<[^>]*>")
    private val MOTION_PHOTO_SEMANTIC = Regex("""${PREFIX}Semantic\s*=\s*["']MotionPhoto["']""")
    private val LENGTH_REGEX = Regex("""${PREFIX}Length\s*=\s*["'](\d+)["']""")
    private val MIME_REGEX = Regex("""${PREFIX}Mime\s*=\s*["']([^"']+)["']""")
    private val TIMESTAMP_REGEX = Regex("""${PREFIX}MotionPhotoPresentationTimestampUs\s*=\s*["'](\d+)["']""")
    private val MICRO_VIDEO_TIMESTAMP_REGEX = Regex("""${PREFIX}MicroVideoPresentationTimestampUs\s*=\s*["'](\d+)["']""")
    private val MICRO_VIDEO_FLAG = Regex("""${PREFIX}MicroVideo\s*=\s*["']1["']""")
    private val MICRO_VIDEO_OFFSET_REGEX = Regex("""${PREFIX}MicroVideoOffset\s*=\s*["'](\d+)["']""")
}
