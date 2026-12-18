package dev.ruurd.photos.features.viewer.components

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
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

    fun parse(xmp: String?, fileSize: Long): LocalMotionVideo? {
        if (xmp.isNullOrBlank() || fileSize <= 0) return null
        val document = try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            }
            factory.newDocumentBuilder()
                .parse(ByteArrayInputStream(xmp.toByteArray(Charsets.UTF_8)))
        } catch (_: Exception) {
            return null
        }
        val targetMs = parseTargetMs(document)

        for (element in elements(document)) {
            val values = elementValues(element)
            if (values[SEMANTIC] == MOTION_PHOTO) {
                val mime = values[MIME]?.lowercase()
                val length = values[LENGTH]?.toLongOrNull()
                if (mime != VIDEO_MIME || length == null || length !in 1..fileSize) return null
                return LocalMotionVideo(startOffset = fileSize - length, length = length, targetMs = targetMs)
            }
        }

        for (element in elements(document)) {
            val values = elementValues(element)
            if (values[MICRO_VIDEO] != MICRO_VIDEO_FLAG) continue
            val offset = values[MICRO_VIDEO_OFFSET]?.toLongOrNull() ?: return null
            if (offset !in 1..fileSize) return null
            return LocalMotionVideo(startOffset = fileSize - offset, length = offset, targetMs = targetMs)
        }
        return null
    }

    // The container format carries `MotionPhotoPresentationTimestampUs`, the legacy format
    // `MicroVideoPresentationTimestampUs`; both are microseconds.
    private fun parseTargetMs(document: Document): Long? {
        for (timestampTag in listOf(CONTAINER_TIMESTAMP, MICRO_VIDEO_TIMESTAMP)) {
            for (element in elements(document)) {
                val raw = elementValues(element)[timestampTag]?.toLongOrNull()
                if (raw != null && raw > 0L) return raw / 1_000L
            }
        }
        return null
    }

    private fun elements(document: Document): Sequence<Element> = sequence {
        val root = document.documentElement ?: return@sequence
        val pending = ArrayDeque<Element>()
        pending.addLast(root)
        while (pending.isNotEmpty()) {
            val element = pending.removeFirst()
            yield(element)
            val children = element.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child?.nodeType == Node.ELEMENT_NODE) pending.addLast(child as Element)
            }
        }
    }

    /** Attributes and direct child-element text merged by local name; attributes win on duplicates. */
    private fun elementValues(element: Element): Map<String, String> {
        val values = HashMap<String, String>()
        val attributes = element.attributes
        for (i in 0 until attributes.length) {
            val attribute = attributes.item(i) ?: continue
            values.putIfAbsent(localName(attribute.nodeName), attribute.nodeValue)
        }
        val children = element.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) ?: continue
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val text = child.textContent?.trim().orEmpty()
            if (text.isNotEmpty()) values.putIfAbsent(localName(child.nodeName), text)
        }
        return values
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
