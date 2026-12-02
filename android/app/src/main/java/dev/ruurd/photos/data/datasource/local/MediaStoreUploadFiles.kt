package dev.ruurd.photos.data.datasource.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.net.toUri
import dev.ruurd.photos.core.network.tus.UploadFile
import dev.ruurd.photos.core.network.tus.UploadSource
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MediaFileNames
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

interface UploadFileResolver {
    fun resolve(mediaId: String, contentUri: String, isVideo: Boolean): UploadFile
}

/**
 * Reads what TUS needs from a `MediaStore` row: display name, MIME type, and a re-openable stream
 * over the original bytes. Room only keeps the columns the scanner uses, so display name and MIME
 * type come from the provider here.
 */
class MediaStoreUploadFiles(private val context: Context) : UploadFileResolver {

    override fun resolve(mediaId: String, contentUri: String, isVideo: Boolean): UploadFile = resolve(mediaId, contentUri.toUri(), isVideo)

    fun resolve(mediaId: String, uri: Uri, isVideo: Boolean): UploadFile {
        val resolver = context.contentResolver
        var displayName: String? = null
        var mimeType: String? = null

        resolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                displayName = cursor.getStringOrNull(MediaStore.MediaColumns.DISPLAY_NAME)
                mimeType = cursor.getStringOrNull(MediaStore.MediaColumns.MIME_TYPE)
            }
        }

        return UploadFile(
            filename = MediaFileNames.uploadName(
                displayName = displayName,
                mediaId = mediaId,
                isVideo = isVideo,
                mimeType = mimeType,
            ),
            mimeType = mimeType,
            source = ContentResolverUploadSource(
                resolver = resolver,
                uri = uri,
                // Without ACCESS_MEDIA_LOCATION Android hands out FUSE-modified bytes, which strips
                // GPS EXIF and changes the digest relative to the server's `media_item.hash`.
                preferOriginal = MediaPermissions.hasLocationAccess(context),
            ),
        )
    }
}

private class ContentResolverUploadSource(
    private val resolver: ContentResolver,
    private val uri: Uri,
    preferOriginal: Boolean,
) : UploadSource {

    @Volatile
    private var originalState: OriginalState = if (preferOriginal) {
        OriginalState.TRY_ORIGINAL
    } else {
        OriginalState.PLAIN_ONLY
    }

    override val lengthBytes: Long by lazy {
        // Some providers report -1; the caller's hashed byte count is the fallback then.
        openDescriptor().use { it.statSize }
    }

    override fun openStream(offset: Long): InputStream {
        val stream = ParcelFileDescriptor.AutoCloseInputStream(openDescriptor())
        try {
            if (offset > 0L) {
                try {
                    stream.channel.position(offset)
                } catch (_: IOException) {
                    // Non-seekable fd (e.g. virtual/pipe stream): fall back to skipping bytes.
                    var remaining = offset
                    val skipBuffer = ByteArray(SKIP_BUFFER_BYTES)
                    while (remaining > 0L) {
                        val read = stream.read(
                            skipBuffer,
                            0,
                            minOf(skipBuffer.size.toLong(), remaining).toInt(),
                        )
                        if (read < 0) {
                            throw IOException("Upload source ended before offset $offset")
                        }
                        remaining -= read
                    }
                }
            }
        } catch (t: Throwable) {
            stream.close()
            throw t
        }
        return stream
    }

    private fun openDescriptor(): ParcelFileDescriptor = synchronized(this) {
        when (originalState) {
            OriginalState.ORIGINAL_REQUIRED -> {
                // Once original bytes were measured/streamed, never fall back to redacted FUSE
                // bytes mid-upload or chunks would mix EXIF-present and EXIF-stripped ranges.
                return requireDescriptor(MediaStore.setRequireOriginal(uri))
            }

            OriginalState.TRY_ORIGINAL -> {
                try {
                    return requireDescriptor(MediaStore.setRequireOriginal(uri)).also {
                        originalState = OriginalState.ORIGINAL_REQUIRED
                    }
                } catch (_: SecurityException) {
                    // Location access was revoked before any bytes were read.
                    originalState = OriginalState.PLAIN_ONLY
                } catch (_: UnsupportedOperationException) {
                    // Not a MediaStore URI.
                    originalState = OriginalState.PLAIN_ONLY
                }
            }

            OriginalState.PLAIN_ONLY -> Unit
        }
        return requireDescriptor(uri)
    }

    private fun requireDescriptor(target: Uri): ParcelFileDescriptor = resolver.openFileDescriptor(target, "r")
        ?: throw FileNotFoundException("No readable descriptor for $target")

    private enum class OriginalState {
        TRY_ORIGINAL,
        ORIGINAL_REQUIRED,
        PLAIN_ONLY,
    }

    private companion object {
        const val SKIP_BUFFER_BYTES = 8 * 1024
    }
}
