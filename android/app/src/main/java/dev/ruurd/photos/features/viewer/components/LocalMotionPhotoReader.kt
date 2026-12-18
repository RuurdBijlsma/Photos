package dev.ruurd.photos.features.viewer.components

import android.content.Context
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.permissions.MediaPermissions
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

/** Reads the embedded motion video range out of a local still image's XMP packet, if any. */
interface LocalMotionPhotoReaderSource {
    suspend fun read(uriString: String): LocalMotionVideo?
}

/**
 * Reads a local file's XMP packet and size and locates the embedded motion video range in one
 * pass. Tries the `setRequireOriginal` URI first (needs `ACCESS_MEDIA_LOCATION`) and falls back to
 * the plain URI, mirroring [dev.ruurd.photos.data.datasource.local.LocalMediaInfoReader]'s EXIF
 * open. Android IO only — verified on device, not unit tested.
 */
class LocalMotionPhotoReader(
    private val appContext: Context,
    private val dispatchers: AppDispatchers,
) : LocalMotionPhotoReaderSource {

    private val contentResolver = appContext.contentResolver

    override suspend fun read(uriString: String): LocalMotionVideo? = withContext(dispatchers.io) {
        val uri = uriString.toUri()
        val original = if (MediaPermissions.hasLocationAccess(appContext)) {
            try {
                MediaStore.setRequireOriginal(uri)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        for (candidate in listOfNotNull(original, uri)) {
            try {
                contentResolver.openFileDescriptor(candidate, "r")?.use { pfd ->
                    // XMP and size come from the same descriptor so the range never spans two opens.
                    val xmp = ExifInterface(pfd.fileDescriptor)
                        .getAttributeBytes(ExifInterface.TAG_XMP)
                        ?.toString(StandardCharsets.UTF_8)
                    val video = MotionPhotoXmpParser.parse(xmp, pfd.statSize)
                    if (video != null) return@withContext video
                }
            } catch (_: Exception) {
                // Missing ACCESS_MEDIA_LOCATION or an unreadable URI: try the next candidate.
            }
        }
        null
    }
}
