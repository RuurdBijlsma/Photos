package dev.ruurd.photos.features.viewer.components

import android.content.ContentResolver
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import dev.ruurd.photos.data.datasource.local.LocalMediaInfoReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets

/** Raw XMP packet and file size of a local still image, as read through [ContentResolver]. */
data class LocalMotionInfo(val xmp: String?, val fileSize: Long)

/**
 * Reads a local file's XMP packet and size so the embedded motion video range can be located.
 * Tries the `setRequireOriginal` URI first (needs `ACCESS_MEDIA_LOCATION`) and falls back to the
 * plain URI, mirroring [LocalMediaInfoReader]'s EXIF open. Android IO only — verified on device,
 * not unit tested.
 */
class LocalMotionPhotoReader(private val contentResolver: ContentResolver) {

    suspend fun read(uriString: String): LocalMotionInfo? = withContext(Dispatchers.IO) {
        val uri = uriString.toUri()
        val original = try {
            MediaStore.setRequireOriginal(uri)
        } catch (_: Exception) {
            null
        }
        val xmp = listOfNotNull(original, uri).firstNotNullOfOrNull { candidate ->
            try {
                contentResolver.openInputStream(candidate)?.use { stream ->
                    // TAG_XMP is byte-typed; CTS reads it via getAttributeBytes + UTF-8 decode.
                    ExifInterface(stream).getAttributeBytes(ExifInterface.TAG_XMP)?.toString(StandardCharsets.UTF_8)
                }
            } catch (_: Exception) {
                null
            }
        }
        val fileSize = try {
            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        } catch (_: Exception) {
            null
        }?.takeIf { it > 0 } ?: return@withContext null
        LocalMotionInfo(xmp = xmp, fileSize = fileSize)
    }
}
