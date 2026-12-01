package dev.ruurd.photos.core.common

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import dev.ruurd.photos.core.permissions.MediaPermissions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.codec.digest.Blake3
import java.io.InputStream
import java.util.Locale

/** Lowercase 64-char hex BLAKE3 digest plus the exact number of bytes that were read. */
data class Blake3Digest(
    val hash: String,
    val sizeBytes: Long,
)

/**
 * Streaming BLAKE3 over an input stream. Kept separate from the `ContentResolver` plumbing so the
 * digest can be checked against the official test vectors on the JVM.
 */
object Blake3DigestComputer {
    private const val CHUNK_SIZE = 256 * 1024
    private const val DIGEST_BYTES = 32

    suspend fun hash(stream: InputStream): Blake3Digest {
        val hasher = Blake3.initHash()
        val buffer = ByteArray(CHUNK_SIZE)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            // Hashing a multi-GB video must stay cancellable.
            currentCoroutineContext().ensureActive()
            hasher.update(buffer, 0, read)
            total += read
        }
        return Blake3Digest(hash = hasher.doFinalize(DIGEST_BYTES).toHex(), sizeBytes = total)
    }

    private fun ByteArray.toHex(): String {
        val out = StringBuilder(size * 2)
        for (byte in this) {
            out.append(String.format(Locale.US, "%02x", byte.toInt() and 0xFF))
        }
        return out.toString()
    }
}

interface Blake3Hasher {
    /** Digest of the file at [uri]; the length is the number of bytes actually read. */
    suspend fun hash(uri: Uri): Blake3Digest

    suspend fun hash(contentUri: String): Blake3Digest = hash(contentUri.toUri())
}

/**
 * Hashes the original file bytes, not the FUSE-provided ones: without
 * `MediaStore.setRequireOriginal` Android strips GPS EXIF and the digest stops matching the
 * server's `media_item.hash`.
 */
class ContentResolverBlake3Hasher(
    private val context: Context,
    private val dispatchers: AppDispatchers,
) : Blake3Hasher {

    override suspend fun hash(uri: Uri): Blake3Digest = withContext(dispatchers.io) {
        val stream = openOriginalStream(uri)
        stream.use { Blake3DigestComputer.hash(it) }
    }

    private fun openOriginalStream(uri: Uri): InputStream {
        if (MediaPermissions.hasLocationAccess(context)) {
            try {
                return context.contentResolver.openInputStream(MediaStore.setRequireOriginal(uri))
                    ?: throw IllegalStateException("No stream for $uri")
            } catch (_: SecurityException) {
                // Location access was revoked between the check and the read.
            } catch (_: UnsupportedOperationException) {
                // Not a MediaStore URI (e.g. a FileProvider or share-cache file).
            }
        }
        return context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("No stream for $uri")
    }
}
