package dev.ruurd.photos.features.viewer.components

import dev.ruurd.photos.domain.model.MediaDetails

/** Where a motion photo's video bytes come from. */
sealed interface MotionPhotoSource {
    /** Stop-at-target time in ms; null when neither XMP nor details carried a timestamp. */
    val targetMs: Long?

    /** Embedded MP4 byte range inside a local file; copied to cache before playback. */
    data class LocalRange(
        val uri: String,
        val startOffset: Long,
        val length: Long,
        override val targetMs: Long?,
    ) : MotionPhotoSource

    /** Server-extracted motion video at the thumbnails root. */
    data class Cloud(
        val url: String,
        override val targetMs: Long?,
    ) : MotionPhotoSource
}

/**
 * Pure resolution of a motion photo source. Local XMP playback wins whenever the embedded range
 * parsed (it never waits on the `/item` fetch); the cloud `motion.mp4` is only offered when the
 * item is flagged as motion (from the timeline row, or `/item` details once those arrive),
 * thumbnails exist for it, and the device is online with a cloudId.
 */
object MotionPhotoSourceResolver {

    fun resolve(
        details: MediaDetails?,
        localContentUri: String?,
        localMotionVideo: LocalMotionVideo?,
        cloudId: String?,
        baseUrl: String,
        isOnline: Boolean,
        timelineHasThumbnails: Boolean,
        timelineIsMotionPhoto: Boolean = false,
        timelinePresentationTimestampUs: Long? = null,
    ): MotionPhotoSource? {
        val targetMs = sequenceOf(
            details?.motionPhotoPresentationTimestampUs,
            timelinePresentationTimestampUs,
        )
            .filterNotNull()
            .firstOrNull { it > 0 }
            ?.let { it / 1_000L }
            ?: localMotionVideo?.targetMs

        if (localContentUri != null && localMotionVideo != null) {
            return MotionPhotoSource.LocalRange(
                uri = localContentUri,
                startOffset = localMotionVideo.startOffset,
                length = localMotionVideo.length,
                targetMs = targetMs,
            )
        }

        // Details are authoritative once fetched (the server clears the flag when motion
        // extraction fails); the timeline row bridges the gap until then.
        val isMotionPhoto = details?.isMotionPhoto ?: timelineIsMotionPhoto
        if (isMotionPhoto && timelineHasThumbnails && !cloudId.isNullOrBlank() && baseUrl.isNotBlank() && isOnline) {
            return MotionPhotoSource.Cloud(
                url = "$baseUrl/thumbnails/$cloudId/motion.mp4",
                targetMs = targetMs,
            )
        }

        return null
    }
}

/**
 * Stop-at-target time for motion playback: the presentation timestamp when positive, else half the
 * player duration (web's `presentationTimestampUs / 1e6` / `duration / 2` rule), clamped to the
 * duration. Null only when neither a positive target nor a positive duration is known, in which
 * case `STATE_ENDED` is the backstop.
 */
object MotionPhotoTarget {

    fun resolveTargetMs(targetMs: Long?, durationMs: Long): Long? {
        val candidate = targetMs?.takeIf { it > 0 }
            ?: durationMs.takeIf { it > 0 }?.let { it / 2 }
            ?: return null
        return if (durationMs > 0) candidate.coerceAtMost(durationMs) else candidate
    }
}
