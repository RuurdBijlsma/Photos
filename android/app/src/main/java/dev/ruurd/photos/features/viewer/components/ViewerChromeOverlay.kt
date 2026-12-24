package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.LocalMediaInfo
import dev.ruurd.photos.domain.model.MediaDetails
import dev.ruurd.photos.domain.model.MediaInfoFormat

/**
 * Floating viewer chrome (top bar, overflow menu, bottom action pill, and video controls) plus
 * status/bottom scrims. Anchored to the screen edges; the Back button can remain visible
 * independently while the info panel is open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ViewerChromeOverlay(
    alpha: Float,
    currentItem: TimelineMediaProjection?,
    currentDetails: MediaDetails?,
    currentLocalInfo: LocalMediaInfo?,
    isShareEnabled: Boolean,
    isCopyEnabled: Boolean,
    isAddToEnabled: Boolean,
    onBack: () -> Unit,
    onAbout: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onAddTo: () -> Unit,
    modifier: Modifier = Modifier,
    backButtonAlpha: Float = alpha,
    isSharing: Boolean = false,
    isCopying: Boolean = false,
    isRotateEnabled: Boolean = false,
    isRotateVisible: Boolean = isRotateEnabled,
    isReprocessVisible: Boolean = currentItem?.cloudId != null,
    isReprocessEnabled: Boolean = false,
    isFindSimilarVisible: Boolean = false,
    isFindSimilarEnabled: Boolean = false,
    isLocalOverwriteFailed: Boolean = false,
    isRetryingLocalOverwrite: Boolean = false,
    isDeleteVisible: Boolean = true,
    isDeleteEnabled: Boolean = false,
    isBackUpVisible: Boolean = false,
    isWallpaperVisible: Boolean = false,
    isSettingWallpaper: Boolean = false,
    isMotionVisible: Boolean = false,
    isMotionPlaying: Boolean = false,
    onRotate: () -> Unit = {},
    onReprocess: () -> Unit = {},
    onFindSimilar: () -> Unit = {},
    onBackUp: () -> Unit = {},
    onSetWallpaper: () -> Unit = {},
    onToggleMotion: () -> Unit = {},
    onRetryLocalOverwrite: () -> Unit = {},
    onDelete: () -> Unit = {},
    videoChromeState: ViewerVideoChromeState? = null,
    canJumpToTimeline: Boolean = false,
    onJumpToTimeline: () -> Unit = {},
    isBinMode: Boolean = false,
    isBinActionEnabled: Boolean = false,
    isPermanentDeleteVisible: Boolean = false,
    onRestore: () -> Unit = {},
    onDeletePermanently: () -> Unit = {},
) {
    // Ignoring visibility keeps the top bar anchored when statusBars() animates back in on tap.
    val statusBarPadding = WindowInsets.statusBarsIgnoringVisibility
        .asPaddingValues()
        .calculateTopPadding()
    val navBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val topTitle = remember(currentItem, currentDetails, currentLocalInfo) {
        MediaInfoFormat.viewerTopTitle(currentDetails, currentItem, currentLocalInfo)
    }
    val topSubtitle = remember(currentItem, currentDetails, currentLocalInfo) {
        MediaInfoFormat.viewerTopSubtitle(currentDetails, currentItem, currentLocalInfo)
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (alpha > 0.01f) {
            ViewerStatusBarScrim(
                statusBarHeight = statusBarPadding,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .graphicsLayer { this.alpha = alpha },
            )
        }

        ViewerTopBar(
            alpha = alpha,
            backButtonAlpha = backButtonAlpha,
            topTitle = topTitle,
            topSubtitle = topSubtitle,
            currentItem = currentItem,
            isCopyEnabled = isCopyEnabled,
            isCopying = isCopying,
            isRotateVisible = isRotateVisible,
            isRotateEnabled = isRotateEnabled,
            isReprocessVisible = isReprocessVisible,
            isReprocessEnabled = isReprocessEnabled,
            isFindSimilarVisible = isFindSimilarVisible,
            isFindSimilarEnabled = isFindSimilarEnabled,
            isBackUpVisible = isBackUpVisible,
            isWallpaperVisible = isWallpaperVisible,
            isSettingWallpaper = isSettingWallpaper,
            videoChromeState = videoChromeState,
            onBack = onBack,
            onAbout = onAbout,
            onCopy = onCopy,
            onRotate = onRotate,
            onReprocess = onReprocess,
            onFindSimilar = onFindSimilar,
            onBackUp = onBackUp,
            onSetWallpaper = onSetWallpaper,
            canJumpToTimeline = canJumpToTimeline,
            onJumpToTimeline = onJumpToTimeline,
            isMotionVisible = isMotionVisible,
            isMotionPlaying = isMotionPlaying,
            onToggleMotion = onToggleMotion,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = statusBarPadding + 6.dp, start = 8.dp, end = 8.dp),
            isBinMode = isBinMode,
        )

        if (alpha > 0.01f) {
            if (currentItem?.isVideo == true && videoChromeState != null) {
                ViewerBottomControlsScrim(
                    navBarHeight = navBarPadding,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .graphicsLayer { this.alpha = alpha },
                )
            }

            ViewerBottomBar(
                isVideo = currentItem?.isVideo == true,
                videoChromeState = videoChromeState,
                isLocalOverwriteFailed = isLocalOverwriteFailed,
                isRetryingLocalOverwrite = isRetryingLocalOverwrite,
                isShareEnabled = isShareEnabled,
                isSharing = isSharing,
                isAddToEnabled = isAddToEnabled,
                isDeleteVisible = isDeleteVisible,
                isDeleteEnabled = isDeleteEnabled,
                onRetryLocalOverwrite = onRetryLocalOverwrite,
                onShare = onShare,
                onAddTo = onAddTo,
                onDelete = onDelete,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBarPadding + 14.dp)
                    .graphicsLayer { this.alpha = alpha },
                isBinMode = isBinMode,
                isBinActionEnabled = isBinActionEnabled,
                isPermanentDeleteVisible = isPermanentDeleteVisible,
                onRestore = onRestore,
                onDeletePermanently = onDeletePermanently,
            )
        }
    }
}
