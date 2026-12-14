package dev.ruurd.photos.features.viewer.components

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import kotlinx.coroutines.delay
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableImageState
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import java.io.File

@Stable
internal class ZoomablePhotoUpgradeState(
    val previewZoomableState: ZoomableState,
    val previewImageState: ZoomableImageState,
    val fullResImageState: ZoomableImageState?,
    val effectiveLocalUri: Uri?,
    val fullResData: Any?,
    val showDualOverlay: Boolean,
    val fullResReady: Boolean,
    val upgradedInPreview: Boolean,
    val useSimpleZoomablePreview: Boolean,
    val hasSubSamplingLayer: Boolean,
    val onLocalFullResFailed: () -> Unit,
)

@Composable
internal fun rememberPhotoZoomUpgradeState(
    item: TimelineMediaProjection,
    imageRevision: Int,
    fullResFile: File?,
    forceCloudSource: Boolean,
    isActivePage: Boolean,
    isSettledPage: Boolean,
    isOffscreen: Boolean,
    isOpeningTransition: Boolean,
    isInfoPanelRequested: Boolean,
    onFullResRequested: () -> Unit,
    onZoomFractionChanged: (Float) -> Unit,
    isTopEntry: Boolean = true,
): ZoomablePhotoUpgradeState {
    val zoomSpec = remember { ZoomSpec(maxZoomFactor = MAX_ZOOM_FACTOR) }
    val previewZoomableState = rememberZoomableState(zoomSpec = zoomSpec)
    val previewImageState = rememberZoomableImageState(previewZoomableState)

    val localUri = remember(item.localContentUri) { item.localContentUri?.let(Uri::parse) }
    var localFullResFailed by remember(item.id, localUri, imageRevision) { mutableStateOf(false) }
    val effectiveLocalUri = localUri?.takeUnless { localFullResFailed || forceCloudSource }

    // Local photos upgrade after settling; cloud-only (or stale/unreadable synced) photos upgrade
    // once /download has landed.
    val canUpgrade = !item.isVideo && (effectiveLocalUri != null || fullResFile != null)
    var isUpgradedToFullRes by remember(item.id, imageRevision, forceCloudSource) {
        mutableStateOf(false)
    }
    var upgradedInPreview by remember(item.id, imageRevision, forceCloudSource) {
        mutableStateOf(false)
    }

    val previewZoomFraction = previewZoomableState.zoomFraction ?: 0f
    val isPreviewZoomed = previewZoomFraction > 0.01f

    LaunchedEffect(localFullResFailed, forceCloudSource, item.cloudId, fullResFile) {
        if (localFullResFailed || forceCloudSource) {
            upgradedInPreview = false
            isUpgradedToFullRes = false
            if (item.cloudId != null && fullResFile == null) {
                onFullResRequested()
            }
        }
    }

    // Separate ZoomableState for full-res at 1x so Telephoto never transitions one ZoomableState
    // from PainterDelegate to SubSamplingDelegate; early zoom upgrades previewImageState in-place.
    val showDualOverlay = canUpgrade && isUpgradedToFullRes && !upgradedInPreview
    val fullResZoomableState = if (showDualOverlay) {
        rememberZoomableState(zoomSpec = zoomSpec)
    } else {
        null
    }
    val fullResImageState = fullResZoomableState?.let { rememberZoomableImageState(it) }

    var hasDisplayedFullResInFullQuality by remember(item.id, imageRevision, showDualOverlay) {
        mutableStateOf(false)
    }
    val isFullResFullQuality = fullResImageState?.isImageDisplayedInFullQuality == true
    LaunchedEffect(item.id, imageRevision, showDualOverlay, isFullResFullQuality) {
        if (showDualOverlay && isFullResFullQuality) {
            hasDisplayedFullResInFullQuality = true
        }
    }

    val fullResReady = showDualOverlay && hasDisplayedFullResInFullQuality && !isPreviewZoomed
    val activeZoomableState = if (fullResReady && fullResZoomableState != null) {
        fullResZoomableState
    } else {
        previewZoomableState
    }

    LaunchedEffect(isOffscreen) {
        if (isOffscreen) {
            previewZoomableState.resetZoom()
            fullResZoomableState?.resetZoom()
            upgradedInPreview = false
            onZoomFractionChanged(0f)
        }
    }

    LaunchedEffect(isActivePage, isInfoPanelRequested) {
        if (isActivePage && isInfoPanelRequested) {
            previewZoomableState.resetZoom()
            fullResZoomableState?.resetZoom()
        }
    }

    LaunchedEffect(activeZoomableState, isActivePage) {
        if (isActivePage) {
            snapshotFlow { activeZoomableState.zoomFraction ?: 0f }.collect { fraction ->
                onZoomFractionChanged(fraction)
            }
        }
    }

    // Keep N ± 1 offscreen neighbors, opening transitions, and background predictive-back peeks on
    // lightweight previews; upgrade to full-res after settling or immediately on zoom.
    LaunchedEffect(
        item.id,
        imageRevision,
        forceCloudSource,
        item.isVideo,
        canUpgrade,
        effectiveLocalUri,
        fullResFile,
        isSettledPage,
        isPreviewZoomed,
        isActivePage,
        isOffscreen,
        isOpeningTransition,
        isTopEntry,
    ) {
        if (isOffscreen) {
            isUpgradedToFullRes = false
            return@LaunchedEffect
        }
        if (isOpeningTransition || !isTopEntry) {
            return@LaunchedEffect
        }
        if (isActivePage && !item.isVideo && isPreviewZoomed) {
            if (effectiveLocalUri == null && fullResFile == null) {
                onFullResRequested()
            }
            if (canUpgrade) {
                isUpgradedToFullRes = true
                upgradedInPreview = true
            }
        } else if (isActivePage && canUpgrade && isSettledPage) {
            if (effectiveLocalUri == null) {
                isUpgradedToFullRes = true
            } else {
                delay(FULL_RES_SETTLE_DELAY_MS)
                isUpgradedToFullRes = true
            }
        } else if (!canUpgrade) {
            isUpgradedToFullRes = false
        }
    }

    val fullResData = fullResFile?.let(Uri::fromFile) ?: effectiveLocalUri
    val useSimpleZoomablePreview = effectiveLocalUri == null && !upgradedInPreview
    val hasSubSamplingLayer = (showDualOverlay && fullResImageState?.isImageDisplayed == true) ||
        (upgradedInPreview && fullResData != null)

    return ZoomablePhotoUpgradeState(
        previewZoomableState = previewZoomableState,
        previewImageState = previewImageState,
        fullResImageState = fullResImageState,
        effectiveLocalUri = effectiveLocalUri,
        fullResData = fullResData,
        showDualOverlay = showDualOverlay,
        fullResReady = fullResReady,
        upgradedInPreview = upgradedInPreview,
        useSimpleZoomablePreview = useSimpleZoomablePreview,
        hasSubSamplingLayer = hasSubSamplingLayer,
        onLocalFullResFailed = { localFullResFailed = true },
    )
}

private const val FULL_RES_SETTLE_DELAY_MS = 180L
private const val MAX_ZOOM_FACTOR = 8f
