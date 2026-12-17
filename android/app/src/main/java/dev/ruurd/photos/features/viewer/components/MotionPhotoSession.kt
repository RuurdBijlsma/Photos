package dev.ruurd.photos.features.viewer.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * Screen-local motion photo state for one viewer session: which items failed motion playback
 * (never offered again), which items already autoplayed (autoplay fires once per item), and the
 * per-URI local XMP probe cache. Recreated whenever the viewer screen is recomposed fresh.
 */
@Stable
class MotionPhotoSession {

    var failedIds: Set<String> by mutableStateOf(emptySet())
        private set

    private val autoplayedIds = mutableSetOf<String>()

    // shortcut: probe cache keyed by URI only (spec says "uri + size"); a file replaced in place
    // at the same URI keeps its cached XMP until the viewer reopens — re-probe on imageRevision
    // bump if stale motion is ever observed.
    private val probedUris = mutableSetOf<String>()
    private val localMotionInfoByUri = mutableStateMapOf<String, LocalMotionInfo?>()

    fun isFailed(mediaId: String): Boolean = mediaId in failedIds

    fun markFailed(mediaId: String) {
        failedIds = failedIds + mediaId
    }

    fun hasAutoplayed(mediaId: String): Boolean = mediaId in autoplayedIds

    fun markAutoplayed(mediaId: String) {
        autoplayedIds += mediaId
    }

    /** True once [uri] has been probed, including probes that cached a null result. */
    fun hasProbed(uri: String): Boolean = uri in probedUris

    fun localMotionInfoFor(uri: String?): LocalMotionInfo? = uri?.let { localMotionInfoByUri[it] }

    fun setLocalMotionInfo(uri: String, info: LocalMotionInfo?) {
        probedUris += uri
        localMotionInfoByUri[uri] = info
    }
}

@Composable
fun rememberMotionPhotoSession(): MotionPhotoSession = remember { MotionPhotoSession() }
