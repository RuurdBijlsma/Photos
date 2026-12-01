package dev.ruurd.photos.domain.model

data class DeviceFolderDefaults(
    val showInTimeline: Boolean,
    val backupEnabled: Boolean,
)

/**
 * First-discovery defaults for a `MediaStore` bucket: camera folders under `DCIM/` are backed up
 * and shown in the timeline, everything else (Screenshots, Download, WhatsApp, ...) is opt-in
 * unless "Back up all device folders" is enabled.
 */
object DeviceFolderRules {

    private const val CAMERA_ROOT = "DCIM/"

    fun isCameraFolder(relativePath: String?): Boolean {
        val path = relativePath ?: ""
        return path.startsWith(CAMERA_ROOT, ignoreCase = true) &&
            !path.startsWith("DCIM/Screenshots", ignoreCase = true) &&
            !path.startsWith("DCIM/Screen", ignoreCase = true)
    }

    fun defaultsFor(
        relativePath: String?,
        backUpAllFolders: Boolean = false,
    ): DeviceFolderDefaults {
        val isCamera = isCameraFolder(relativePath)
        return DeviceFolderDefaults(
            showInTimeline = isCamera || backUpAllFolders,
            backupEnabled = isCamera || backUpAllFolders,
        )
    }
}
