package dev.ruurd.photos.core.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.ruurd.photos.domain.model.MediaAccess
import dev.ruurd.photos.domain.model.MediaAccessState

/**
 * Reads the current MediaStore grant per media type. Android 14+ can hand out
 * `READ_MEDIA_VISUAL_USER_SELECTED` instead of the full library, which makes a short scan normal
 * rather than a sign of deleted files.
 */
object MediaPermissions {

    private const val PREFS_NAME = "media_permissions_prefs"
    private const val KEY_MEDIA_ACCESS_PROMPTED = "media_access_prompted"
    private const val KEY_LOCATION_PROMPTED = "location_access_prompted"

    val requestedPermissions = arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        Manifest.permission.ACCESS_MEDIA_LOCATION,
    )

    /**
     * Phase 1 upgraders already granted the media permissions, so the combined request above was
     * never shown to them. Asked once on launch when missing so `setRequireOriginal` retains GPS
     * EXIF for BLAKE3 hashing and local EXIF info.
     */
    fun hasLocationAccess(context: Context): Boolean = isGranted(context, Manifest.permission.ACCESS_MEDIA_LOCATION)

    fun hasPromptedMediaAccess(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_MEDIA_ACCESS_PROMPTED, false)

    fun markMediaAccessPrompted(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit {
                putBoolean(KEY_MEDIA_ACCESS_PROMPTED, true)
            }
    }

    fun hasPromptedLocationAccess(context: Context): Boolean = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_LOCATION_PROMPTED, false)

    fun markLocationAccessPrompted(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit {
                putBoolean(KEY_LOCATION_PROMPTED, true)
            }
    }

    fun read(context: Context): MediaAccessState = MediaAccessState(
        images = accessFor(context, Manifest.permission.READ_MEDIA_IMAGES),
        videos = accessFor(context, Manifest.permission.READ_MEDIA_VIDEO),
    )

    private fun accessFor(context: Context, fullPermission: String): MediaAccess = when {
        isGranted(context, fullPermission) -> MediaAccess.FULL
        isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
        else -> MediaAccess.NONE
    }

    private fun isGranted(context: Context, permission: String): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
