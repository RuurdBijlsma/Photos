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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PhotoLibrary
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ruurd.photos.core.network.BackupPreferences
import dev.ruurd.photos.core.permissions.MediaPermissions
import dev.ruurd.photos.domain.model.MediaAccessState
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.coroutines.launch

private const val PAGE_WELCOME = 0
private const val PAGE_GALLERY = 1
private const val PAGE_BACKUP = 2
private const val PAGE_NOTIFICATIONS = 3
private const val PAGE_DONE = 4
private const val PAGE_COUNT = 5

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

    fun goToPage(page: Int) {
        scope.launch { pagerState.animateScrollToPage(page) }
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
        mediaAccess = MediaPermissions.read(context)
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        notificationsGranted = hasNotificationPermission(context)
        goToPage(PAGE_DONE)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                mediaAccess = MediaPermissions.read(context)
                notificationsGranted = hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showNotifications = preferences.isAutoBackupEnabled
    val stepCount = if (showNotifications) PAGE_COUNT else PAGE_COUNT - 1
    val currentPage = pagerState.currentPage
    // Without a notification step, page 3 hosts Done so forward/back navigation never crosses a
    // hidden page.
    val isDonePage = currentPage == PAGE_DONE ||
        (currentPage == PAGE_NOTIFICATIONS && !showNotifications)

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
                if (!isDonePage) {
                    TextButton(
                        onClick = { finish() },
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
                    PAGE_WELCOME -> WelcomePage()

                    PAGE_GALLERY -> GalleryPage(mediaAccess = mediaAccess)

                    PAGE_BACKUP -> BackupPage(
                        preferences = preferences,
                        onAutoBackupChanged = viewModel::setAutoBackupEnabled,
                        onWifiOnlyChanged = viewModel::setWifiOnly,
                        onWhileChargingChanged = viewModel::setWhileChargingOnly,
                    )

                    PAGE_NOTIFICATIONS -> if (showNotifications) {
                        NotificationsPage(notificationsGranted = notificationsGranted)
                    } else {
                        DonePage(
                            mediaAccess = mediaAccess,
                            preferences = preferences,
                            notificationsGranted = notificationsGranted,
                        )
                    }

                    else -> DonePage(
                        mediaAccess = mediaAccess,
                        preferences = preferences,
                        notificationsGranted = notificationsGranted,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isDonePage) {
                    PrimaryOnboardingButton(
                        label = "Open Photos",
                        onClick = { finish() },
                    )
                } else {
                    when (currentPage) {
                        PAGE_WELCOME -> PrimaryOnboardingButton(
                            label = "Get started",
                            onClick = { goToPage(PAGE_GALLERY) },
                        )

                        PAGE_GALLERY -> if (mediaAccess.hasAnyAccess) {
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

                        PAGE_BACKUP -> PrimaryOnboardingButton(
                            label = "Continue",
                            onClick = { goToPage(PAGE_NOTIFICATIONS) },
                        )

                        PAGE_NOTIFICATIONS -> if (notificationsGranted) {
                            PrimaryOnboardingButton(
                                label = "Continue",
                                onClick = { goToPage(PAGE_DONE) },
                            )
                        } else {
                            PrimaryOnboardingButton(
                                label = "Allow notifications",
                                onClick = {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                            )
                            TextButton(onClick = { goToPage(PAGE_DONE) }) {
                                Text("Not now")
                            }
                        }

                        else -> PrimaryOnboardingButton(
                            label = "Open Photos",
                            onClick = { finish() },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomePage() {
    OnboardingPage(
        illustrationIcon = Icons.Outlined.PhotoLibrary,
        illustrationBadge = Icons.Default.Cloud,
        title = "Your photos, everywhere",
        body = "Browse your library and keep your phone's memories backed up to your own server.",
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PrivatenessCard(text = "Your photos stay yours. Only you and your server can see them.")
    }
}

@Composable
private fun GalleryPage(mediaAccess: MediaAccessState) {
    val granted = mediaAccess.hasAnyAccess
    OnboardingPage(
        illustrationIcon = Icons.Outlined.PhotoLibrary,
        illustrationBadge = if (granted) Icons.Default.CheckCircle else null,
        title = if (granted) "Gallery access is on" else "Find your photos",
        body = if (granted) {
            "Ruurd Photos can now browse this device's photos and videos."
        } else {
            "Allow gallery access so the app can show your local photos and back up your camera roll."
        },
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PrivatenessCard(
            text = if (granted) {
                "You can change this permission anytime in Android settings."
            } else {
                "Nothing leaves your phone unless you turn on backup. You can skip this and allow it later."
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
        title = "Back up automatically?",
        body = "Keep a copy of your camera roll on your server. It's off by default — turn it on whenever you're ready.",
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
                                "New photos will upload to your server"
                            } else {
                                "Your photos stay on this phone for now"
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
                            text = "Camera roll (DCIM) is included. You can pick more folders later in Backup settings.",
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
        title = if (notificationsGranted) "Notifications are on" else "Know when backup is running",
        body = if (notificationsGranted) {
            "Ruurd Photos can show upload progress and background backup status."
        } else {
            "Android shows an ongoing notification while photos upload in the background, so you can see progress and pause if needed."
        },
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        PrivatenessCard(
            text = if (notificationsGranted) {
                "You can change this anytime in Android settings."
            } else {
                "No marketing or spam — just backup status. You can skip this and allow it later in Android settings."
            },
        )
    }
}

@Composable
private fun DonePage(
    mediaAccess: MediaAccessState,
    preferences: BackupPreferences,
    notificationsGranted: Boolean,
) {
    OnboardingPage(
        illustrationIcon = Icons.Outlined.CloudDone,
        illustrationBadge = Icons.Default.CheckCircle,
        title = "You're all set",
        body = "Everything can be changed later from the avatar menu and Backup settings.",
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Card),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SummaryRow(
                    icon = Icons.Outlined.PhotoLibrary,
                    title = if (mediaAccess.hasAnyAccess) "Gallery access on" else "Gallery access off",
                    subtitle = if (mediaAccess.hasAnyAccess) {
                        "Your local photos are ready to browse"
                    } else {
                        "You can allow it later in Android settings"
                    },
                )
                SummaryRow(
                    icon = Icons.Outlined.CloudUpload,
                    title = if (preferences.isAutoBackupEnabled) "Auto backup on" else "Auto backup off",
                    subtitle = autoBackupSummary(preferences),
                )
                if (preferences.isAutoBackupEnabled) {
                    SummaryRow(
                        icon = Icons.Outlined.Notifications,
                        title = if (notificationsGranted) "Notifications on" else "Notifications off",
                        subtitle = if (notificationsGranted) {
                            "You'll see background backup progress"
                        } else {
                            "You can allow notifications later in Android settings"
                        },
                    )
                }
            }
        }
    }
}

private fun autoBackupSummary(preferences: BackupPreferences): String {
    if (!preferences.isAutoBackupEnabled) {
        return "Your photos stay on this phone for now"
    }
    val network = if (preferences.wifiOnly) "Wi-Fi only" else "Wi-Fi & mobile data"
    return if (preferences.whileChargingOnly) "$network · while charging" else network
}

@Composable
private fun OnboardingPage(
    illustrationIcon: ImageVector,
    illustrationBadge: ImageVector?,
    title: String,
    body: String,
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
        HeroIllustration(icon = illustrationIcon, badgeIcon = illustrationBadge)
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
    icon: ImageVector,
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
                .background(MaterialTheme.colorScheme.primaryContainer),
        )
        Box(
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
private fun SummaryRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(22.dp),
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
