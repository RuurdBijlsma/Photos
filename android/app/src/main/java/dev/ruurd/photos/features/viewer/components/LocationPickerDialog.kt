package dev.ruurd.photos.features.viewer.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.ruurd.photos.domain.model.MapInitialCamera
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.domain.model.resolveMapStylePreset
import dev.ruurd.photos.features.map.components.MapLibreView
import dev.ruurd.photos.features.viewer.LocationEditState
import dev.ruurd.photos.ui.theme.PhotosRadii
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import java.util.Locale

@Suppress("DEPRECATION")
@Composable
fun LocationPickerDialog(
    state: LocationEditState,
    onDismiss: () -> Unit,
    onSave: (latitude: Double?, longitude: Double?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isEditingExisting = state.initialLatitude != null && state.initialLongitude != null
    var latitudeInput by rememberSaveable(state.mediaId, state.initialLatitude) {
        mutableStateOf(state.initialLatitude?.let(::formatCoordinateInput).orEmpty())
    }
    var longitudeInput by rememberSaveable(state.mediaId, state.initialLongitude) {
        mutableStateOf(state.initialLongitude?.let(::formatCoordinateInput).orEmpty())
    }
    var isCoordinatesDirty by rememberSaveable(
        state.mediaId,
        state.initialLatitude,
        state.initialLongitude,
    ) {
        mutableStateOf(false)
    }
    var showManualInput by rememberSaveable { mutableStateOf(false) }

    val selectedLatitude = latitudeInput.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val selectedLongitude = longitudeInput.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val latitudeOutOfRange = latitudeInput.isNotBlank() &&
        (selectedLatitude == null || selectedLatitude !in -90.0..90.0)
    val longitudeOutOfRange = longitudeInput.isNotBlank() &&
        (selectedLongitude == null || selectedLongitude !in -180.0..180.0)
    val coordinatesValid = selectedLatitude != null &&
        selectedLongitude != null &&
        MediaMutationPolicy.isValidCoordinates(selectedLatitude, selectedLongitude)
    val cardinalLabel = if (coordinatesValid) {
        MediaMutationPolicy.formatCardinalCoordinates(selectedLatitude, selectedLongitude)
    } else {
        null
    }

    // Place search (submit-only async Geocoder; minSdk 35 so the API 33+ listener overload is
    // always available; Geocoder.isPresent() is not deprecated and gates the field).
    val geocoderAvailable = remember { Geocoder.isPresent() }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchGeneration by remember { mutableIntStateOf(0) }
    var mapInstance by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var pinMarker by remember { mutableStateOf<Marker?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            searchGeneration++
            val map = mapInstance
            val marker = pinMarker
            if (map != null && marker != null) {
                try {
                    map.removeMarker(marker)
                } catch (_: Exception) {
                    // MapView may already be detached during dialog teardown.
                }
            }
            pinMarker = null
        }
    }

    LaunchedEffect(mapInstance, styleReady, selectedLatitude, selectedLongitude, coordinatesValid) {
        val map = mapInstance ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        pinMarker?.let { old ->
            try {
                map.removeMarker(old)
            } catch (_: Exception) {
                // The style may have been recreated underneath the old marker.
            }
        }
        pinMarker = null
        if (coordinatesValid) {
            pinMarker = map.addMarker(
                MarkerOptions()
                    .position(LatLng(selectedLatitude, selectedLongitude))
                    .icon(IconFactory.getInstance(context).defaultMarker()),
            )
        }
    }

    Dialog(
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        // Inside the Dialog composition so it registers on the dialog's back dispatcher.
        BackHandler {
            if (!state.isSaving) onDismiss()
        }
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 16.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (isEditingExisting) "Edit Location" else "Add Location",
                    style = MaterialTheme.typography.titleLarge,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(PhotosRadii.NestedCard)),
                ) {
                    MapLibreView(
                        stylePreset = resolveMapStylePreset(null, isSystemInDarkTheme()),
                        modifier = Modifier.fillMaxSize(),
                        initialCamera = remember(state.mediaId, state.initialLatitude, state.initialLongitude) {
                            if (state.initialLatitude != null && state.initialLongitude != null) {
                                MapInitialCamera.Center(state.initialLatitude, state.initialLongitude, 12.0)
                            } else {
                                MapInitialCamera.Center(20.0, 0.0, 2.0)
                            }
                        },
                        onMapReady = { map -> mapInstance = map },
                        onStyleLoaded = { _ -> styleReady = true },
                        onMapClick = { latLng ->
                            if (!state.isSaving) {
                                latitudeInput = formatCoordinateInput(latLng.latitude)
                                longitudeInput = formatCoordinateInput(latLng.longitude)
                                isCoordinatesDirty = true
                            }
                        },
                    )
                }

                if (coordinatesValid && cardinalLabel != null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(enabled = !state.isSaving) {
                                val coordinateText = String.format(
                                    Locale.US,
                                    "%.6f, %.6f",
                                    selectedLatitude,
                                    selectedLongitude,
                                )
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText("Coordinates", coordinateText),
                                )
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.LocationOn,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = cardinalLabel,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                Text(
                    text = "Tap the map to place the pin",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                TextButton(
                    onClick = { showManualInput = !showManualInput },
                    enabled = !state.isSaving,
                ) {
                    Text(if (showManualInput) "Hide input" else "Enter manually")
                }

                if (showManualInput) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedTextField(
                            value = latitudeInput,
                            onValueChange = {
                                latitudeInput = it
                                isCoordinatesDirty = true
                            },
                            label = { Text("Latitude") },
                            singleLine = true,
                            enabled = !state.isSaving,
                            isError = latitudeOutOfRange,
                            supportingText = if (latitudeOutOfRange) {
                                { Text("Latitude must be between -90 and 90") }
                            } else {
                                null
                            },
                            // KeyboardType.Decimal omits the minus sign on many Android IMEs.
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                autoCorrectEnabled = false,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = longitudeInput,
                            onValueChange = {
                                longitudeInput = it
                                isCoordinatesDirty = true
                            },
                            label = { Text("Longitude") },
                            singleLine = true,
                            enabled = !state.isSaving,
                            isError = longitudeOutOfRange,
                            supportingText = if (longitudeOutOfRange) {
                                { Text("Longitude must be between -180 and 180") }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                autoCorrectEnabled = false,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (geocoderAvailable) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = {
                            searchQuery = it
                            searchError = null
                        },
                        label = { Text("Search place") },
                        singleLine = true,
                        enabled = !state.isSaving,
                        isError = searchError != null,
                        supportingText = searchError?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                val query = searchQuery.trim()
                                if (query.isNotEmpty()) {
                                    submitPlaceSearch(
                                        context = context,
                                        query = query,
                                        generation = ++searchGeneration,
                                        isCurrent = { gen -> gen == searchGeneration },
                                        onResult = { result ->
                                            latitudeInput = formatCoordinateInput(result.latitude)
                                            longitudeInput = formatCoordinateInput(result.longitude)
                                            isCoordinatesDirty = true
                                            searchError = null
                                            mapInstance?.let { map ->
                                                map.animateCamera(
                                                    CameraUpdateFactory.newLatLngZoom(
                                                        LatLng(result.latitude, result.longitude),
                                                        12.0,
                                                    ),
                                                )
                                            }
                                        },
                                        onError = { generation ->
                                            if (generation == searchGeneration) {
                                                searchError = "No place found"
                                            }
                                        },
                                        onUnavailable = {
                                            searchGeneration++
                                            searchError = "Search isn't available"
                                        },
                                    )
                                }
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                state.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isEditingExisting) {
                        TextButton(
                            onClick = { onSave(null, null) },
                            enabled = !state.isSaving,
                        ) {
                            Text(
                                text = "Remove location",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = onDismiss,
                        enabled = !state.isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (isCoordinatesDirty) {
                                onSave(selectedLatitude, selectedLongitude)
                            } else {
                                onSave(state.initialLatitude, state.initialLongitude)
                            }
                        },
                        enabled = coordinatesValid && !state.isSaving,
                    ) {
                        if (state.isSaving) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Saving…")
                        } else {
                            Text("Save")
                        }
                    }
                }
            }
        }
    }
}

private data class PlaceSearchResult(
    val latitude: Double,
    val longitude: Double,
)

private fun formatCoordinateInput(value: Double): String = String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')

private fun submitPlaceSearch(
    context: Context,
    query: String,
    generation: Int,
    isCurrent: (Int) -> Boolean,
    onResult: (PlaceSearchResult) -> Unit,
    onError: (Int) -> Unit,
    onUnavailable: () -> Unit,
) {
    val mainHandler = Handler(Looper.getMainLooper())
    val geocoder = Geocoder(context, Locale.getDefault())
    val submitted = runCatching {
        geocoder.getFromLocationName(
            query,
            1,
            object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    if (!isCurrent(generation)) return
                    val first = addresses.firstOrNull()
                    mainHandler.post {
                        if (!isCurrent(generation)) return@post
                        if (first == null) {
                            onError(generation)
                        } else {
                            onResult(PlaceSearchResult(first.latitude, first.longitude))
                        }
                    }
                }

                override fun onError(errorMessage: String?) {
                    mainHandler.post {
                        if (isCurrent(generation)) onError(generation)
                    }
                }
            },
        )
    }
    if (submitted.isFailure) {
        mainHandler.post {
            if (isCurrent(generation)) onUnavailable()
        }
    }
}
