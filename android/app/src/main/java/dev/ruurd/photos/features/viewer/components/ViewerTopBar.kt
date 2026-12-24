package dev.ruurd.photos.features.viewer.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MotionPhotosPaused
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ruurd.photos.R
import dev.ruurd.photos.core.database.entity.TimelineMediaProjection
import dev.ruurd.photos.domain.model.VideoPlaybackPolicy
import dev.ruurd.photos.ui.theme.MontserratFontFamily

@Composable
internal fun ViewerTopBar(
    alpha: Float,
    backButtonAlpha: Float,
    topTitle: String?,
    topSubtitle: String?,
    currentItem: TimelineMediaProjection?,
    isCopyEnabled: Boolean,
    isCopying: Boolean,
    isRotateVisible: Boolean,
    isRotateEnabled: Boolean,
    isReprocessVisible: Boolean,
    isReprocessEnabled: Boolean,
    isFindSimilarVisible: Boolean,
    isFindSimilarEnabled: Boolean,
    isBackUpVisible: Boolean,
    isWallpaperVisible: Boolean,
    isSettingWallpaper: Boolean,
    videoChromeState: ViewerVideoChromeState?,
    onBack: () -> Unit,
    onAbout: () -> Unit,
    onCopy: () -> Unit,
    onRotate: () -> Unit,
    onReprocess: () -> Unit,
    onFindSimilar: () -> Unit,
    onBackUp: () -> Unit,
    onSetWallpaper: () -> Unit,
    canJumpToTimeline: Boolean,
    onJumpToTimeline: () -> Unit,
    isMotionVisible: Boolean,
    isMotionPlaying: Boolean,
    onToggleMotion: () -> Unit,
    modifier: Modifier = Modifier,
    isBinMode: Boolean = false,
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (backButtonAlpha > 0.01f) {
                ViewerCircleButton(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                    modifier = Modifier.graphicsLayer { this.alpha = backButtonAlpha },
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (alpha > 0.01f && (topTitle != null || topSubtitle != null)) {
                    val pillModifier = Modifier.graphicsLayer { this.alpha = alpha }
                    val pillContent: @Composable () -> Unit = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(
                                horizontal = 14.dp,
                                vertical = if (topSubtitle != null) 6.dp else 9.dp,
                            ),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                topTitle?.let { title ->
                                    Text(
                                        text = title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontFamily = MontserratFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            lineHeight = 16.sp,
                                        ),
                                        color = Color.White,
                                    )
                                }
                                topSubtitle?.let { subtitle ->
                                    Text(
                                        text = subtitle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                        ),
                                        color = Color.White.copy(alpha = 0.8f),
                                    )
                                }
                            }
                            if (canJumpToTimeline) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.8f),
                                    modifier = Modifier
                                        .padding(start = 2.dp)
                                        .size(16.dp),
                                )
                            }
                        }
                    }
                    if (canJumpToTimeline) {
                        Surface(
                            onClick = onJumpToTimeline,
                            shape = CircleShape,
                            color = ViewerPillColor,
                            border = ViewerPillBorder,
                            modifier = pillModifier,
                        ) {
                            pillContent()
                        }
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = ViewerPillColor,
                            border = ViewerPillBorder,
                            modifier = pillModifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                        ) {
                            pillContent()
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (alpha > 0.01f) {
                ViewerOverflowMenuButton(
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
                    onAbout = onAbout,
                    onCopy = onCopy,
                    onRotate = onRotate,
                    onReprocess = onReprocess,
                    onFindSimilar = onFindSimilar,
                    onBackUp = onBackUp,
                    onSetWallpaper = onSetWallpaper,
                    modifier = Modifier.graphicsLayer { this.alpha = alpha },
                    isBinMode = isBinMode,
                )
            }
        }
        if (alpha > 0.01f && isMotionVisible) {
            // Mode pills live in one row under the top bar so future modes (e.g. panorama) join here.
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .graphicsLayer { this.alpha = alpha },
            ) {
                MotionPhotoPill(
                    isPlaying = isMotionPlaying,
                    onToggle = onToggleMotion,
                )
            }
        }
    }
}

