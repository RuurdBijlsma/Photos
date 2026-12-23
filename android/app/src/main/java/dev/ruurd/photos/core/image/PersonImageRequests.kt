package dev.ruurd.photos.core.image

import android.content.Context
import coil3.request.ImageRequest
import coil3.request.crossfade

enum class PersonAvatarSize(val pixels: Int) {
    Compact(256),
    Detail(384),
    ;

    companion object {
        fun forAvatarDp(sizeDp: Float): PersonAvatarSize = if (sizeDp <= 80f) Compact else Detail
    }
}

object PersonImageRequests {

    fun avatarUrl(baseUrl: String, personId: String, clusterId: String?): String {
        val cluster = clusterId?.trim()?.takeIf { it.isNotEmpty() }
        return if (cluster != null) {
            "$baseUrl/hosted/face-clusters/$cluster.webp"
        } else {
            "$baseUrl/api/people/$personId/thumbnail"
        }
    }

    fun avatarRequest(
        context: Context,
        baseUrl: String,
        personId: String,
        clusterId: String?,
        size: PersonAvatarSize,
        crossfade: Boolean = false,
    ): ImageRequest = avatarRequestFromUrl(
        context = context,
        imageUrl = avatarUrl(baseUrl, personId, clusterId),
        size = size,
        crossfade = crossfade,
    )

    fun avatarRequestFromUrl(
        context: Context,
        imageUrl: String,
        size: PersonAvatarSize,
        crossfade: Boolean = false,
    ): ImageRequest = ImageRequest.Builder(context)
        .data(imageUrl)
        .size(size.pixels, size.pixels)
        .crossfade(crossfade)
        .build()
}
