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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.io.File

/**
 * Dedicated [ExoPlayer] for a motion photo's embedded video, separate from the viewer's shared
 * [ViewerVideoController]: lazily built on first play, always muted (`volume = 0f`), and stopped
 * at the presentation timestamp by [rememberMotionPhotoController]'s poll. Local `file://` and
 * cloud `https://` sources share one unified data source factory, so flipping between source kinds
 * never rebuilds the player. Audio attributes are set explicitly without audio-focus handling,
 * which is what a permanently muted motion photo wants.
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
    var player: ExoPlayer? by mutableStateOf(null)
        private set

    // Plain field: nothing in Compose displays motion playback progress.
    private var positionMsValue: Long = 0L
    private var targetMsValue: Long? = null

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
        val player = ensurePlayer()
        targetMsValue = targetMs
        hasRenderedFirstFrame = false
        activeMediaId = mediaId
        positionMsValue = 0L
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

    /** Stops and clears without releasing the player; used for target-reached, ended, zoom, hero, info panel, drag, and page change. */
    fun stop() {
        // Clear first: the overlay's surface gate keys on activeMediaId, and listener callbacks
        // must not observe a stale id while the player is being torn down.
        activeMediaId = null
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        isPlaying = false
        hasRenderedFirstFrame = false
    }

    /** Stops and releases; used for close, `ON_STOP`, and losing top-entry. */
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
    }

    /** Reads the latest synced playback position. */
    fun positionMs(): Long = positionMsValue

    fun syncPosition() {
        val player = player ?: return
        if (activeMediaId == null) return
        val pos = player.currentPosition.coerceAtLeast(0L)
        positionMsValue = if (durationMs > 0L) pos.coerceAtMost(durationMs) else pos
    }

    internal fun activeTargetMs(): Long? = targetMsValue

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        // One unified factory serves local file:// and cloud https:// sources alike, so switching
        // between a local-XMP and a cloud motion.mp4 photo never rebuilds the player.
        val dataSourceFactory = DefaultDataSource.Factory(appContext, OkHttpDataSource.Factory(okHttpClient))
        // Smaller buffers than the shared video player: motion clips are short and should start instantly.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MOTION_MIN_BUFFER_MS,
                MOTION_MAX_BUFFER_MS,
                MOTION_BUFFER_FOR_PLAYBACK_MS,
                MOTION_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .build()
        val newPlayer = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                false,
            )
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
                volume = 0f
                addListener(listener)
            }
        player = newPlayer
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

    // Stop-at-target check: sleep up to the remaining time (capped at 100 ms so stops stay crisp
    // without waking up 30 times/sec); no resume on ON_START, per spec.
    LaunchedEffect(controller, controller.isPlaying, controller.activeMediaId) {
        if (controller.activeMediaId == null) return@LaunchedEffect
        while (controller.isPlaying) {
            controller.syncPosition()
            val target = MotionPhotoTarget.resolveTargetMs(controller.activeTargetMs(), controller.durationMs)
            if (target != null) {
                val remaining = target - controller.positionMs()
                if (remaining <= 0L) {
                    controller.stop()
                    break
                }
                delay(remaining.coerceIn(1L, MOTION_MAX_POLL_INTERVAL_MS))
            } else {
                delay(MOTION_POLL_INTERVAL_MS)
            }
        }
    }

    return controller
}

private const val MOTION_POLL_INTERVAL_MS = 33L
private const val MOTION_MAX_POLL_INTERVAL_MS = 100L
private const val MOTION_MIN_BUFFER_MS = 5_000
private const val MOTION_MAX_BUFFER_MS = 15_000
private const val MOTION_BUFFER_FOR_PLAYBACK_MS = 1_000
private const val MOTION_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
