package dev.ruurd.photos.features.viewer.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.core.network.VideoPreferences
import dev.ruurd.photos.domain.model.VideoUnavailableReason
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

@Composable
fun rememberViewerVideoController(
    okHttpClient: OkHttpClient,
    isOnline: Boolean,
    preferences: VideoPreferences,
    isChromeVisible: Boolean,
    onLocalVideoFailed: (mediaId: String) -> Unit,
    onCloudFallbackTo480p: (mediaId: String) -> Unit,
    onCloudVideoError: (mediaId: String, reason: VideoUnavailableReason) -> Unit,
): ViewerVideoController {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentIsOnline by rememberUpdatedState(isOnline)
    val currentOnLocalFailed by rememberUpdatedState(onLocalVideoFailed)
    val currentOnFallback480p by rememberUpdatedState(onCloudFallbackTo480p)
    val currentOnCloudError by rememberUpdatedState(onCloudVideoError)

    val controller = remember(context, okHttpClient) {
        ViewerVideoController(
            context = context,
            okHttpClient = okHttpClient,
            isOnlineProvider = { currentIsOnline },
            onLocalVideoFailed = { currentOnLocalFailed(it) },
            onCloudFallbackTo480p = { currentOnFallback480p(it) },
            onCloudVideoError = { id, reason -> currentOnCloudError(id, reason) },
        )
    }

    LaunchedEffect(controller, preferences) {
        controller.applyPreferences(preferences)
    }

    // Only poll at 30Hz while chrome is visible and video is playing; sync immediately when shown.
    LaunchedEffect(controller, isChromeVisible, controller.isPlaying, controller.activeMediaId) {
        if (controller.activeMediaId == null) return@LaunchedEffect
        controller.syncPositionFromPlayer()
        if (isChromeVisible && controller.isPlaying) {
            while (true) {
                delay(PROGRESS_POLL_INTERVAL_MS)
                controller.syncPositionFromPlayer()
            }
        }
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller.pause()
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

    return controller
}

private const val PROGRESS_POLL_INTERVAL_MS = 33L
