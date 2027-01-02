package dev.ruurd.photos.features.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.R
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

private const val PAGE_WELCOME = 0
private const val PAGE_BACKUP = 1
private const val PAGE_NOTIFICATIONS = 2
private const val PAGE_COUNT = 3

@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onComplete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preferences by viewModel.preferences.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { PAGE_COUNT })
    var mediaAccess by remember { mutableStateOf(MediaPermissions.read(context)) }
    var notificationsGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    // True while the pager auto-advances after a permission grant, so the ON_RESUME observer
    // doesn't swap the page content mid-scroll (which reads as a jump).
    var transitioning by remember { mutableStateOf(false) }

    fun goToPage(page: Int) {
        scope.launch { pagerState.animateScrollToPage(page, animationSpec = pageScrollAnimation) }
    }

    fun finish() {
        MediaPermissions.markMediaAccessPrompted(context)
        MediaPermissions.markLocationAccessPrompted(context)
        onComplete()
    }

    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        MediaPermissions.markMediaAccessPrompted(context)
        MediaPermissions.markLocationAccessPrompted(context)
        if (MediaPermissions.read(context).hasAnyAccess) {
            // Advancing here saves the user a second tap. Refresh the page content only after
            // the scroll lands — the granted-state swap is invisible on a page we're leaving.
            transitioning = true
            scope.launch {
                pagerState.animateScrollToPage(PAGE_BACKUP, animationSpec = pageScrollAnimation)
                mediaAccess = MediaPermissions.read(context)
                transitioning = false
            }
        }
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        notificationsGranted = hasNotificationPermission(context)
        // The notification step is the last one; granting it finishes onboarding.
        if (notificationsGranted) finish()
    }
    // Skip still asks for gallery access — the app is unusable without it — then finishes.
    val skipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { finish() }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!transitioning) {
                    mediaAccess = MediaPermissions.read(context)
                }
                notificationsGranted = hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showNotifications = preferences.isAutoBackupEnabled
    val stepCount = if (showNotifications) PAGE_COUNT else PAGE_COUNT - 1
    val currentPage = pagerState.currentPage
    val lastPage = if (showNotifications) PAGE_NOTIFICATIONS else PAGE_BACKUP

    BackHandler(enabled = currentPage > PAGE_WELCOME) {
        goToPage((currentPage - 1).coerceAtLeast(PAGE_WELCOME))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        MaterialTheme.colorScheme.background,
                    ),
                ),
            )
            .safeDrawingPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .height(40.dp),
            ) {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(stepCount) { index ->
                        val active = index == currentPage
                        val dotWidth by animateDpAsState(
                            targetValue = if (active) 24.dp else 8.dp,
                            label = "onboardingDot",
                        )
                        Box(
                            modifier = Modifier
                                .height(8.dp)
                                .width(dotWidth)
                                .clip(CircleShape)
                                .background(
                                    if (active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                        )
                    }
                }
                if (currentPage < lastPage) {
                    TextButton(
                        onClick = {
                            if (mediaAccess.hasAnyAccess) {
                                finish()
                            } else {
                                skipLauncher.launch(MediaPermissions.requestedPermissions)
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Text("Skip")
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                userScrollEnabled = false,
                modifier = Modifier.weight(1f),
            ) { page ->
                when (page) {
                    PAGE_WELCOME -> WelcomeGalleryPage(mediaAccess = mediaAccess)

                    PAGE_BACKUP -> BackupPage(
                        preferences = preferences,
                        onAutoBackupChanged = viewModel::setAutoBackupEnabled,
                        onWifiOnlyChanged = viewModel::setWifiOnly,
                        onWhileChargingChanged = viewModel::setWhileChargingOnly,
                    )

                    else -> NotificationsPage(notificationsGranted = notificationsGranted)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when (currentPage) {
                    PAGE_WELCOME -> if (mediaAccess.hasAnyAccess) {
                        PrimaryOnboardingButton(
                            label = "Continue",
                            onClick = { goToPage(PAGE_BACKUP) },
                        )
                    } else {
                        PrimaryOnboardingButton(
                            label = "Allow gallery access",
                            onClick = {
                                mediaLauncher.launch(MediaPermissions.requestedPermissions)
                            },
                        )
                        TextButton(
                            onClick = {
                                MediaPermissions.markMediaAccessPrompted(context)
                                MediaPermissions.markLocationAccessPrompted(context)
                                goToPage(PAGE_BACKUP)
                            },
                        ) {
                            Text("Not now")
                        }
                    }

                    PAGE_BACKUP -> if (showNotifications) {
                        PrimaryOnboardingButton(
                            label = "Continue",
                            onClick = { goToPage(PAGE_NOTIFICATIONS) },
                        )
                    } else {
                        PrimaryOnboardingButton(
                            label = "Open Photos",
                            onClick = { finish() },
                        )
                    }

                    else -> if (notificationsGranted) {
                        PrimaryOnboardingButton(
                            label = "Open Photos",
                            onClick = { finish() },
                        )
                    } else {
                        PrimaryOnboardingButton(
                            label = "Allow notifications",
                            onClick = {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                        )
                        TextButton(onClick = { finish() }) {
                            Text("Not now")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeGalleryPage(mediaAccess: MediaAccessState) {
    val granted = mediaAccess.hasAnyAccess
    OnboardingPage(
        illustrationPainter = painterResource(R.drawable.icon_transparent),
        illustrationBadge = if (granted) Icons.Default.CheckCircle else null,
        title = "Welcome to Ruurd Photos",
        body = if (granted) {
            "Gallery access is on. See the photos on this phone and back them up to your own server."
        } else {
            "See the photos on this phone and back them up to your own server."
        },
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PrivatenessCard(
            text = if (granted) {
                "Photos are stored on your server, where only you can see them."
            } else {
                "Allow access so the app can read your photos and videos. Photos are stored on your server, where only you can see them."
            },
        )
    }
}

@Composable
private fun BackupPage(
    preferences: BackupPreferences,
    onAutoBackupChanged: (Boolean) -> Unit,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onWhileChargingChanged: (Boolean) -> Unit,
) {
    OnboardingPage(
        illustrationIcon = Icons.Outlined.CloudUpload,
        illustrationBadge = if (preferences.isAutoBackupEnabled) Icons.Default.CheckCircle else null,
        title = "Automatic backup",
        body = "Upload new photos to your server as they're added.",
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Card),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PhotosRadii.NestedCard))
                        .clickable { onAutoBackupChanged(!preferences.isAutoBackupEnabled) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Automatic backup",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        )
                        Text(
                            text = if (preferences.isAutoBackupEnabled) {
                                "New photos upload to your server"
                            } else {
                                "Photos stay on this phone"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = preferences.isAutoBackupEnabled,
                        onCheckedChange = onAutoBackupChanged,
                    )
                }

                AnimatedVisibility(visible = preferences.isAutoBackupEnabled) {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PreferenceToggleRow(
                            icon = Icons.Outlined.Wifi,
                            title = "Wi-Fi only",
                            subtitle = "Wait for Wi-Fi to upload",
                            checked = preferences.wifiOnly,
                            onCheckedChange = onWifiOnlyChanged,
                        )
                        PreferenceToggleRow(
                            icon = Icons.Outlined.BatteryChargingFull,
                            title = "Only while charging",
                            subtitle = "Save battery while uploading",
                            checked = preferences.whileChargingOnly,
                            onCheckedChange = onWhileChargingChanged,
                        )
                        Text(
                            text = "Camera roll (DCIM) is included. You can pick more folders later in backup settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationsPage(notificationsGranted: Boolean) {
    OnboardingPage(
        illustrationIcon = Icons.Outlined.Notifications,
        illustrationBadge = if (notificationsGranted) Icons.Default.CheckCircle else null,
        title = if (notificationsGranted) "Notifications are on" else "Backup notifications",
        body = if (notificationsGranted) {
            "Ruurd Photos can show upload progress and background backup status."
        } else {
            "Android shows an ongoing notification while photos upload, so you can follow progress and pause if needed."
        },
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PrivatenessCard(
            text = if (notificationsGranted) {
                "You can turn notifications off later in Android settings."
            } else {
                "Only shown while backups run. You can turn notifications off later in Android settings."
            },
        )
    }
}

@Composable
private fun OnboardingPage(
    illustrationBadge: ImageVector?,
    title: String,
    body: String,
    illustrationIcon: ImageVector? = null,
    illustrationPainter: Painter? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        HeroIllustration(icon = illustrationIcon, painter = illustrationPainter, badgeIcon = illustrationBadge)
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

@Composable
private fun HeroIllustration(
    icon: ImageVector?,
    painter: Painter?,
    badgeIcon: ImageVector?,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "onboardingHero")
    val pulse by transition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "onboardingHeroPulse",
    )
    Box(
        modifier = modifier.size(220.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(150.dp)
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                }
                .clip(CircleShape)
                // Light so the colorful logo keeps its contrast on both themes.
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)),
        )
        when {
            painter != null -> SpinningLogo(
                painter = painter,
                modifier = Modifier.size(96.dp),
            )

            icon != null -> Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(PhotosRadii.Card))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(56.dp),
                )
            }
        }
        if (badgeIcon != null) {
            Box(
                modifier = Modifier
                    .offset(x = 54.dp, y = 52.dp)
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = badgeIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .offset(x = (-76).dp, y = (-68).dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
        )
        Box(
            modifier = Modifier
                .offset(x = 84.dp, y = (-42).dp)
                .size(12.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        )
    }
}

private const val INTRO_SPIN_NANOS = 1_200_000_000L

// Slower, eased page transitions; the pager default felt abrupt.
private val pageScrollAnimation = tween<Float>(durationMillis = 500, easing = FastOutSlowInEasing)

/**
 * Logo that does one intro revolution when the wizard appears, then spins on tap with the same
 * physics as the web app bar logo: impulse per tap, friction decay, snap to the nearest full
 * rotation.
 */
@Composable
private fun SpinningLogo(
    painter: Painter,
    modifier: Modifier = Modifier,
) {
    var angle by remember { mutableFloatStateOf(0f) }
    var velocity by remember { mutableFloatStateOf(0f) }
    var runId by remember { mutableIntStateOf(0) }

    LaunchedEffect(runId) {
        var last = withFrameNanos { it }
        var introNanos = if (runId == 0) 0L else INTRO_SPIN_NANOS
        while (true) {
            val now = withFrameNanos { it }
            val deltaNanos = (now - last).coerceAtMost(64_000_000L)
            last = now
            if (introNanos < INTRO_SPIN_NANOS) {
                introNanos += deltaNanos
                angle = 360f * FastOutSlowInEasing.transform((introNanos.toFloat() / INTRO_SPIN_NANOS).coerceIn(0f, 1f))
            } else {
                val deltaMs = deltaNanos / 1_000_000f
                angle += velocity * deltaMs
                velocity *= 0.96f.pow(deltaMs / 16.67f)
                if (velocity < 0.05f) {
                    val target = round(angle / 360f) * 360f
                    val diff = target - angle
                    if (abs(diff) < 0.5f) {
                        angle = 0f
                        velocity = 0f
                        return@LaunchedEffect
                    }
                    angle += diff * minOf(1f, (deltaMs / 16.67f) * 0.15f)
                }
            }
        }
    }

    Image(
        painter = painter,
        contentDescription = null,
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures {
                    velocity += 0.72f
                    runId++
                }
            }
            .graphicsLayer { rotationZ = angle },
    )
}

@Composable
private fun PrivatenessCard(text: String) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PreferenceToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(PhotosRadii.NestedCard))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun PrimaryOnboardingButton(
    label: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

private fun hasNotificationPermission(context: Context): Boolean = ContextCompat.checkSelfPermission(
    context,
    Manifest.permission.POST_NOTIFICATIONS,
) == PackageManager.PERMISSION_GRANTED
