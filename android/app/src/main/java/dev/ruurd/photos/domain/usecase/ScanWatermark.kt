package dev.ruurd.photos.domain.usecase

import dev.ruurd.photos.domain.model.MediaAccess

internal data class ScanWatermark(
    val dbVersion: Int,
    val mediaStoreVersion: String,
    val imageAccess: MediaAccess,
    val videoAccess: MediaAccess,
    val zoneId: String,
    val generation: Long,
) {
    fun matchesContext(other: ScanWatermark): Boolean = dbVersion == other.dbVersion &&
        mediaStoreVersion == other.mediaStoreVersion &&
        imageAccess == other.imageAccess &&
        videoAccess == other.videoAccess &&
        zoneId == other.zoneId

    fun serialize(): String = "$dbVersion|$mediaStoreVersion|$imageAccess|$videoAccess|$zoneId|$generation"

    companion object {
        fun parse(raw: String?): ScanWatermark? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('|')
            if (parts.size != 6) return null
            val dbVersion = parts[0].toIntOrNull() ?: return null
            val imageAccess = runCatching { MediaAccess.valueOf(parts[2]) }.getOrNull() ?: return null
            val videoAccess = runCatching { MediaAccess.valueOf(parts[3]) }.getOrNull() ?: return null
            val generation = parts[5].toLongOrNull() ?: return null
            return ScanWatermark(
                dbVersion = dbVersion,
                mediaStoreVersion = parts[1],
                imageAccess = imageAccess,
                videoAccess = videoAccess,
                zoneId = parts[4],
                generation = generation,
            )
        }
    }
}
