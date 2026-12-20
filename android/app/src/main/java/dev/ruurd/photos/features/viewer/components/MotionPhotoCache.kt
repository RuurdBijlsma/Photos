package dev.ruurd.photos.features.viewer.components

import android.content.ContentResolver
import android.content.Context
import android.provider.MediaStore
import androidx.core.net.toUri
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.common.SingleFlightGroup
import dev.ruurd.photos.core.permissions.MediaPermissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Cached embedded motion video bytes for local still images. */
interface MotionPhotoCacheStore {
    /** Cached file for the embedded range, copying it out of [uri] on a miss. Null when the range can't be read. */
    suspend fun copyLocalRange(contentResolver: ContentResolver, uri: String, startOffset: Long, length: Long): File?

    /** Drops every cached file for [uri]; an in-flight copy for [uri] is discarded, not published. */
    suspend fun evict(uri: String)

    suspend fun clear()
}

/**
 * `cacheDir/motion_cache/` — embedded motion video bytes copied out of local still image files,
 * keyed by content URI + byte range so repeat playback doesn't re-copy. Concurrent copies of one
 * range share a single read; the directory is an LRU bounded by [maxSizeBytes]. Cleared on
 * sign-out like [dev.ruurd.photos.core.image.ShareCache].
 */
class MotionPhotoCache internal constructor(
    private val directory: File,
    scope: CoroutineScope,
    private val dispatchers: AppDispatchers,
    private val maxSizeBytes: Long,
    private val useRequireOriginal: () -> Boolean = { false },
) : MotionPhotoCacheStore {

    constructor(
        context: Context,
        scope: CoroutineScope,
        dispatchers: AppDispatchers,
        maxSizeBytes: Long = DEFAULT_MAX_SIZE_BYTES,
    ) : this(
        directory = File(context.cacheDir, CACHE_DIR),
        scope = scope,
        dispatchers = dispatchers,
        maxSizeBytes = maxSizeBytes,
        useRequireOriginal = { MediaPermissions.hasLocationAccess(context.applicationContext) },
    )

    private val copies = SingleFlightGroup<String, File?>(scope, dispatchers.io)
    private val trimLock = Any()

    // Monotonic eviction generation per URI prefix, so a copy in flight when its item was edited
    // or deleted publishes nothing without millisecond-clock collisions. Only cleared on clear();
    // entries are tiny and evicts are rare.
    private val evictionCounter = AtomicLong(0L)
    private val evictedAt = ConcurrentHashMap<String, Long>()

    override suspend fun copyLocalRange(
        contentResolver: ContentResolver,
        uri: String,
        startOffset: Long,
        length: Long,
    ): File? = copyManaged(uri, startOffset, length) { part ->
        readLocalRange(contentResolver, uri, startOffset, length, part)
    }

    /**
     * Single-flight, budget-bounded copy around [read]: the hit path touches and returns the
     * cached file, the miss path fills a `.part` sibling via [read] and publishes it under the
     * trim lock. [read] returning false (or the copy being superseded) leaves nothing behind.
     */
    internal suspend fun copyManaged(
        uri: String,
        startOffset: Long,
        length: Long,
        read: suspend (part: File) -> Boolean,
    ): File? {
        val key = keyFor(uri, startOffset, length)
        val dest = File(directory, key)
        val hit = withContext(dispatchers.io) {
            synchronized(trimLock) {
                if (dest.exists() && dest.length() == length) {
                    val now = System.currentTimeMillis()
                    if (now - dest.lastModified() > LRU_TOUCH_INTERVAL_MS) {
                        dest.setLastModified(now)
                    }
                    dest
                } else {
                    null
                }
            }
        }
        if (hit != null) return hit

        return copies.load(key) { _, isCurrent ->
            val startGen = evictionCounter.get()
            directory.mkdirs()
            val part = File(dest.absolutePath + TEMP_SUFFIX)
            val copied = try {
                read(part)
            } catch (_: Exception) {
                false
            }
            if (!copied || !isCurrent() || !currentCoroutineContext().isActive) {
                part.delete()
                null
            } else {
                synchronized(trimLock) {
                    val evicted = evictedAt[evictPrefix(uri)]
                    if (evicted != null && evicted > startGen) {
                        part.delete()
                        null
                    } else {
                        publish(part, dest)
                    }
                }
            }
        }
    }

    override suspend fun evict(uri: String) = withContext(dispatchers.io) {
        val prefix = evictPrefix(uri)
        evictedAt[prefix] = evictionCounter.incrementAndGet()
        copies.cancelIf { it.startsWith(prefix) }
        synchronized(trimLock) {
            directory.listFiles()?.forEach { if (it.name.startsWith(prefix)) it.delete() }
        }
        Unit
    }

    override suspend fun clear() {
        copies.clear()
        withContext(dispatchers.io) {
            synchronized(trimLock) {
                directory.deleteRecursively()
            }
            evictedAt.clear()
            Unit
        }
    }

    private fun publish(part: File, dest: File): File? {
        dest.delete()
        if (!part.renameTo(dest)) {
            part.delete()
            return null
        }
        dest.setLastModified(System.currentTimeMillis())
        trimLocked()
        return dest
    }

    /** Drops the least recently used files until the directory fits [maxSizeBytes]. */
    private fun trimLocked() {
        val files = directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(TEMP_SUFFIX) }
            ?.sortedBy { it.lastModified() }
            ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxSizeBytes) break
            val length = file.length()
            if (file.delete()) total -= length
        }
    }

    /**
     * Seeks the content URI's file descriptor straight to [startOffset] (most providers back it
     * with a seekable fd) and falls back to a skip-based stream copy when the fd can't seek.
     * The stream is never closed here: the descriptor's lifetime belongs to the ParcelFileDescriptor.
     */
    private fun readLocalRange(
        contentResolver: ContentResolver,
        uri: String,
        startOffset: Long,
        length: Long,
        part: File,
    ): Boolean {
        if (startOffset < 0 || length <= 0) return false
        val parsedUri = uri.toUri()
        val originalUri = if (useRequireOriginal()) {
            try {
                MediaStore.setRequireOriginal(parsedUri)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        for (candidate in listOfNotNull(originalUri, parsedUri)) {
            val seeked = try {
                contentResolver.openFileDescriptor(candidate, "r")?.use { pfd ->
                    val channel = FileInputStream(pfd.fileDescriptor).channel
                    part.outputStream().use { output ->
                        channel.position(startOffset)
                        copyFromChannel(channel, length, output)
                    }
                } ?: false
            } catch (_: Exception) {
                false
            }
            if (seeked) return true
            val streamed = try {
                contentResolver.openInputStream(candidate)?.use { input ->
                    part.outputStream().use { output -> copyBounded(input, output, startOffset, length) }
                } ?: false
            } catch (_: Exception) {
                false
            }
            if (streamed) return true
        }
        return false
    }

    // shortcut: URI+range key instead of a content hash; a file replaced in place with an identical
    // range replays stale bytes — upgrade to a content hash only if that is ever observed.
    internal fun keyFor(uri: String, startOffset: Long, length: Long): String = "${sanitizeUri(uri)}_${startOffset}_$length.mp4"

    private fun sanitizeUri(uri: String): String = buildString(uri.length) {
        for (ch in uri) {
            append(if (ch.isLetterOrDigit() || ch in "._-") ch else '_')
        }
    }

    private fun evictPrefix(uri: String): String = "${sanitizeUri(uri)}_"

    internal fun copyFromChannel(channel: ReadableByteChannel, length: Long, output: OutputStream): Boolean {
        val buffer = ByteBuffer.allocate(COPY_CHUNK)
        var written = 0L
        while (written < length) {
            buffer.clear()
            buffer.limit(minOf(COPY_CHUNK.toLong(), length - written).toInt())
            val read = channel.read(buffer)
            if (read <= 0) return false
            output.write(buffer.array(), 0, read)
            written += read
        }
        return true
    }

    companion object {
        private const val CACHE_DIR = "motion_cache"
        private const val TEMP_SUFFIX = ".part"
        private const val COPY_CHUNK = 64 * 1024
        private const val LRU_TOUCH_INTERVAL_MS = 60_000L
        const val DEFAULT_MAX_SIZE_BYTES = 100L * 1024 * 1024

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
