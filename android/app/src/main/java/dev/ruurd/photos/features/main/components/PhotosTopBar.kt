package dev.ruurd.photos.features.main.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ruurd.photos.R
import dev.ruurd.photos.domain.model.SyncState
import dev.ruurd.photos.domain.model.User
import dev.ruurd.photos.features.albums.CollaboratorAvatar
import kotlinx.coroutines.isActive
import kotlin.math.ceil

/** Height of the top bar content, excluding the status bar inset. */
val PhotosTopBarHeight = 56.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotosTopBar(
    currentUser: User?,
    serverUrl: String,
    isOnline: Boolean,
    syncState: SyncState,
    onAvatarClick: () -> Unit,
    modifier: Modifier = Modifier,
    hasSyncError: Boolean = false,
    pullToRefreshState: PullToRefreshState? = null,
    onStatusPillClick: () -> Unit = {},
) {
    val isSyncing = syncState == SyncState.SYNCING
    val isPulling = pullToRefreshState?.isPulling == true
    val isArmed = pullToRefreshState?.isArmed == true

    // Spin the flower-petal mark smoothly while syncing and coast upright when done.
    val syncSpinAngle = remember { Animatable(0f) }
    LaunchedEffect(isSyncing) {
        if (isSyncing) {
            var lastFrameNanos = withInfiniteAnimationFrameNanos { it }
            while (isActive) {
                val frameNanos = withInfiniteAnimationFrameNanos { it }
                val dtSeconds = ((frameNanos - lastFrameNanos) / 1_000_000_000f)
                    .coerceIn(0f, 0.05f)
                lastFrameNanos = frameNanos
                syncSpinAngle.snapTo(syncSpinAngle.value + dtSeconds * 220f)
            }
        } else if (syncSpinAngle.value != 0f) {
            val target = ceil(syncSpinAngle.value / 360f) * 360f
            syncSpinAngle.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = Spring.StiffnessLow,
                ),
            )
            syncSpinAngle.snapTo(0f)
        }
    }

    val logoScale by animateFloatAsState(
        targetValue = if (isPulling && isArmed && !isSyncing) 1.12f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
        label = "logo_pull_scale",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
            .height(PhotosTopBarHeight)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = R.drawable.icon_transparent),
            contentDescription = "Ruurd Photos",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(32.dp)
                .graphicsLayer {
                    val pullProgress = pullToRefreshState?.pullProgress ?: 0f
                    rotationZ = syncSpinAngle.value + pullProgress * 220f
                    scaleX = logoScale
                    scaleY = logoScale
                },
        )

        SyncStatusPill(
            isOnline = isOnline,
            syncState = syncState,
            hasSyncError = hasSyncError,
            pullToRefreshState = pullToRefreshState,
            onClick = onStatusPillClick,
            modifier = Modifier.align(Alignment.Center),
        )

        val avatarId = currentUser?.avatarId
        if (avatarId.isNullOrBlank()) {
            // Legacy initial circle when no profile picture is set.
            val initial = currentUser?.name?.take(1)?.uppercase()
                ?: currentUser?.email?.take(1)?.uppercase()
                ?: "U"

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable(onClick = onAvatarClick),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initial,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    ),
                )
            }
        } else {
            CollaboratorAvatar(
                name = currentUser.name,
                avatarId = avatarId,
                baseUrl = serverUrl,
                size = 38.dp,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(CircleShape)
                    .clickable(onClick = onAvatarClick),
            )
        }
    }
}
