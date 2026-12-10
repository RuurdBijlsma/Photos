package dev.ruurd.photos.domain.model

/**
 * First-discovery defaults for a `MediaStore` bucket: camera folders under `DCIM/` are backed up,
 * everything else (Screenshots, Download, WhatsApp, ...) is opt-in unless "Back up all device
 * folders" is enabled. Backed-up folders are the ones that appear in the timeline.
 */
object DeviceFolderRules {

    private const val CAMERA_ROOT = "DCIM/"

    fun isCameraFolder(relativePath: String?): Boolean {
        val path = relativePath ?: ""
        return path.startsWith(CAMERA_ROOT, ignoreCase = true) &&
            !path.startsWith("DCIM/Screenshots", ignoreCase = true) &&
            !path.startsWith("DCIM/Screen", ignoreCase = true)
    }

    fun defaultBackupEnabled(
        relativePath: String?,
        backUpAllFolders: Boolean = false,
    ): Boolean = isCameraFolder(relativePath) || backUpAllFolders
}
