package dev.ruurd.photos.data.datasource.local

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.core.image.FullResFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume

/**
 * Writes a server-side change back into the phone's copy so local bytes, size and BLAKE3 stay
 * identical to the server. The caller is responsible for the `MediaStore.createWriteRequest`
 * consent, which has to be requested from the UI.
 */
interface LocalFileOverwriteHelper {
    /** Writes [orientation] into the local photo's EXIF; returns the new size, or `null` on failure. */
    suspend fun writeOrientation(contentUri: String, orientation: Int): Long?

    /**
     * Writes capture date/time and UTC offset EXIF tags into a local JPEG/PNG/WebP photo; returns
     * the new size in bytes, or `null` on failure.
     */
    suspend fun writeDateTime(
        contentUri: String,
        exifDateTime: String,
        exifOffset: String,
    ): Long? = null

    /** Writes GPS latitude/longitude EXIF tags into a local JPEG/PNG/WebP; returns the new size or `null`. */
    suspend fun writeGps(contentUri: String, latitude: Double, longitude: Double): Long? = null

    /** Clears GPS EXIF tags from a local JPEG/PNG/WebP; returns the new size or `null`. */
    suspend fun removeGps(contentUri: String): Long? = null

    /**
     * Replaces the local file with the (already updated) server original; returns the new file size
     * in bytes, or `null` on failure.
     */
    suspend fun overwriteFromCloud(cloudId: String, contentUri: String, fileName: String?): Long?
}

class MediaStoreFileOverwriteHelper(
    context: Context,
    private val fullResFileCache: FullResFileStore,
    private val dispatchers: AppDispatchers,
) : LocalFileOverwriteHelper {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver

    override suspend fun writeOrientation(contentUri: String, orientation: Int): Long? = editLocalExif(contentUri) {
        setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
    }

    override suspend fun writeDateTime(
        contentUri: String,
        exifDateTime: String,
        exifOffset: String,
    ): Long? = editLocalExif(contentUri) {
        setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifDateTime)
        setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, exifDateTime)
        setAttribute(ExifInterface.TAG_DATETIME, exifDateTime)
        setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, exifOffset)
        setAttribute(ExifInterface.TAG_OFFSET_TIME, exifOffset)
        setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, exifOffset)
    }

    override suspend fun writeGps(
        contentUri: String,
        latitude: Double,
        longitude: Double,
    ): Long? = editLocalExif(contentUri) {
        setLatLong(latitude, longitude)
    }

    override suspend fun removeGps(contentUri: String): Long? = editLocalExif(contentUri) {
        GPS_TAGS_TO_CLEAR.forEach { tag -> setAttribute(tag, null) }
    }

    private suspend fun editLocalExif(
        contentUri: String,
        applyTags: ExifInterface.() -> Unit,
    ): Long? = withContext(dispatchers.io) {
        val uri = contentUri.toUri()
        val fdSize = try {
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                // The descriptor must stay open until saveAttributes() flushes.
                ExifInterface(pfd.fileDescriptor).apply {
                    applyTags()
                    saveAttributes()
                }
                pfd.statSize.takeIf { it > 0L }
            } ?: return@withContext null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(LOG_TAG).w(e, "Failed to update EXIF tags for %s", contentUri)
            return@withContext null
        }

        // MediaProvider only refreshes ORIENTATION/DATE_TAKEN/SIZE after the scanner sees the file
        // change; treat DATA lookup as best-effort so a missing DATA column does not report failure
        // after the file was already written.
        queryDataPath(uri)?.let { awaitMediaScan(it) }
        querySize(uri) ?: fdSize
    }

    override suspend fun overwriteFromCloud(
        cloudId: String,
        contentUri: String,
        fileName: String?,
    ): Long? = withContext(dispatchers.io) {
        val uri = contentUri.toUri()
        val source = fullResFileCache.get(cloudId, fileName) ?: return@withContext null
        val sourceLength = source.length()
        if (!source.isFile || sourceLength <= 0L) return@withContext null

        try {
            resolver.openOutputStream(uri, "wt")?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: return@withContext null
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return@withContext null
        } catch (_: Exception) {
            return@withContext null
        }

        queryDataPath(uri)?.let { awaitMediaScan(it) }
        querySize(uri) ?: sourceLength
    }

    /** `DATA` is deprecated but still answers for the user's own media rows. */
    private fun queryDataPath(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (_: Exception) {
        null
    }

    private fun querySize(uri: Uri): Long? = try {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0).takeIf { it > 0L } else null
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Suspends until `MediaStore` finished re-reading the file, so a scan running right after does not
     * overwrite the change we just made with the old row values.
     */
    private suspend fun awaitMediaScan(path: String) {
        if (!File(path).exists()) return
        suspendCancellableCoroutine { continuation ->
            MediaScannerConnection.scanFile(appContext, arrayOf(path), null) { _, _ ->
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }
}

private const val LOG_TAG = "LocalFileOverwrite"

private val GPS_TAGS_TO_CLEAR = listOf(
    ExifInterface.TAG_GPS_LATITUDE,
    ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE,
    ExifInterface.TAG_GPS_LONGITUDE_REF,
    ExifInterface.TAG_GPS_ALTITUDE,
    ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_DATESTAMP,
    ExifInterface.TAG_GPS_TIMESTAMP,
    ExifInterface.TAG_GPS_PROCESSING_METHOD,
    ExifInterface.TAG_GPS_AREA_INFORMATION,
    ExifInterface.TAG_GPS_DOP,
    ExifInterface.TAG_GPS_IMG_DIRECTION,
    ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
    ExifInterface.TAG_GPS_SPEED,
    ExifInterface.TAG_GPS_SPEED_REF,
    ExifInterface.TAG_GPS_DEST_BEARING,
    ExifInterface.TAG_GPS_DEST_BEARING_REF,
    ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
)
