package dev.ruurd.photos.features.viewer.components

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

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
 * legacy `GCamera:MicroVideo*` format. A W3C DOM walk reads each element's attributes and its
 * child-element text into one local-name-keyed map, so attribute-style and child-element-style
 * serializations both parse regardless of namespace prefixes. Real Pixel files put the item
 * attributes on a `<Container:Item>` child tag and the presentation timestamp on the outer
 * `rdf:Description`.
 *
 * An invalid container range rejects the whole parse (null) so the still photo stays untouched;
 * a missing container item falls through to the legacy format. Malformed XML parses to null.
 */
object MotionPhotoXmpParser {

    // DocumentBuilder is not thread-safe, so reuse one per worker thread instead of re-running
    // DocumentBuilderFactory service discovery on every settled local photo.
    private val documentBuilder = ThreadLocal.withInitial {
        DocumentBuilderFactory.newInstance().apply {
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        }.newDocumentBuilder()
    }

    fun parse(xmp: String?, fileSize: Long): LocalMotionVideo? {
        if (xmp.isNullOrBlank() || fileSize <= 0) return null
        val document = try {
            val builder = documentBuilder.get() ?: return null
            builder.reset()
            builder.parse(ByteArrayInputStream(xmp.toByteArray(Charsets.UTF_8)))
        } catch (_: Exception) {
            return null
        }
        val root = document.documentElement ?: return null

        var containerTimestampMs: Long? = null
        var legacyTimestampMs: Long? = null
        var seenContainer = false
        var containerLength: Long? = null
        var seenLegacy = false
        var legacyOffset: Long? = null

        val pending = ArrayDeque<Element>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val element = pending.removeFirst()

            var semantic: String? = null
            var mime: String? = null
            var lengthStr: String? = null
            var microVideo: String? = null
            var microVideoOffsetStr: String? = null
            var containerTsStr: String? = null
            var legacyTsStr: String? = null

            val attributes = element.attributes
            for (i in 0 until attributes.length) {
                val attribute = attributes.item(i) ?: continue
                val value = attribute.nodeValue
                when (localName(attribute.nodeName)) {
                    SEMANTIC -> if (semantic == null) semantic = value
                    MIME -> if (mime == null) mime = value
                    LENGTH -> if (lengthStr == null) lengthStr = value
                    MICRO_VIDEO -> if (microVideo == null) microVideo = value
                    MICRO_VIDEO_OFFSET -> if (microVideoOffsetStr == null) microVideoOffsetStr = value
                    CONTAINER_TIMESTAMP -> if (containerTsStr == null) containerTsStr = value
                    MICRO_VIDEO_TIMESTAMP -> if (legacyTsStr == null) legacyTsStr = value
                }
            }

            val children = element.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i) ?: continue
                if (child.nodeType != Node.ELEMENT_NODE) continue
                val childElement = child as Element
                pending.addLast(childElement)
                val key = localName(childElement.nodeName)
                if (key == SEMANTIC || key == MIME || key == LENGTH ||
                    key == MICRO_VIDEO || key == MICRO_VIDEO_OFFSET ||
                    key == CONTAINER_TIMESTAMP || key == MICRO_VIDEO_TIMESTAMP
                ) {
                    val text = childElement.textContent?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (key) {
                            SEMANTIC -> if (semantic == null) semantic = text
                            MIME -> if (mime == null) mime = text
                            LENGTH -> if (lengthStr == null) lengthStr = text
                            MICRO_VIDEO -> if (microVideo == null) microVideo = text
                            MICRO_VIDEO_OFFSET -> if (microVideoOffsetStr == null) microVideoOffsetStr = text
                            CONTAINER_TIMESTAMP -> if (containerTsStr == null) containerTsStr = text
                            MICRO_VIDEO_TIMESTAMP -> if (legacyTsStr == null) legacyTsStr = text
                        }
                    }
                }
            }

            // The container format carries `MotionPhotoPresentationTimestampUs`, the legacy
            // format `MicroVideoPresentationTimestampUs`; both are microseconds.
            if (containerTimestampMs == null) {
                val raw = containerTsStr?.toLongOrNull()
                if (raw != null && raw > 0L) containerTimestampMs = raw / 1_000L
            }
            if (legacyTimestampMs == null) {
                val raw = legacyTsStr?.toLongOrNull()
                if (raw != null && raw > 0L) legacyTimestampMs = raw / 1_000L
            }

            if (!seenContainer && semantic == MOTION_PHOTO) {
                seenContainer = true
                val parsedLength = lengthStr?.toLongOrNull()
                if (mime?.lowercase() == VIDEO_MIME && parsedLength != null && parsedLength in 1..fileSize) {
                    containerLength = parsedLength
                }
            }

            if (!seenLegacy && microVideo == MICRO_VIDEO_FLAG) {
                seenLegacy = true
                val parsedOffset = microVideoOffsetStr?.toLongOrNull()
                if (parsedOffset != null && parsedOffset in 1..fileSize) {
                    legacyOffset = parsedOffset
                }
            }
        }

        val targetMs = containerTimestampMs ?: legacyTimestampMs
        if (seenContainer) {
            val length = containerLength ?: return null
            return LocalMotionVideo(startOffset = fileSize - length, length = length, targetMs = targetMs)
        }
        if (seenLegacy) {
            val offset = legacyOffset ?: return null
            return LocalMotionVideo(startOffset = fileSize - offset, length = offset, targetMs = targetMs)
        }
        return null
    }

    private fun localName(name: String): String = name.substringAfter(':', name)

    private const val VIDEO_MIME = "video/mp4"
    private const val MOTION_PHOTO = "MotionPhoto"
    private const val MICRO_VIDEO_FLAG = "1"
    private const val SEMANTIC = "Semantic"
    private const val MIME = "Mime"
    private const val LENGTH = "Length"
    private const val MICRO_VIDEO = "MicroVideo"
    private const val MICRO_VIDEO_OFFSET = "MicroVideoOffset"
    private const val CONTAINER_TIMESTAMP = "MotionPhotoPresentationTimestampUs"
    private const val MICRO_VIDEO_TIMESTAMP = "MicroVideoPresentationTimestampUs"
}
