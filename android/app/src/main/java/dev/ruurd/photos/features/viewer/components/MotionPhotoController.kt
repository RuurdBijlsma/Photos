package dev.ruurd.photos.features.viewer.components

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.io.File

/**
 * Dedicated [ExoPlayer] for a motion photo's embedded video, separate from the viewer's shared
 * [ViewerVideoController]: lazily built on first play, always muted (`volume = 0f`), and stopped
 * at the presentation timestamp by [rememberMotionPhotoController]'s poll. Rebuilt when the source
 * kind flips because local `file://` and cloud `https://` playback need different data source
 * factories. No audio attributes are set: the builder default is not handling audio focus, which
 * is what a permanently muted motion photo wants.
 */
@OptIn(UnstableApi::class)
@Stable
class MotionPhotoController(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val onMotionFailed: (String) -> Unit,
) {
    private val appContext = context.applicationContext

    var activeMediaId: String? by mutableStateOf(null)
        private set

    var isPlaying: Boolean by mutableStateOf(false)
        private set

    var hasRenderedFirstFrame: Boolean by mutableStateOf(false)
        private set

    var durationMs: Long by mutableLongStateOf(0L)
        private set

    /** Non-null once [play] has built the player; released only by [release]/[stopAndRelease]. */
    var player: ExoPlayer? = null
        private set

    private var positionMsState by mutableLongStateOf(0L)
    private var targetMsValue: Long? = null
    private var playerIsLocal: Boolean? = null

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            hasRenderedFirstFrame = true
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            syncPosition()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                val knownDuration = player?.duration ?: C.TIME_UNSET
                if (knownDuration != C.TIME_UNSET && knownDuration > 0L) {
                    durationMs = knownDuration
                }
            }
            if (playbackState == Player.STATE_ENDED) {
                stop()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // Any failure — including a cloud 404 — stops silently and marks the item failed;
            // motion playback never shows error UI.
            val mediaId = activeMediaId ?: return
            stop()
            onMotionFailed(mediaId)
        }
    }

    /** Starts [source] for [mediaId]. A [MotionPhotoSource.LocalRange] needs the cached [localFile]. */
    fun play(mediaId: String, source: MotionPhotoSource, targetMs: Long?, localFile: File? = null) {
        val item = when (source) {
            is MotionPhotoSource.LocalRange -> localFile?.let { MediaItem.fromUri(it.toUri()) }

            is MotionPhotoSource.Cloud ->
                MediaItem.fromUri(source.url.toUri()).buildUpon().setMimeType(MimeTypes.VIDEO_MP4).build()
        } ?: return
        val player = ensurePlayer(isLocal = source is MotionPhotoSource.LocalRange)
        targetMsValue = targetMs
        hasRenderedFirstFrame = false
        activeMediaId = mediaId
        positionMsState = 0L
        durationMs = 0L
        player.stop()
        player.clearMediaItems()
        player.setMediaItem(item)
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.seekTo(0L)
        player.playWhenReady = true
        player.prepare()
    }

    /** Stops and clears without releasing the player; used for target-reached, ended, zoom, hero, info panel, drag. */
    fun stop() {
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        activeMediaId = null
        isPlaying = false
        hasRenderedFirstFrame = false
    }

    /** Stops and releases; used for page change, close, `ON_STOP`, and losing top-entry. */
    fun stopAndRelease() {
        stop()
        release()
    }

    fun release() {
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        playerIsLocal = null
    }

    /** Reads the position without recomposing the caller; mirrored into [syncPosition] at poll cadence. */
    fun positionMs(): Long = positionMsState

    fun syncPosition() {
        val player = player ?: return
        if (activeMediaId == null) return
        val pos = player.currentPosition.coerceAtLeast(0L)
        positionMsState = if (durationMs > 0L) pos.coerceAtMost(durationMs) else pos
    }

    internal fun activeTargetMs(): Long? = targetMsValue

    private fun ensurePlayer(isLocal: Boolean): ExoPlayer {
        val existing = player
        if (existing != null && playerIsLocal == isLocal) return existing
        existing?.let {
            it.removeListener(listener)
            it.release()
        }
        val dataSourceFactory = if (isLocal) {
            DefaultDataSource.Factory(appContext)
        } else {
            OkHttpDataSource.Factory(okHttpClient)
        }
        val newPlayer = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                volume = 0f
                addListener(listener)
            }
        player = newPlayer
        playerIsLocal = isLocal
        return newPlayer
    }
}

@Composable
fun rememberMotionPhotoController(
    okHttpClient: OkHttpClient,
    onMotionFailed: (String) -> Unit,
): MotionPhotoController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnMotionFailed by rememberUpdatedState(onMotionFailed)

    val controller = remember(context, okHttpClient) {
        MotionPhotoController(
            context = context,
            okHttpClient = okHttpClient,
            onMotionFailed = { currentOnMotionFailed(it) },
        )
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller.stopAndRelease()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.release()
        }
    }

    // Stop-at-target poll at the video controller's 33 ms cadence; no resume on ON_START, per spec.
    LaunchedEffect(controller, controller.isPlaying, controller.activeMediaId) {
        if (controller.activeMediaId == null) return@LaunchedEffect
        while (controller.isPlaying) {
            delay(MOTION_POLL_INTERVAL_MS)
            controller.syncPosition()
            val target = MotionPhotoTarget.resolveTargetMs(controller.activeTargetMs(), controller.durationMs)
            if (target != null && controller.positionMs() >= target) controller.stop()
        }
    }

    return controller
}

private const val MOTION_POLL_INTERVAL_MS = 33L
