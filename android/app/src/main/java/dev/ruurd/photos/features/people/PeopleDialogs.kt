package dev.ruurd.photos.features.people

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.ui.theme.PhotosRadii
import kotlinx.collections.immutable.ImmutableList

@Stable
class PeopleEditActions(
    val onDraftChanged: (String) -> Unit,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
    val onPickerSelected: (Person) -> Unit,
    val onRetryPeopleLoad: () -> Unit,
)

@Composable
fun PeopleEditDialogHost(
    state: PeopleEditState,
    actions: PeopleEditActions,
    baseUrl: String,
    isOnline: Boolean,
    modifier: Modifier = Modifier,
) {
    when (val dialog = state.dialog) {
        PeopleEditDialog.None -> Unit

        is PeopleEditDialog.Name -> PersonNameDialog(
            person = dialog.person,
            draft = state.draft,
            suggestions = state.suggestions,
            isPeopleLoaded = state.isPeopleLoaded,
            isLoadingPeople = state.isLoadingPeople,
            peopleLoadFailed = state.peopleLoadFailed,
            isSaving = state.isSaving,
            error = state.error,
            baseUrl = baseUrl,
            isOnline = isOnline,
            onDraftChanged = actions.onDraftChanged,
            onConfirm = actions.onConfirm,
            onDismiss = actions.onDismiss,
            onRetryPeopleLoad = actions.onRetryPeopleLoad,
            modifier = modifier,
        )

        is PeopleEditDialog.Merge -> MergePersonDialog(
            source = dialog.source,
            target = dialog.target,
            isSaving = state.isSaving,
            error = state.error,
            baseUrl = baseUrl,
            isOnline = isOnline,
            onConfirm = actions.onConfirm,
            onDismiss = actions.onDismiss,
            modifier = modifier,
        )

        is PeopleEditDialog.NameMerge -> NameMergedPersonDialog(
            draft = state.draft,
            suggestions = state.suggestions,
            isLoadingPeople = state.isLoadingPeople,
            peopleLoadFailed = state.peopleLoadFailed,
            isSaving = state.isSaving,
            error = state.error,
            baseUrl = baseUrl,
            isOnline = isOnline,
            onDraftChanged = actions.onDraftChanged,
            onConfirm = actions.onConfirm,
            onDismiss = actions.onDismiss,
            onRetryPeopleLoad = actions.onRetryPeopleLoad,
            modifier = modifier,
            isPeopleLoaded = state.isPeopleLoaded,
        )

        is PeopleEditDialog.Picker -> MergePersonPickerDialog(
            current = dialog.current,
            options = state.pickerOptions,
            isPeopleLoaded = state.isPeopleLoaded,
            isLoadingPeople = state.isLoadingPeople,
            peopleLoadFailed = state.peopleLoadFailed,
            baseUrl = baseUrl,
            isOnline = isOnline,
            onSelect = actions.onPickerSelected,
            onDismiss = actions.onDismiss,
            onRetryPeopleLoad = actions.onRetryPeopleLoad,
            modifier = modifier,
        )
    }
}

@Composable
fun PersonNameDialog(
    person: Person,
    draft: String,
    suggestions: ImmutableList<Person>,
    isPeopleLoaded: Boolean,
    isLoadingPeople: Boolean,
    peopleLoadFailed: Boolean,
    isSaving: Boolean,
    error: String?,
    baseUrl: String,
    isOnline: Boolean,
    onDraftChanged: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onRetryPeopleLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val canSave = isPeopleLoaded && isOnline && !isSaving
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(person.id) {
        withFrameNanos { }
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Edit person name",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                PersonNameTextField(
                    draft = draft,
                    supportingText = if (!isOnline) {
                        "Connect to save changes."
                    } else {
                        "Leave blank to mark as unnamed."
                    },
                    enabled = !isSaving,
                    canSubmit = canSave,
                    focusRequester = focusRequester,
                    onDraftChanged = onDraftChanged,
                    onSubmit = onConfirm,
                )

                PersonNameSuggestionsSection(
                    suggestions = suggestions,
                    isLoadingPeople = isLoadingPeople,
                    peopleLoadFailed = peopleLoadFailed,
                    isSaving = isSaving,
                    baseUrl = baseUrl,
                    onSelectSuggestion = onDraftChanged,
                    onRetryPeopleLoad = onRetryPeopleLoad,
                )

                error?.let { message ->
                    DialogErrorBanner(message = message)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onConfirm,
                        enabled = canSave,
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Save")
                    }
                }
            }
        }
    }
}

@Composable
fun MergePersonDialog(
    source: Person,
    target: Person,
    isSaving: Boolean,
    error: String?,
    baseUrl: String,
    isOnline: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resultName = remember(source, target) { mergeResultName(source, target) }
    val resultPreviewPerson = remember(source, target) {
        when {
            !source.faceThumbId.isNullOrBlank() -> source
            !target.faceThumbId.isNullOrBlank() -> target
            else -> source
        }
    }
    val totalCount = source.photoCount + target.photoCount

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GroupAdd,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Are these the same person?",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "They can be merged together",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f),
                    ) {
                        PersonAvatar(
                            person = target,
                            baseUrl = baseUrl,
                            size = 64.dp,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = photoCountText(target.photoCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f),
                    ) {
                        PersonAvatar(
                            person = source,
                            baseUrl = baseUrl,
                            size = 72.dp,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = photoCountText(source.photoCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "MERGED",
                    style = MaterialTheme.typography.labelMedium.copy(
                        letterSpacing = 0.05.em,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))
                PersonAvatar(
                    person = resultPreviewPerson,
                    baseUrl = baseUrl,
                    size = 100.dp,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = resultName ?: "Unnamed",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (resultName == null) FontWeight.Normal else FontWeight.SemiBold,
                        fontStyle = if (resultName == null) FontStyle.Italic else FontStyle.Normal,
                    ),
                    color = if (resultName == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = photoCountText(totalCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!isOnline) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Connect to merge people.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }

                error?.let { message ->
                    Spacer(modifier = Modifier.height(12.dp))
                    DialogErrorBanner(message = message)
                }

                Spacer(modifier = Modifier.height(22.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isSaving,
                    ) {
                        Text("No, keep separate")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onConfirm,
                        enabled = isOnline && !isSaving,
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Merge")
                    }
                }
            }
        }
    }
}

