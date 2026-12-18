package dev.ruurd.photos.features.viewer.components

import android.content.ContentResolver
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.coroutines.launch

/**
 * Playback entry point shared by the viewer overlay (autoplay + pill) and the top bar's overflow
 * menu: copies a local embedded byte range into the motion cache first (a failed copy marks the
 * item failed and returns silently — motion never shows error UI), then starts the dedicated
 * motion player.
 */
internal suspend fun playMotionSource(
    source: MotionPhotoSource,
    mediaId: String,
    controller: MotionPhotoController,
    session: MotionPhotoSession,
    motionPhotoCache: MotionPhotoCacheStore,
    contentResolver: ContentResolver,
) {
    val localFile = if (source is MotionPhotoSource.LocalRange) {
        motionPhotoCache.copyLocalRange(contentResolver, source.uri, source.startOffset, source.length)
            ?: run {
                session.markFailed(mediaId)
                return
            }
    } else {
        null
    }
    controller.play(mediaId, source, source.targetMs, localFile)
}

/**
 * Motion photo playback over the still photo: a lazily created, always-muted [PlayerSurface] that
 * only shows once the first frame has rendered (the still shows through until then — no black
 * flash, no shutter), plus a "Motion"/"Stop" pill. Composed only for the settled current page of
 * a non-video item; hidden whenever the still is obscured or transformed.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MotionPhotoOverlay(
    item: TimelineMediaProjection,
    source: MotionPhotoSource,
    controller: MotionPhotoController,
    session: MotionPhotoSession,
    motionPhotoCache: MotionPhotoCacheStore,
    autoplayEnabled: Boolean,
    isChromeVisible: Boolean,
    isZoomed: Boolean,
    transition: MediaViewerTransitionState,
    isTopEntry: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val canPlay = isTopEntry && !isZoomed && !transition.isInfoPanelActive && !transition.isDragging &&
        !transition.isOpeningHero && !transition.isClosing && !session.isFailed(item.id)
    // 16B: also gate on !panoActive when the pano viewer lands

    LaunchedEffect(item.id, source, autoplayEnabled, canPlay) {
        if (!autoplayEnabled || !canPlay || session.hasAutoplayed(item.id)) return@LaunchedEffect
        // Mark before starting: a failed/404 motion never retries on recomposition.
        session.markAutoplayed(item.id)
        playMotionSource(source, item.id, controller, session, motionPhotoCache, context.contentResolver)
    }

    val isMotionActive = controller.activeMediaId == item.id
    val showPill = isChromeVisible && isTopEntry && !isZoomed && !transition.isInfoPanelActive &&
        !transition.isDragging && !transition.isOpeningHero && !transition.isClosing &&
        !session.isFailed(item.id)

    Box(modifier = modifier.fillMaxSize()) {
        // The surface must be composed as soon as playback starts: ExoPlayer drops video frames and
        // never fires onRenderedFirstFrame while no video surface is attached, so gating composition
        // on the first frame deadlocks playback. Alpha instead keeps the still visible until the
        // first frame renders (no black flash) and hides the surface whenever !canPlay — a stop hook
        // can fire while a local byte-range copy is in flight, and a late play() must not render
        // over a zoomed/obscured photo.
        if (isMotionActive) {
            val fallbackSizeDp = remember(item.ratio) {
                item.ratio.takeIf { it.isFinite() && it > 0f }?.let { ratio -> Size(ratio * 1000f, 1000f) }
            }
            controller.player?.let { player ->
                PlayerSurface(
                    player = player,
                    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                    modifier = Modifier
                        .fillMaxSize()
                        .resizeWithContentScale(ContentScale.Fit, fallbackSizeDp)
                        .graphicsLayer { alpha = if (controller.hasRenderedFirstFrame && canPlay) 1f else 0f },
                )
            }
        }

        if (showPill) {
            val isPlaying = isMotionActive && controller.isPlaying
            val label = if (isPlaying) "Stop" else "Motion"
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    // Clears the bottom action bar; tune on device.
                    .padding(bottom = PILL_BOTTOM_GAP_DP.dp)
                    .clickable {
                        if (isPlaying) {
                            controller.stop()
                        } else {
                            scope.launch {
                                playMotionSource(
                                    source = source,
                                    mediaId = item.id,
                                    controller = controller,
                                    session = session,
                                    motionPhotoCache = motionPhotoCache,
                                    contentResolver = context.contentResolver,
                                )
                            }
                        }
                    },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = label,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

private const val PILL_BOTTOM_GAP_DP = 60
