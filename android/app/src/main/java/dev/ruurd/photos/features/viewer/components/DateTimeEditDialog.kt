package dev.ruurd.photos.features.viewer.components

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.ruurd.photos.domain.model.MediaMutationPolicy
import dev.ruurd.photos.features.viewer.DateTimeEditState
import dev.ruurd.photos.ui.theme.PhotosRadii
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateTimeEditDialog(
    state: DateTimeEditState,
    onDismiss: () -> Unit,
    onSave: (editedDateTime: LocalDateTime, editedOffsetSeconds: Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }

    var selectedDate by rememberSaveable(
        state.mediaId,
        state.initialDateTime,
        stateSaver = LocalDateSaver,
    ) {
        mutableStateOf(state.initialDateTime.toLocalDate())
    }
    var selectedHour by rememberSaveable(state.mediaId, state.initialDateTime) {
        mutableIntStateOf(state.initialDateTime.hour)
    }
    var selectedMinute by rememberSaveable(state.mediaId, state.initialDateTime) {
        mutableIntStateOf(state.initialDateTime.minute)
    }
    val preservedSecond = state.initialDateTime.second

    val initialOffsetText = remember(state.mediaId, state.initialOffsetSeconds) {
        state.initialOffsetSeconds?.let(MediaMutationPolicy::formatUtcOffset).orEmpty()
    }
    var offsetInput by rememberSaveable(state.mediaId, state.initialOffsetSeconds) {
        mutableStateOf(initialOffsetText)
    }

    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    val timezoneFocusRequester = remember { FocusRequester() }

    LaunchedEffect(state.mediaId, state.focusTimezone) {
        if (state.focusTimezone && state.canEditTimezone) {
            runCatching { timezoneFocusRequester.requestFocus() }
        }
    }

    val editedDateTime = LocalDateTime.of(
        selectedDate,
        LocalTime.of(selectedHour, selectedMinute, preservedSecond),
    )
    val parsedOffsetSeconds = if (state.canEditTimezone) {
        if (offsetInput.isBlank() && state.initialOffsetSeconds == null) {
            null
        } else {
            MediaMutationPolicy.parseUtcOffsetSeconds(offsetInput)
        }
    } else {
        state.initialOffsetSeconds
    }
    val isOffsetValid = !state.canEditTimezone ||
        (offsetInput.isBlank() && state.initialOffsetSeconds == null) ||
        parsedOffsetSeconds != null

    val hasDateTimeChanged = editedDateTime != state.initialDateTime
    val hasOffsetChanged = state.canEditTimezone &&
        parsedOffsetSeconds != null &&
        parsedOffsetSeconds != state.initialOffsetSeconds
    val canSave = !state.isSaving && isOffsetValid && (hasDateTimeChanged || hasOffsetChanged)

    val dateLabel = remember(selectedDate) {
        selectedDate.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault()))
    }
    val timeLabel = remember(selectedHour, selectedMinute, preservedSecond, is24Hour) {
        val pattern = if (is24Hour) "HH:mm:ss" else "h:mm:ss a"
        LocalTime.of(selectedHour, selectedMinute, preservedSecond)
            .format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    Dialog(
        onDismissRequest = { if (!state.isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !state.isSaving,
            dismissOnClickOutside = !state.isSaving,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Edit date & time",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                PickerTriggerCard(
                    icon = Icons.Outlined.CalendarToday,
                    label = "Date",
                    value = dateLabel,
                    enabled = !state.isSaving,
                    onClick = { showDatePicker = true },
                )

                PickerTriggerCard(
                    icon = Icons.Outlined.Schedule,
                    label = "Time",
                    value = timeLabel,
                    enabled = !state.isSaving,
                    onClick = { showTimePicker = true },
                )

                if (state.canEditTimezone) {
                    TimezoneOffsetEditor(
                        offsetInput = offsetInput,
                        timezoneName = state.timezoneName,
                        isError = !isOffsetValid,
                        enabled = !state.isSaving,
                        focusRequester = timezoneFocusRequester,
                        onOffsetChange = { offsetInput = it },
                        onStepHour = { deltaHours ->
                            val base = parsedOffsetSeconds ?: state.initialOffsetSeconds ?: 0
                            val stepped = (base + deltaHours * SECONDS_PER_HOUR)
                                .coerceIn(MIN_UTC_OFFSET_SECONDS, MAX_UTC_OFFSET_SECONDS)
                            offsetInput = MediaMutationPolicy.formatUtcOffset(stepped)
                        },
                    )
                } else if (state.cloudId == null) {
                    Surface(
                        shape = RoundedCornerShape(PhotosRadii.NestedCard),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Timezone offset can be edited after backup",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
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

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !state.isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(editedDateTime, parsedOffsetSeconds) },
                        enabled = canSave,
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

    if (showDatePicker) {
        val initialMillis = remember(selectedDate) {
            selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            selectedDate = Instant.ofEpochMilli(millis)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                        }
                        showDatePicker = false
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
        ViewerTimePickerDialog(
            initialHour = selectedHour,
            initialMinute = selectedMinute,
            is24Hour = is24Hour,
            onDismiss = { showTimePicker = false },
            onConfirm = { hour, minute ->
                selectedHour = hour
                selectedMinute = minute
                showTimePicker = false
            },
        )
    }
}

@Composable
private fun PickerTriggerCard(
    icon: ImageVector,
    label: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(PhotosRadii.NestedCard)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun TimezoneOffsetEditor(
    offsetInput: String,
    timezoneName: String?,
    isError: Boolean,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onOffsetChange: (String) -> Unit,
    onStepHour: (deltaHours: Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = offsetInput,
                onValueChange = onOffsetChange,
                label = { Text("Timezone offset") },
                placeholder = { Text("+02:00") },
                prefix = { Text("GMT") },
                leadingIcon = { Icon(Icons.Outlined.Public, contentDescription = null) },
                isError = isError,
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                shape = RoundedCornerShape(PhotosRadii.NestedCard),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )

            FilledTonalIconButton(
                onClick = { onStepHour(-1) },
                enabled = enabled,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Remove,
                    contentDescription = "Subtract 1 hour",
                )
            }

            FilledTonalIconButton(
                onClick = { onStepHour(1) },
                enabled = enabled,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Add 1 hour",
                )
            }
        }

        if (isError) {
            Text(
                text = "Use ±HH:MM format (e.g. +02:00 or -05:30)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        } else if (!timezoneName.isNullOrBlank()) {
            Text(
                text = timezoneName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerTimePickerDialog(
    initialHour: Int,
    initialMinute: Int,
    is24Hour: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (hour: Int, minute: Int) -> Unit,
) {
    val timePickerState = rememberTimePickerState(
        initialHour = initialHour,
        initialMinute = initialMinute,
        is24Hour = is24Hour,
    )
    var useKeyboardInput by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(PhotosRadii.Dialog),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (useKeyboardInput) "Enter time" else "Select time",
                    style = MaterialTheme.typography.titleMedium,
                )
                IconButton(onClick = { useKeyboardInput = !useKeyboardInput }) {
                    Icon(
                        imageVector = if (useKeyboardInput) {
                            Icons.Outlined.Schedule
                        } else {
                            Icons.Outlined.Keyboard
                        },
                        contentDescription = if (useKeyboardInput) {
                            "Switch to clock dial"
                        } else {
                            "Switch to keyboard input"
                        },
                    )
                }
            }
        },
        text = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (useKeyboardInput) {
                    TimeInput(state = timePickerState)
                } else {
                    TimePicker(state = timePickerState)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(timePickerState.hour, timePickerState.minute) }) {
                Text("OK")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private val LocalDateSaver: Saver<LocalDate, String> = Saver(
    save = { it.toString() },
    restore = { LocalDate.parse(it) },
)

private const val SECONDS_PER_HOUR = 3600
private const val MIN_UTC_OFFSET_SECONDS = -12 * SECONDS_PER_HOUR
private const val MAX_UTC_OFFSET_SECONDS = 14 * SECONDS_PER_HOUR
