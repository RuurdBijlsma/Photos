package dev.ruurd.photos.features.viewer.components

import android.content.ContentResolver
import android.content.Context
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * `cacheDir/motion_cache/` — embedded motion video bytes copied out of local still image files,
 * keyed by content URI + byte range so repeat playback doesn't re-copy. Cleared on sign-out like
 * [dev.ruurd.photos.core.image.ShareCache].
 */
class MotionPhotoCache(context: Context) {
    private val directory = File(context.cacheDir, CACHE_DIR)

    /** Cached file for the embedded range, copying it out of [uri] on a miss. Null when the range can't be read. */
    suspend fun copyLocalRange(contentResolver: ContentResolver, uri: String, startOffset: Long, length: Long): File? = withContext(Dispatchers.IO) {
        val dest = File(directory, keyFor(uri, startOffset, length))
        if (dest.exists() && dest.length() == length) return@withContext dest
        directory.mkdirs()
        val copied = try {
            contentResolver.openInputStream(uri.toUri())?.use { copyRange(it, startOffset, length, dest) }
        } catch (_: Exception) {
            false
        } ?: false
        if (copied) dest else null
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        directory.deleteRecursively()
    }

    // shortcut: URI+range key instead of a content hash; a file replaced in place with an identical
    // range replays stale bytes — upgrade to a content hash only if that is ever observed.
    internal fun keyFor(uri: String, startOffset: Long, length: Long): String = uri.map { if (it.isLetterOrDigit() || it in "._-") it else '_' }.joinToString("") + "_${startOffset}_$length.mp4"

    companion object {
        private const val CACHE_DIR = "motion_cache"
        private const val TEMP_SUFFIX = ".part"
        private const val COPY_CHUNK = 8192

        /**
         * Copies `[startOffset, startOffset + length)` of [input] into [dest] via a `.part` sibling,
         * so a truncated source never leaves a partial file that looks cached. False when the source
         * ends early or the range is invalid; [dest] is only created on success.
         */
        fun copyRange(input: InputStream, startOffset: Long, length: Long, dest: File): Boolean {
            if (startOffset < 0 || length <= 0) return false
            val part = File(dest.absolutePath + TEMP_SUFFIX)
            val copied = try {
                part.outputStream().use { output -> copyBounded(input, output, startOffset, length) }
            } catch (_: Exception) {
                false
            }
            if (!copied) {
                part.delete()
                return false
            }
            if (part.renameTo(dest)) return true
            val renamed = dest.delete() && part.renameTo(dest)
            if (!renamed) part.delete()
            return renamed
        }

        private fun copyBounded(input: InputStream, output: OutputStream, startOffset: Long, length: Long): Boolean {
            var remaining = startOffset
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0) return false
                remaining -= skipped
            }
            val buffer = ByteArray(COPY_CHUNK)
            var written = 0L
            while (written < length) {
                val toRead = minOf(COPY_CHUNK.toLong(), length - written).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) return false
                output.write(buffer, 0, read)
                written += read
            }
            return true
        }
    }
}
