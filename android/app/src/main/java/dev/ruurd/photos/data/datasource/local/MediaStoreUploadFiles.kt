package dev.ruurd.photos.data.datasource.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import dev.ruurd.photos.core.network.tus.UploadFile
import dev.ruurd.photos.core.network.tus.UploadSource
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MediaFileNames
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Reads what TUS needs from a `MediaStore` row: display name, MIME type, and a re-openable stream
 * over the original bytes. Room only keeps the columns the scanner uses, so display name and MIME
 * type come from the provider here.
 */
class MediaStoreUploadFiles(private val context: Context) {

    fun resolve(mediaId: String, uri: Uri, isVideo: Boolean): UploadFile {
        val resolver = context.contentResolver
        var displayName: String? = null
        var mimeType: String? = null

        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE), null, null, null)?.use { cursor ->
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
    private var originalUsable = preferOriginal

    override val lengthBytes: Long by lazy {
        val size = openDescriptor().use { it.statSize }
        // Some providers report -1; the caller's hashed byte count is the fallback then.
        size
    }

    override fun openStream(offset: Long): InputStream {
        val stream = ParcelFileDescriptor.AutoCloseInputStream(openDescriptor())
        stream.channel.position(offset)
        return stream
    }

    private fun openDescriptor(): ParcelFileDescriptor {
        if (originalUsable) {
            try {
                return requireDescriptor(MediaStore.setRequireOriginal(uri))
            } catch (_: SecurityException) {
                // Location access was revoked between the check and the read.
                originalUsable = false
            } catch (_: UnsupportedOperationException) {
                // Not a MediaStore URI.
                originalUsable = false
            }
        }
        return requireDescriptor(uri)
    }

    private fun requireDescriptor(target: Uri): ParcelFileDescriptor = resolver.openFileDescriptor(target, "r")
        ?: throw FileNotFoundException("No readable descriptor for $target")
}
