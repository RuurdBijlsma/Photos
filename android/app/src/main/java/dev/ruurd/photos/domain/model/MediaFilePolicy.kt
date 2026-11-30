package dev.ruurd.photos.domain.model

import java.net.URLDecoder
import java.util.Locale

/** Filenames and extensions the share/copy staging needs when `/item` is not loaded yet. */
object MediaFileNames {

    private val FILENAME_STAR_REGEX =
        Regex("""filename\*\s*=\s*(?:[^']*'[^']*')?([^;]+)""", RegexOption.IGNORE_CASE)
    private val FILENAME_REGEX =
        Regex("""filename\s*=\s*("[^"]+"|[^;]+)""", RegexOption.IGNORE_CASE)
    private val UNSAFE_STEM_CHARS_REGEX = Regex("[^\\p{L}\\p{N}._-]")
    private val UNSAFE_EXT_CHARS_REGEX = Regex("[^A-Za-z0-9]")

    private val MIME_EXTENSIONS = mapOf(
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "image/avif" to "avif",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/tiff" to "tiff",
        "image/x-tga" to "tga",
        "video/mp4" to "mp4",
        "video/quicktime" to "mov",
        "video/webm" to "webm",
        "video/x-matroska" to "mkv",
    )

    fun extensionFor(mimeType: String?): String? = MIME_EXTENSIONS[mimeType?.lowercase(Locale.US)]

    /**
     * TUS `filename` metadata: the provider's display name when it has one, always with a real
     * extension so the server never ingests a `.bin`.
     */
    fun uploadName(
        displayName: String?,
        mediaId: String,
        isVideo: Boolean,
        mimeType: String?,
    ): String {
        if (displayName.isNullOrBlank()) return fallbackName(mediaId, isVideo, mimeType)
        val sanitized = sanitize(displayName, isVideo, mimeType)
        // sanitize() only knows the MIME table; an exotic type would come out as ".bin".
        if (!sanitized.endsWith(".bin")) return sanitized
        val extension = extensionFor(mimeType) ?: if (isVideo) "mp4" else "jpg"
        return "${sanitized.removeSuffix(".bin")}.$extension"
    }

    /**
     * `"photo_$cloudId.jpg"` / `"video_$cloudId.mp4"`, or the extension the MIME type implies.
     */
    fun fallbackName(cloudId: String, isVideo: Boolean, mimeType: String?): String {
        val extension = extensionFor(mimeType) ?: if (isVideo) "mp4" else "jpg"
        val prefix = if (isVideo) "video" else "photo"
        return "${prefix}_$cloudId.$extension"
    }

    /** Extracts a filename from a `Content-Disposition` header (`filename*=` preferred over `filename=`). */
    fun parseContentDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val extMatch = FILENAME_STAR_REGEX.find(header)
        if (extMatch != null) {
            val encoded = extMatch.groupValues[1].trim().trim('"').replace("+", "%2B")
            val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded
        }
        val plain = FILENAME_REGEX.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        return plain?.takeIf { it.isNotBlank() }
    }

    /** Strips path separators and unsafe characters so a server-supplied name stays inside the cache directory. */
    fun sanitize(fileName: String, isVideo: Boolean, mimeType: String?): String {
        val raw = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (raw.isEmpty()) return fallbackName("media", isVideo, mimeType)

        val dotIndex = raw.lastIndexOf('.')
        val hasExtension = dotIndex > 0 && dotIndex < raw.lastIndex
        val rawStem = if (hasExtension) raw.substring(0, dotIndex) else raw
        val rawExt = if (hasExtension) raw.substring(dotIndex + 1) else null

        val cleanStem = rawStem
            .replace(UNSAFE_STEM_CHARS_REGEX, "_")
            .trim('.', '_')
        val cleanExt = rawExt
            ?.replace(UNSAFE_EXT_CHARS_REGEX, "")
            ?.takeIf { it.isNotEmpty() }
            ?: extensionFor(mimeType)
            ?: "bin"

        if (cleanStem.isEmpty()) {
            val prefix = if (isVideo) "video" else "photo"
            return "${prefix}_media.$cleanExt"
        }
        return "$cleanStem.$cleanExt"
    }
}

/**
 * 2B downloads `/api/photos/{cloudId}/download` into `full_res_cache` for cloud-only stills so
 * Telephoto can subsample them. Originals that Coil cannot subsample (TIFF/TGA) and items whose
 * source file is missing on the server are skipped; videos are streamed by the player in 2C.
 */
object FullResEligibility {

    private val DECODABLE_MIME_TYPES = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp",
        "image/gif",
        "image/avif",
        "image/heic",
        "image/heif",
    )

    fun shouldFetchFullRes(
        isVideo: Boolean,
        mimeType: String?,
        missingSince: String?,
    ): Boolean {
        if (isVideo) return false
        if (missingSince != null) return false
        return mimeType?.lowercase(Locale.US) in DECODABLE_MIME_TYPES
    }
}
