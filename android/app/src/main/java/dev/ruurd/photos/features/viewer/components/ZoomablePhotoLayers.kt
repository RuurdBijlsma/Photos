package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableImageState
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.zoomable

@Composable
internal fun PreviewZoomableLayer(
    useSimplePreview: Boolean,
    previewRequest: ImageRequest?,
    inPlaceUpgradeRequest: ImageRequest?,
    previewZoomableState: ZoomableState,
    previewImageState: ZoomableImageState,
    onTap: () -> Unit,
    onSimplePreviewReady: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (useSimplePreview) {
        AsyncImage(
            model = previewRequest,
            contentDescription = null,
            // Modifier.zoomable scales from ContentScale.Inside up to previewZoomableState.contentScale
            // (ContentScale.Fit); using Fit here would upscale portrait previews twice.
            contentScale = ContentScale.Inside,
            alignment = Alignment.Center,
            onLoading = { state ->
                val intrinsicSize = state.painter?.intrinsicSize
                if (intrinsicSize != null && intrinsicSize.isSpecified) {
                    previewZoomableState.setContentLocation(
                        ZoomableContentLocation.scaledInsideAndCenterAligned(intrinsicSize),
                    )
                }
            },
            onSuccess = { state ->
                val intrinsicSize = state.painter.intrinsicSize
                if (intrinsicSize.isSpecified) {
                    previewZoomableState.setContentLocation(
                        ZoomableContentLocation.scaledInsideAndCenterAligned(intrinsicSize),
                    )
                }
                onSimplePreviewReady()
            },
            modifier = modifier
                .fillMaxSize()
                .zoomable(
                    state = previewZoomableState,
                    onClick = { onTap() },
                    onDoubleClick = DoubleTapZoomListener,
                ),
        )
    } else {
        ZoomableAsyncImage(
            model = inPlaceUpgradeRequest,
            contentDescription = null,
            state = previewImageState,
            onClick = { onTap() },
            onDoubleClick = DoubleTapZoomListener,
            contentScale = ContentScale.Fit,
            modifier = modifier.fillMaxSize(),
        )
    }
}

private const val DOUBLE_TAP_MAX_ZOOM_FACTOR = 2.5f
private const val DOUBLE_TAP_RESET_ZOOM_THRESHOLD = 0.001f

private val DoubleTapCycleListener = DoubleClickToZoomListener.cycle(DOUBLE_TAP_MAX_ZOOM_FACTOR)

internal val DoubleTapZoomListener = DoubleClickToZoomListener { state, centroid ->
    if ((state.zoomFraction ?: 0f) > DOUBLE_TAP_RESET_ZOOM_THRESHOLD) {
        state.resetZoom()
    } else {
        with(DoubleTapCycleListener) {
            onDoubleClick(state, centroid)
        }
    }
}
