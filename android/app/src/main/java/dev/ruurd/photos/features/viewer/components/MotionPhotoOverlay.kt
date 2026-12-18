package dev.ruurd.photos.features.viewer.components

import android.content.ContentResolver
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection

/**
 * Playback entry point shared by the viewer overlay (autoplay) and the bottom bar pill / top bar
 * overflow menu: copies a local embedded byte range into the motion cache first (a failed copy
 * marks the item failed through [onFailed] and returns silently — motion never shows error UI),
 * then starts the dedicated motion player.
 */
internal suspend fun playMotionSource(
    source: MotionPhotoSource,
    mediaId: String,
    controller: MotionPhotoController,
    motionPhotoCache: MotionPhotoCacheStore,
    contentResolver: ContentResolver,
    onFailed: (String) -> Unit,
    canStillPlay: () -> Boolean = { true },
) {
    val localFile = if (source is MotionPhotoSource.LocalRange) {
        motionPhotoCache.copyLocalRange(contentResolver, source.uri, source.startOffset, source.length)
            ?: run {
                onFailed(mediaId)
                return
            }
    } else {
        null
    }
    if (!canStillPlay()) return
    controller.play(mediaId, source, source.targetMs, localFile)
}

/**
 * Motion photo playback over the still photo: a lazily created, always-muted [PlayerSurface] that
 * composes as soon as playback starts and cross-fades in once the first frame has rendered and
 * the presentation size is known (the still shows through until then — no black flash, no
 * shutter). Composed only for the settled current page of a non-video item; hidden whenever the
 * still is obscured or transformed.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MotionPhotoOverlay(
    item: TimelineMediaProjection,
    source: MotionPhotoSource?,
    controller: MotionPhotoController,
    motionPhotoCache: MotionPhotoCacheStore,
    autoplayEnabled: Boolean,
    isFailed: Boolean,
    isZoomed: Boolean,
    transition: MediaViewerTransitionState,
    isTopEntry: Boolean,
    onAutoplayedGuard: (String) -> Boolean,
    onAutoplayed: (String) -> Unit,
    onMotionFailed: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    val canPlay = isTopEntry && !isZoomed && !transition.isInfoPanelActive && !transition.isDragging &&
        !transition.isPredictiveBacking && !transition.isOpeningHero && !transition.isClosing && !isFailed
    // 16B: also gate on !panoActive when the pano viewer lands

    // Keyed on source presence, not the source instance: a `/item` arrival mid byte-range copy
    // recomputes the source and must not cancel an already-marked autoplay, so the copy reads the
    // latest source through [rememberUpdatedState] when it starts.
    val currentSource by rememberUpdatedState(source)
    val currentCanPlay by rememberUpdatedState(canPlay)
    LaunchedEffect(item.id, source != null, autoplayEnabled, canPlay) {
        val playbackSource = currentSource ?: return@LaunchedEffect
        if (!autoplayEnabled || !canPlay || onAutoplayedGuard(item.id)) return@LaunchedEffect
        // Mark before starting: a failed/404 motion never retries on recomposition.
        onAutoplayed(item.id)
        playMotionSource(
            source = playbackSource,
            mediaId = item.id,
            controller = controller,
            motionPhotoCache = motionPhotoCache,
            contentResolver = context.contentResolver,
            onFailed = onMotionFailed,
            canStillPlay = { currentCanPlay },
        )
    }

    val isMotionActive = controller.activeMediaId == item.id

    // A manual play launched before zooming/dragging can finish its local copy after canPlay
    // flips false; stop it immediately so ExoPlayer never decodes invisibly.
    LaunchedEffect(isMotionActive, canPlay) {
        if (isMotionActive && !canPlay) {
            controller.stop()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // The surface must be composed as soon as playback starts: ExoPlayer drops video frames and
        // never fires onRenderedFirstFrame while no video surface is attached, so gating composition
        // on the first frame deadlocks playback. Alpha instead keeps the still visible until the
        // first frame renders at its presentation size (no black flash) and hides the surface
        // whenever !canPlay — a stop hook can fire while a local byte-range copy is in flight, and
        // a late play() must not render over a zoomed/obscured photo.
        if (isMotionActive) {
            val fallbackSizeDp = remember(item.ratio) {
                item.ratio.takeIf { it.isFinite() && it > 0f }?.let { ratio -> Size(ratio * 1000f, 1000f) }
            }
            controller.player?.let { player ->
                val presentationState = rememberPresentationState(player = player, keepContentOnReset = false)
                val sourceSizeDp = presentationState.videoSizeDp ?: fallbackSizeDp
                val revealAlpha by animateFloatAsState(
                    targetValue = if (
                        controller.hasRenderedFirstFrame &&
                        presentationState.videoSizeDp != null &&
                        canPlay
                    ) {
                        1f
                    } else {
                        0f
                    },
                    animationSpec = tween(durationMillis = MOTION_REVEAL_FADE_MS),
                    label = "motion_reveal_alpha",
                )
                PlayerSurface(
                    player = player,
                    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                    modifier = Modifier
                        .fillMaxSize()
                        .resizeWithContentScale(ContentScale.Fit, sourceSizeDp)
                        .graphicsLayer { alpha = revealAlpha },
                )
            }
        }
    }
}

private const val MOTION_REVEAL_FADE_MS = 120
