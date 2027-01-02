package dev.ruurd.photos.core.navigation

import kotlinx.serialization.Serializable

@Serializable
data object MainRoute

@Serializable
data object DeviceFoldersRoute

@Serializable
data class DeviceFolderDetailRoute(val bucketId: String)

@Serializable
data object AlbumsRoute

@Serializable
data class AlbumDetailRoute(
    val albumId: String,
    val startEditingTitle: Boolean = false,
)

@Serializable
data object BackupSettingsRoute

@Serializable
data object BackupOptionsRoute

@Serializable
data object BackupDeviceFoldersRoute

@Serializable
data object UploadActivityRoute

@Serializable
data object FreeUpSpaceRoute

@Serializable
data object CamerasRoute

@Serializable
data class CameraDetailRoute(
    val make: String,
    val model: String,
)

@Serializable
data object BinRoute

@Serializable
data object PeopleRoute

@Serializable
data class PersonDetailRoute(val personId: String)

@Serializable
data class LocationDetailRoute(val locationKey: String)

@Serializable
data class SimilarSearchRoute(val mediaItemIds: String)

@Serializable
data class MapRoute(
    val focusLat: Double? = null,
    val focusLon: Double? = null,
    val focusWest: Double? = null,
    val focusSouth: Double? = null,
    val focusEast: Double? = null,
    val focusNorth: Double? = null,
)

/**
 * Generic source contract for the media viewer across local, album, and remote collection screens.
 * Route-reconstructible sources persist across process death; ephemeral session-only sources
 * ([Search], [Map], [Explore]) are dropped on restore.
 */
@Serializable
sealed interface ViewerSource {
    @Serializable
    data object Timeline : ViewerSource

    @Serializable
    data class DeviceFolder(val bucketId: String) : ViewerSource

    @Serializable
    data class Album(val albumId: String) : ViewerSource

    @Serializable
    data class Camera(val make: String, val model: String) : ViewerSource

    @Serializable
    data object Bin : ViewerSource

    @Serializable
    data class Person(val personId: String) : ViewerSource

    @Serializable
    data class Location(val locationKey: String) : ViewerSource

    @Serializable
    data object Search : ViewerSource

    @Serializable
    data object Map : ViewerSource

    @Serializable
    data object Explore : ViewerSource
}

/**
 * Arguments needed to open the media viewer overlay.
 */
data class ViewerArgs(
    val initialMediaId: String,
    val source: ViewerSource = ViewerSource.Timeline,
)
