package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.VideoQuality
import dev.ruurd.photos.domain.model.VideoQualityOption
import dev.ruurd.photos.ui.theme.LocalSemanticColors
import kotlinx.collections.immutable.ImmutableList

@Immutable
data class ViewerVideoChromeState(
    val isPlaying: Boolean,
    val isMuted: Boolean,
    val isLoopEnabled: Boolean,
    val playbackSpeed: Float,
    val durationMs: Long,
    val positionMsProvider: () -> Long,
    val bufferedMsProvider: () -> Long,
    val activeQuality: VideoQuality?,
    val qualityOptions: ImmutableList<VideoQualityOption>,
    val showQualitySelector: Boolean,
    val onTogglePlayPause: () -> Unit,
    val onToggleMute: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onSelectQuality: (VideoQuality) -> Unit,
    val onSelectSpeed: (Float) -> Unit,
    val onToggleLoop: () -> Unit,
)

/** Dark translucent scrim with a hairline highlight, matching the web viewer's pills. */
internal val ViewerPillColor = Color.Black.copy(alpha = 0.55f)
internal val ViewerPillBorder = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))

@Composable
internal fun ViewerBottomBar(
    isVideo: Boolean,
    videoChromeState: ViewerVideoChromeState?,
    isLocalOverwriteFailed: Boolean,
    isRetryingLocalOverwrite: Boolean,
    isShareEnabled: Boolean,
    isSharing: Boolean,
    isAddToEnabled: Boolean,
    onRetryLocalOverwrite: () -> Unit,
    onShare: () -> Unit,
    onAddTo: () -> Unit,
    modifier: Modifier = Modifier,
    isDeleteVisible: Boolean = true,
    isDeleteEnabled: Boolean = false,
    onDelete: () -> Unit = {},
    isMotionVisible: Boolean = false,
    isMotionPlaying: Boolean = false,
    onToggleMotion: () -> Unit = {},
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier,
    ) {
        if (isVideo && videoChromeState != null) {
            VideoControlsBar(
                isPlaying = videoChromeState.isPlaying,
                isMuted = videoChromeState.isMuted,
                durationMs = videoChromeState.durationMs,
                positionMsProvider = videoChromeState.positionMsProvider,
                bufferedMsProvider = videoChromeState.bufferedMsProvider,
                activeQuality = videoChromeState.activeQuality,
                qualityOptions = videoChromeState.qualityOptions,
                showQualitySelector = videoChromeState.showQualitySelector,
                onTogglePlayPause = videoChromeState.onTogglePlayPause,
                onToggleMute = videoChromeState.onToggleMute,
                onSeekTo = videoChromeState.onSeekTo,
                onSelectQuality = videoChromeState.onSelectQuality,
            )
            Spacer(modifier = Modifier.height(10.dp))
        } else if (isLocalOverwriteFailed) {
            LocalOverwriteRetryPill(
                isRetrying = isRetryingLocalOverwrite,
                onRetry = onRetryLocalOverwrite,
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (isMotionVisible) {
            MotionPill(
                isPlaying = isMotionPlaying,
                onToggle = onToggleMotion,
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        Surface(
            shape = CircleShape,
            color = ViewerPillColor,
            border = ViewerPillBorder,
            // Consume taps outside the action targets so gestures do not pass through to the image.
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerPillAction(
                    imageVector = Icons.Default.Share,
                    label = if (isSharing) "Preparing…" else "Share",
                    enabled = isShareEnabled && !isSharing,
                    isLoading = isSharing,
                    onClick = onShare,
                )
                ViewerPillAction(
                    imageVector = Icons.Default.Add,
                    label = "Add to",
                    enabled = isAddToEnabled,
                    onClick = onAddTo,
                )
                if (isDeleteVisible) {
                    ViewerPillAction(
                        imageVector = Icons.Outlined.Delete,
                        label = "Bin",
                        enabled = isDeleteEnabled,
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ViewerBottomControlsScrim(
    navBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(navBarHeight + VIEWER_BOTTOM_SCRIM_HEIGHT)
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.38f to Color.Black.copy(alpha = 0.48f),
                    1.0f to Color.Black.copy(alpha = 0.78f),
                ),
            ),
    )
}

@Composable
private fun LocalOverwriteRetryPill(
    isRetrying: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val warningTint = LocalSemanticColors.current.offline
    Surface(
        shape = CircleShape,
        color = ViewerPillColor,
        border = ViewerPillBorder,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = warningTint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Device copy not updated",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(enabled = !isRetrying, onClick = onRetry)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isRetrying) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp),
                    )
                } else {
                    Text(
                        text = "Retry",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun MotionPill(
    isPlaying: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = if (isPlaying) "Stop" else "Motion"
    Surface(
        shape = CircleShape,
        color = ViewerPillColor,
        border = ViewerPillBorder,
        onClick = onToggle,
        modifier = modifier,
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

@Composable
private fun ViewerPillAction(
    imageVector: ImageVector,
    label: String,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    onClick: () -> Unit = {},
) {
    val contentTint = if (enabled || isLoading) Color.White else Color.White.copy(alpha = 0.5f)
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = contentTint,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
        } else {
            Icon(
                imageVector = imageVector,
                contentDescription = label,
                tint = contentTint,
                modifier = Modifier.size(21.dp),
            )
        }
        Spacer(modifier = Modifier.width(7.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentTint,
        )
    }
}

private val VIEWER_BOTTOM_SCRIM_HEIGHT = 190.dp
