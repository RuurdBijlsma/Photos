package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.BitmapImage
import coil3.SingletonImageLoader
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.core.image.LocalMemoryCacheKeyRegistry
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import java.io.File

@Composable
fun ZoomablePhotoPage(
    item: TimelineMediaProjection,
    baseUrl: String,
    isActivePage: Boolean,
    isSettledPage: Boolean,
    isOffscreen: Boolean,
    isOpeningTransition: Boolean,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    imageRevision: Int = 0,
    /** Downloaded `/download` original for a cloud-only photo; `null` while it is not ready. */
    fullResFile: File? = null,
    /** Ignores `localContentUri` when a server mutation couldn't overwrite the phone's copy. */
    forceCloudSource: Boolean = false,
    /** A programmatic info-panel open waiting on this page, so it can reset zoom first. */
    isInfoPanelRequested: Boolean = false,
    isTopEntry: Boolean = true,
    onFullResRequested: () -> Unit = {},
    onZoomFractionChanged: (Float) -> Unit = {},
    onHdrStateChanged: (hasPreviewGainmap: Boolean, hasSubSamplingLayer: Boolean) -> Unit = { _, _ -> },
    onSyncWindowColorMode: () -> Unit = {},
    onPageDisposed: () -> Unit = {},
) {
    val context = LocalContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val memoryCacheKeyRegistry = LocalMemoryCacheKeyRegistry.current

    val upgradeState = rememberPhotoZoomUpgradeState(
        item = item,
        imageRevision = imageRevision,
        fullResFile = fullResFile,
        forceCloudSource = forceCloudSource,
        isActivePage = isActivePage,
        isSettledPage = isSettledPage,
        isOffscreen = isOffscreen,
        isOpeningTransition = isOpeningTransition,
        isInfoPanelRequested = isInfoPanelRequested,
        onFullResRequested = onFullResRequested,
        onZoomFractionChanged = onZoomFractionChanged,
        isTopEntry = isTopEntry,
    )

    var isPreviewDisplayed by remember(item.id, imageRevision, forceCloudSource) {
        mutableStateOf(false)
    }
    var previewHasGainmap by remember(item.id, imageRevision, memoryCacheKeyRegistry, imageLoader) {
        val cachedHasGainmap = memoryCacheKeyRegistry.get(item.id)
            ?.let { key -> imageLoader.memoryCache?.get(key)?.image as? BitmapImage }
            ?.bitmap
            ?.hasGainmap()
            ?: false
        mutableStateOf(cachedHasGainmap)
    }

    val previewItem = remember(item, forceCloudSource) {
        if (forceCloudSource) item.copy(localContentUri = null) else item
    }
    // Synchronous O(1) memory-cache painter so frame 1 is never blank while Coil resolves.
    val syncFallbackPainter = remember(item.id, imageRevision, memoryCacheKeyRegistry, imageLoader, context) {
        memoryCacheKeyRegistry.peekPainter(imageLoader, context, item.id)
    }

    // Snapshot fullResFile at mount time so post-rotation uses its warmed local file immediately
    // for the preview layer instead of hitting /thumbnail, while normal swipes don't restart
    // previewRequest when fullResFile arrives asynchronously.
    val initialFullResFile = remember(item.id, imageRevision, forceCloudSource) { fullResFile }
    val previewRequest = rememberPhotoPreviewRequest(
        item = previewItem,
        baseUrl = baseUrl,
        initialFullResFile = initialFullResFile,
        memoryCacheKeyRegistry = memoryCacheKeyRegistry,
    ) { hasGainmap ->
        previewHasGainmap = hasGainmap
    }

    val fullResRequest = rememberPhotoFullResRequest(
        item = previewItem,
        data = upgradeState.fullResData,
        fullResFile = fullResFile,
        localUri = upgradeState.effectiveLocalUri,
        memoryCacheKeyRegistry = memoryCacheKeyRegistry,
        onLocalFullResFailed = upgradeState.onLocalFullResFailed,
    )

    val inPlaceUpgradeRequest = rememberPhotoInPlaceUpgradeRequest(
        item = previewItem,
        upgradedInPreview = upgradeState.upgradedInPreview,
        data = upgradeState.fullResData,
        fullResFile = fullResFile,
        localUri = upgradeState.effectiveLocalUri,
        previewRequest = previewRequest,
        memoryCacheKeyRegistry = memoryCacheKeyRegistry,
        onLocalFullResFailed = upgradeState.onLocalFullResFailed,
    )

    val currentOnHdrStateChanged by rememberUpdatedState(onHdrStateChanged)
    val currentOnSyncWindowColorMode by rememberUpdatedState(onSyncWindowColorMode)
    val currentOnPageDisposed by rememberUpdatedState(onPageDisposed)

    // SideEffect runs after all DisposableEffect.onDispose blocks in the same frame, so an
    // outgoing page disposing its SubSamplingImage cannot leave window.colorMode in SDR when
    // the incoming visible page already carries an HDR gainmap preview.
    SideEffect {
        currentOnHdrStateChanged(previewHasGainmap, upgradeState.hasSubSamplingLayer)
        currentOnSyncWindowColorMode()
    }

    DisposableEffect(item.id, imageRevision) {
        onDispose {
            currentOnPageDisposed()
            currentOnSyncWindowColorMode()
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        val previewReady = isPreviewDisplayed || upgradeState.previewImageState.isImageDisplayed
        if (syncFallbackPainter != null && !previewReady && !upgradeState.fullResReady) {
            Image(
                painter = syncFallbackPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }

        val fullResImageState = upgradeState.fullResImageState
        if (upgradeState.showDualOverlay && fullResImageState != null) {
            ZoomableAsyncImage(
                model = fullResRequest,
                contentDescription = null,
                state = fullResImageState,
                onClick = { onTap() },
                onDoubleClick = DoubleTapZoomListener,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (upgradeState.fullResReady) 1f else 0f },
            )
        }

        if (!upgradeState.fullResReady) {
            PreviewZoomableLayer(
                useSimplePreview = upgradeState.useSimpleZoomablePreview,
                previewRequest = previewRequest,
                inPlaceUpgradeRequest = inPlaceUpgradeRequest,
                previewZoomableState = upgradeState.previewZoomableState,
                previewImageState = upgradeState.previewImageState,
                onTap = onTap,
                onSimplePreviewReady = { isPreviewDisplayed = true },
            )
        }
    }
}
