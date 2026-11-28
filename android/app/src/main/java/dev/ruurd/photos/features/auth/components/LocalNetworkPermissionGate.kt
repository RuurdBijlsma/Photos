package dev.ruurd.photos.features.auth.components

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import dev.ruurd.photos.core.network.isLikelyLocalServerUrl

private const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

@Stable
internal class LocalNetworkGate(
    private val context: Context,
    private val serverUrlProvider: () -> String,
    private val launchPermissionRequest: (String) -> Unit,
) {
    var hasPermission by mutableStateOf(checkPermission())
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var pendingAction: (() -> Unit)? = null

    fun clearError() {
        errorMessage = null
    }

    fun requestPermission() {
        launchPermissionRequest(PERMISSION_ACCESS_LOCAL_NETWORK)
    }

    fun runIfAllowed(
        requirePermissionAlways: Boolean = false,
        action: () -> Unit,
    ) {
        errorMessage = null
        if (Build.VERSION.SDK_INT >= 37) {
            val granted = checkPermission()
            hasPermission = granted
            if (!granted && (requirePermissionAlways || isLikelyLocalServerUrl(serverUrlProvider()))) {
                pendingAction = action
                launchPermissionRequest(PERMISSION_ACCESS_LOCAL_NETWORK)
                return
            }
        }
        action()
    }

    internal fun onPermissionResult(granted: Boolean) {
        hasPermission = granted
        val action = pendingAction
        pendingAction = null
        if (granted) {
            errorMessage = null
            action?.invoke()
        } else {
            errorMessage =
                "Local network permission is required to find or connect to a server on your Wi-Fi/LAN."
        }
    }

    private fun checkPermission(): Boolean = Build.VERSION.SDK_INT < 37 ||
        ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) ==
        PackageManager.PERMISSION_GRANTED
}

@Composable
internal fun rememberLocalNetworkGate(serverUrl: String): LocalNetworkGate {
    val context = LocalContext.current
    val currentServerUrl by rememberUpdatedState(serverUrl)

    lateinit var gate: LocalNetworkGate
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        gate.onPermissionResult(granted)
    }

    gate = remember(context, launcher) {
        LocalNetworkGate(
            context = context,
            serverUrlProvider = { currentServerUrl },
            launchPermissionRequest = launcher::launch,
        )
    }
    return gate
}
