package dev.ruurd.photos.features.auth.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ruurd.photos.domain.model.DiscoveredServer
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

@Composable
internal fun ServerConnectionSection(
    serverUrl: String,
    isLoading: Boolean,
    isTestingServer: Boolean,
    serverTestSuccess: Boolean?,
    isScanningLan: Boolean,
    scanProgress: Float?,
    hasScannedLan: Boolean,
    discoveredServers: ImmutableList<DiscoveredServer>,
    hasError: Boolean,
    onServerUrlChanged: (String) -> Unit,
    onSchemeSelected: (String) -> Unit,
    onTestConnectionClick: () -> Unit,
    onScanLanClick: () -> Unit,
    onSelectDiscoveredServer: (DiscoveredServer) -> Unit,
    onNextFocus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = onServerUrlChanged,
                label = { Text("Server URL") },
                placeholder = { Text("https://photos.ruurd.dev") },
                leadingIcon = { Icon(Icons.Default.Dns, contentDescription = null) },
                trailingIcon = {
                    if (isTestingServer) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else if (serverTestSuccess == true) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Online",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    } else if (serverTestSuccess == false) {
                        Icon(
                            Icons.Default.Error,
                            contentDescription = "Error",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(onNext = { onNextFocus() }),
                shape = RoundedCornerShape(PhotosRadii.NestedCard),
                modifier = Modifier.weight(1f),
            )

            FilledTonalIconButton(
                onClick = onScanLanClick,
                enabled = !isLoading,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(50.dp),
            ) {
                Icon(
                    imageVector = if (isScanningLan) Icons.Default.Close else Icons.Default.WifiFind,
                    contentDescription = if (isScanningLan) {
                        "Cancel local network scan"
                    } else {
                        "Scan Wi-Fi for servers"
                    },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UrlSchemeChip(
                scheme = "http",
                selected = serverUrl.startsWith("http://", ignoreCase = true),
                onClick = { onSchemeSelected("http") },
            )
            UrlSchemeChip(
                scheme = "https",
                selected = serverUrl.startsWith("https://", ignoreCase = true),
                onClick = { onSchemeSelected("https") },
            )
            Spacer(modifier = Modifier.weight(1f))
            OutlinedButton(
                onClick = onTestConnectionClick,
                shape = CircleShape,
                enabled = !isLoading,
            ) {
                Text(
                    text = if (isTestingServer) "Cancel" else "Test Connection",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }

        LanDiscoverySection(
            isScanningLan = isScanningLan,
            scanProgress = scanProgress,
            hasScannedLan = hasScannedLan,
            serverUrl = serverUrl,
            discoveredServers = discoveredServers,
            hasError = hasError,
            onSelectServer = onSelectDiscoveredServer,
        )
    }
}