@Composable
fun NameMergedPersonDialog(
    draft: String,
    suggestions: ImmutableList<Person>,
    isLoadingPeople: Boolean,
    peopleLoadFailed: Boolean,
    isSaving: Boolean,
    error: String?,
    baseUrl: String,
    isOnline: Boolean,
    onDraftChanged: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onRetryPeopleLoad: () -> Unit,
    modifier: Modifier = Modifier,
    isPeopleLoaded: Boolean = true,
) {
    val canConfirm = draft.trim().isNotEmpty() && isPeopleLoaded && isOnline && !isSaving
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        withFrameNanos { }
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Name merged person",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Give this person a name before merging these two groups.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PersonNameTextField(
                    draft = draft,
                    supportingText = if (!isOnline) "Connect to merge people." else null,
                    enabled = !isSaving,
                    canSubmit = canConfirm,
                    focusRequester = focusRequester,
                    onDraftChanged = onDraftChanged,
                    onSubmit = onConfirm,
                )

                PersonNameSuggestionsSection(
                    suggestions = suggestions,
                    isLoadingPeople = isLoadingPeople,
                    peopleLoadFailed = peopleLoadFailed,
                    isSaving = isSaving,
                    baseUrl = baseUrl,
                    onSelectSuggestion = onDraftChanged,
                    onRetryPeopleLoad = onRetryPeopleLoad,
                )

                error?.let { message ->
                    DialogErrorBanner(message = message)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !isSaving,
                    ) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onConfirm,
                        enabled = canConfirm,
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text("Merge")
                    }
                }
            }
        }
    }
}

@Composable
fun MergePersonPickerDialog(
    current: Person,
    options: ImmutableList<Person>,
    isPeopleLoaded: Boolean,
    isLoadingPeople: Boolean,
    peopleLoadFailed: Boolean,
    baseUrl: String,
    isOnline: Boolean,
    onSelect: (Person) -> Unit,
    onDismiss: () -> Unit,
    onRetryPeopleLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentLabel = current.displayName ?: "Unnamed"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(PhotosRadii.Dialog),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Merge with…",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Choose the person to keep when merging $currentLabel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                when {
                    isLoadingPeople -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "Loading people…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    peopleLoadFailed -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Couldn't load people",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = onRetryPeopleLoad) {
                            Text("Retry")
                        }
                    }

                    isPeopleLoaded && options.isEmpty() -> Text(
                        text = "There's no one else to merge with yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )

                    else -> LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(
                            items = options,
                            key = { it.id },
                            contentType = { "merge_picker_person" },
                        ) { option ->
                            val label = option.displayName ?: "Unnamed"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = isOnline) { onSelect(option) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PersonAvatar(
                                    person = option,
                                    baseUrl = baseUrl,
                                    size = 40.dp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (option.isUnnamed) {
                                                FontWeight.Normal
                                            } else {
                                                FontWeight.Medium
                                            },
                                            fontStyle = if (option.isUnnamed) {
                                                FontStyle.Italic
                                            } else {
                                                FontStyle.Normal
                                            },
                                        ),
                                        color = if (option.isUnnamed) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = photoCountText(option.photoCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                if (!isOnline) {
                    Text(
                        text = "Connect to merge people.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonNameTextField(
    draft: String,
    supportingText: String?,
    enabled: Boolean,
    canSubmit: Boolean,
    focusRequester: FocusRequester,
    onDraftChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = draft,
        onValueChange = onDraftChanged,
        label = { Text("Name") },
        placeholder = { Text("Unnamed") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
            )
        },
        trailingIcon = {
            if (draft.isNotEmpty() && enabled) {
                IconButton(onClick = { onDraftChanged("") }) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear name",
                    )
                }
            }
        },
        supportingText = supportingText?.let { text -> { Text(text) } },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = { if (canSubmit) onSubmit() },
        ),
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focusRequester),
    )
}

@Composable
private fun PersonNameSuggestionsSection(
    suggestions: ImmutableList<Person>,
    isLoadingPeople: Boolean,
    peopleLoadFailed: Boolean,
    isSaving: Boolean,
    baseUrl: String,
    onSelectSuggestion: (String) -> Unit,
    onRetryPeopleLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        isLoadingPeople -> Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "Loading existing names…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        peopleLoadFailed -> Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Couldn't load existing names",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetryPeopleLoad) {
                Text("Retry")
            }
        }

        suggestions.isNotEmpty() -> LazyColumn(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(
                items = suggestions,
                key = { it.id },
                contentType = { "name_suggestion" },
            ) { suggestion ->
                val suggestionName = suggestion.displayName ?: return@items
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !isSaving) {
                            onSelectSuggestion(suggestionName)
                        }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PersonAvatar(
                        person = suggestion,
                        baseUrl = baseUrl,
                        size = 36.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = suggestionName,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = photoCountText(suggestion.photoCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DialogErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(PhotosRadii.NestedCard),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(12.dp),
        )
    }
}