@Composable
private fun MotionPhotoPill(
    isPlaying: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onToggle,
        shape = CircleShape,
        color = ViewerPillColor,
        border = ViewerPillBorder,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            if (isPlaying) {
                Icon(
                    imageVector = Icons.Outlined.MotionPhotosPaused,
                    contentDescription = "Stop motion photo",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                // The bundled MotionPhotosOn icon dropped its play glyph and now draws only a ring.
                Icon(
                    painter = painterResource(R.drawable.ic_motion_photo_play),
                    contentDescription = "Play motion photo",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Motion",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun ViewerOverflowMenuButton(
    currentItem: TimelineMediaProjection?,
    isCopyEnabled: Boolean,
    isCopying: Boolean,
    isRotateVisible: Boolean,
    isRotateEnabled: Boolean,
    isReprocessVisible: Boolean,
    isReprocessEnabled: Boolean,
    isFindSimilarVisible: Boolean,
    isFindSimilarEnabled: Boolean,
    isBackUpVisible: Boolean,
    isWallpaperVisible: Boolean,
    isSettingWallpaper: Boolean,
    videoChromeState: ViewerVideoChromeState?,
    onAbout: () -> Unit,
    onCopy: () -> Unit,
    onRotate: () -> Unit,
    onReprocess: () -> Unit,
    onFindSimilar: () -> Unit,
    onBackUp: () -> Unit,
    onSetWallpaper: () -> Unit,
    modifier: Modifier = Modifier,
    isBinMode: Boolean = false,
) {
    var isMenuExpanded by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        ViewerCircleButton(
            imageVector = Icons.Default.MoreVert,
            contentDescription = "Options",
            onClick = { isMenuExpanded = true },
        )

        DropdownMenu(
            expanded = isMenuExpanded,
            onDismissRequest = { isMenuExpanded = false },
        ) {
            if (!isBinMode && isBackUpVisible) {
                DropdownMenuItem(
                    text = { Text("Back up") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.CloudUpload, contentDescription = null)
                    },
                    onClick = {
                        isMenuExpanded = false
                        onBackUp()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("About") },
                leadingIcon = { Icon(imageVector = Icons.Outlined.Info, contentDescription = null) },
                onClick = {
                    isMenuExpanded = false
                    onAbout()
                },
            )
            if (currentItem?.isVideo == true && videoChromeState != null) {
                DropdownMenuItem(
                    text = { Text("Playback speed") },
                    leadingIcon = { Icon(imageVector = Icons.Outlined.Speed, contentDescription = null) },
                    trailingIcon = {
                        Text(
                            text = VideoPlaybackPolicy.formatSpeed(videoChromeState.playbackSpeed),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = {
                        isMenuExpanded = false
                        showSpeedDialog = true
                    },
                )
                DropdownMenuItem(
                    text = { Text("Loop video") },
                    leadingIcon = { Icon(imageVector = Icons.Outlined.Repeat, contentDescription = null) },
                    trailingIcon = if (videoChromeState.isLoopEnabled) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Enabled",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        isMenuExpanded = false
                        videoChromeState.onToggleLoop()
                    },
                )
            }
            if (!isBinMode && currentItem != null && !currentItem.isVideo && isCopyEnabled) {
                DropdownMenuItem(
                    text = { Text(if (isCopying) "Copying…" else "Copy") },
                    enabled = !isCopying,
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.ContentCopy, contentDescription = null)
                    },
                    onClick = {
                        isMenuExpanded = false
                        onCopy()
                    },
                )
            }
            if (!isBinMode && isRotateVisible) {
                DropdownMenuItem(
                    text = { Text("Rotate") },
                    enabled = isRotateEnabled,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.RotateRight,
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        isMenuExpanded = false
                        onRotate()
                    },
                )
            }
            if (!isBinMode && isFindSimilarVisible) {
                DropdownMenuItem(
                    text = { Text("Find similar images") },
                    enabled = isFindSimilarEnabled,
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.ImageSearch, contentDescription = null)
                    },
                    onClick = {
                        isMenuExpanded = false
                        onFindSimilar()
                    },
                )
            }
            if (!isBinMode && isReprocessVisible) {
                DropdownMenuItem(
                    text = { Text("Reprocess") },
                    enabled = isReprocessEnabled,
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.Refresh, contentDescription = null)
                    },
                    onClick = {
                        isMenuExpanded = false
                        onReprocess()
                    },
                )
            }
            if (!isBinMode && isWallpaperVisible) {
                DropdownMenuItem(
                    text = {
                        Text(if (isSettingWallpaper) "Setting wallpaper…" else "Set as wallpaper")
                    },
                    enabled = !isSettingWallpaper,
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.Wallpaper, contentDescription = null)
                    },
                    onClick = {
                        isMenuExpanded = false
                        onSetWallpaper()
                    },
                )
            }
        }
    }

    if (showSpeedDialog && videoChromeState != null) {
        PlaybackSpeedDialog(
            currentSpeed = videoChromeState.playbackSpeed,
            onSelectSpeed = videoChromeState.onSelectSpeed,
            onDismiss = { showSpeedDialog = false },
        )
    }
}

@Composable
internal fun ViewerStatusBarScrim(
    statusBarHeight: Dp,
    modifier: Modifier = Modifier,
) {
    if (statusBarHeight <= 0.dp) return
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + VIEWER_STATUS_BAR_SCRIM_TAIL)
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Black.copy(alpha = 0.72f),
                    0.65f to Color.Black.copy(alpha = 0.35f),
                    1.0f to Color.Transparent,
                ),
            ),
    )
}

@Composable
internal fun ViewerCircleButton(
    imageVector: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(ViewerPillColor)
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

private val VIEWER_STATUS_BAR_SCRIM_TAIL = 14.dp
