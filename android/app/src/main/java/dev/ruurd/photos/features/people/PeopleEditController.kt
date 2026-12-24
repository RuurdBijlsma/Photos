package dev.ruurd.photos.features.people

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.repository.PeopleRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
sealed interface PeopleEditDialog {
    data object None : PeopleEditDialog

    @Immutable
    data class Name(val person: Person) : PeopleEditDialog

    @Immutable
    data class Merge(val source: Person, val target: Person) : PeopleEditDialog

    @Immutable
    data class NameMerge(
        val source: Person,
        val target: Person,
        val hasNamedSourceForMerge: Boolean = false,
    ) : PeopleEditDialog

    @Immutable
    data class Picker(val current: Person) : PeopleEditDialog
}

@Immutable
data class PeopleEditState(
    val dialog: PeopleEditDialog = PeopleEditDialog.None,
    val draft: String = "",
    val suggestions: ImmutableList<Person> = persistentListOf(),
    val pickerOptions: ImmutableList<Person> = persistentListOf(),
    val isPeopleLoaded: Boolean = false,
    val isLoadingPeople: Boolean = false,
    val peopleLoadFailed: Boolean = false,
    val isSaving: Boolean = false,
    val error: String? = null,
) {
    val isListDialog: Boolean
        get() = dialog is PeopleEditDialog.Name ||
            dialog is PeopleEditDialog.NameMerge ||
            dialog is PeopleEditDialog.Picker

    val isOpen: Boolean
        get() = dialog != PeopleEditDialog.None
}

sealed interface PeopleEditEvent {
    data class PersonMerged(
        val sourceId: String,
        val targetId: String,
        val confirmationMessage: String? = null,
    ) : PeopleEditEvent
}

class PeopleEditController(
    private val peopleRepository: PeopleRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PeopleEditState())
    val state: StateFlow<PeopleEditState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<PeopleEditEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<PeopleEditEvent> = _events.asSharedFlow()

    private var suggestionIndex: ImmutableList<NameSuggestion> = persistentListOf()

    init {
        scope.launch {
            peopleRepository.people.collect { people -> refreshDerivedState(people) }
        }
        scope.launch {
            peopleRepository.peopleLoadState.collect { loadState ->
                when (loadState) {
                    PeopleLoadState.Loaded -> applyPeopleLoaded(peopleRepository.people.value)

                    is PeopleLoadState.Error -> {
                        _state.update { state ->
                            if (state.isListDialog && !state.isPeopleLoaded && !state.isLoadingPeople) {
                                state.copy(peopleLoadFailed = true)
                            } else {
                                state
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    fun requestRename(person: Person) {
        if (_state.value.isSaving) return
        openSuggestionDialog(
            dialog = PeopleEditDialog.Name(person),
            excludePersonIds = setOf(person.id),
            initialDraft = person.name.orEmpty(),
        )
    }

    fun requestMergePicker(current: Person) {
        if (_state.value.isSaving) return
        val people = peopleRepository.people.value
        val loaded = peopleRepository.hasLoadedPeople
        suggestionIndex = persistentListOf()
        _state.value = PeopleEditState(
            dialog = PeopleEditDialog.Picker(current),
            pickerOptions = if (loaded) buildMergePickerOptions(people, current.id) else persistentListOf(),
            isPeopleLoaded = loaded,
            isLoadingPeople = !loaded,
        )
        scope.launch { ensurePeopleLoadedForDialog() }
    }

    fun requestMerge(source: Person, target: Person) {
        if (_state.value.isSaving || source.id == target.id) return
        if (source.isUnnamed && target.isUnnamed) {
            openSuggestionDialog(
                dialog = PeopleEditDialog.NameMerge(source = source, target = target),
                excludePersonIds = setOf(source.id, target.id),
                initialDraft = "",
            )
        } else {
            suggestionIndex = persistentListOf()
            _state.value = PeopleEditState(
                dialog = PeopleEditDialog.Merge(source = source, target = target),
            )
        }
    }

    private fun openSuggestionDialog(
        dialog: PeopleEditDialog,
        excludePersonIds: Set<String>,
        initialDraft: String,
    ) {
        val people = peopleRepository.people.value
        val loaded = peopleRepository.hasLoadedPeople
        suggestionIndex = buildNameSuggestionIndex(people, excludePersonIds)
        _state.value = PeopleEditState(
            dialog = dialog,
            draft = initialDraft,
            suggestions = if (loaded) filterNameSuggestions(suggestionIndex, initialDraft) else persistentListOf(),
            isPeopleLoaded = loaded,
            isLoadingPeople = !loaded,
        )
        scope.launch { ensurePeopleLoadedForDialog() }
    }

    fun onPickerSelected(selected: Person) {
        val currentState = _state.value
        val picker = currentState.dialog as? PeopleEditDialog.Picker ?: return
        if (currentState.isSaving || selected.id == picker.current.id) return
        requestMerge(source = selected, target = picker.current)
    }

    fun onDraftChanged(value: String) {
        val currentState = _state.value
        if (currentState.isSaving) return
        when (val dialog = currentState.dialog) {
            is PeopleEditDialog.Name -> {
                _state.value = currentState.copy(
                    draft = value,
                    suggestions = if (currentState.isPeopleLoaded) {
                        filterNameSuggestions(suggestionIndex, value)
                    } else {
                        persistentListOf()
                    },
                    error = null,
                )
            }

            is PeopleEditDialog.NameMerge -> {
                val updatedDialog = if (dialog.hasNamedSourceForMerge) {
                    dialog.copy(hasNamedSourceForMerge = false)
                } else {
                    dialog
                }
                _state.value = currentState.copy(
                    dialog = updatedDialog,
                    draft = value,
                    suggestions = if (currentState.isPeopleLoaded) {
                        filterNameSuggestions(suggestionIndex, value)
                    } else {
                        persistentListOf()
                    },
                    error = null,
                )
            }

            else -> Unit
        }
    }

    fun confirm() {
        val currentState = _state.value
        if (currentState.isSaving) return
        when (val dialog = currentState.dialog) {
            PeopleEditDialog.None -> Unit
            is PeopleEditDialog.Name -> confirmName(currentState, dialog)
            is PeopleEditDialog.Merge -> confirmMerge(dialog)
            is PeopleEditDialog.NameMerge -> confirmNameMerge(currentState, dialog)
            is PeopleEditDialog.Picker -> Unit
        }
    }

    fun dismiss() {
        if (_state.value.isSaving) return
        clearDialog()
    }

    fun retryPeopleLoad() {
        val currentState = _state.value
        if (!currentState.isListDialog || currentState.isLoadingPeople) return
        _state.update {
            it.copy(
                isLoadingPeople = true,
                peopleLoadFailed = false,
                error = null,
            )
        }
        scope.launch { ensurePeopleLoadedForDialog() }
    }

    private fun confirmName(state: PeopleEditState, dialog: PeopleEditDialog.Name) {
        if (!state.isPeopleLoaded) return
        if (isUnchangedPersonName(state.draft, dialog.person.name)) {
            clearDialog()
            return
        }
        val trimmed = normalizePersonName(state.draft)
        val collision = findNameCollision(
            people = peopleRepository.people.value,
            currentPersonId = dialog.person.id,
            name = state.draft,
        )
        _state.update { current ->
            if (current.dialog == dialog) current.copy(isSaving = true, error = null) else current
        }
        scope.launch {
            val result = peopleRepository.updatePersonName(dialog.person.id, trimmed)
            result.fold(
                onSuccess = {
                    if (collision == null) {
                        if (_state.value.dialog == dialog) clearDialog()
                    } else {
                        val renamedCurrent = dialog.person.copy(name = trimmed)
                        val pair = selectCollisionMergePair(renamedCurrent, collision)
                        _state.update { current ->
                            if (current.dialog == dialog) {
                                PeopleEditState(
                                    dialog = PeopleEditDialog.Merge(
                                        source = pair.source,
                                        target = pair.target,
                                    ),
                                )
                            } else {
                                current
                            }
                        }
                    }
                },
                onFailure = {
                    _state.update { current ->
                        if (current.dialog == dialog) {
                            current.copy(
                                isSaving = false,
                                error = NAME_UPDATE_ERROR,
                            )
                        } else {
                            current
                        }
                    }
                },
            )
        }
    }

    private fun confirmMerge(dialog: PeopleEditDialog.Merge) {
        if (_state.value.dialog != dialog) return
        _state.update { it.copy(isSaving = true, error = null) }
        scope.launch {
            val result = peopleRepository.mergePeople(dialog.source.id, dialog.target.id)
            if (_state.value.dialog != dialog) return@launch
            result.fold(
                onSuccess = {
                    clearDialog()
                    _events.emit(
                        PeopleEditEvent.PersonMerged(
                            sourceId = dialog.source.id,
                            targetId = dialog.target.id,
                        ),
                    )
                },
                onFailure = {
                    _state.update { current ->
                        if (current.dialog == dialog) {
                            current.copy(
                                isSaving = false,
                                error = MERGE_ERROR,
                            )
                        } else {
                            current
                        }
                    }
                },
            )
        }
    }

    private fun confirmNameMerge(state: PeopleEditState, dialog: PeopleEditDialog.NameMerge) {
        if (!state.isPeopleLoaded) return
        val trimmed = normalizePersonName(state.draft) ?: return
        if (_state.value.dialog != dialog) return
        val collision = findNameCollision(
            people = peopleRepository.people.value,
            excludePersonIds = setOf(dialog.source.id, dialog.target.id),
            name = trimmed,
        )
        _state.update { it.copy(isSaving = true, error = null) }
        scope.launch {
            var activeDialog = dialog
            if (!dialog.hasNamedSourceForMerge) {
                val patchResult = peopleRepository.updatePersonName(dialog.source.id, trimmed)
                if (patchResult.isFailure) {
                    _state.update { current ->
                        if (isSameNameMergeDialog(current.dialog, dialog.source.id, dialog.target.id)) {
                            current.copy(
                                isSaving = false,
                                error = NAME_MERGE_NAME_ERROR,
                            )
                        } else {
                            current
                        }
                    }
                    return@launch
                }
                activeDialog = dialog.copy(
                    source = dialog.source.copy(name = trimmed),
                    hasNamedSourceForMerge = true,
                )
                _state.update { current ->
                    if (isSameNameMergeDialog(current.dialog, dialog.source.id, dialog.target.id)) {
                        current.copy(dialog = activeDialog, isSaving = true, error = null)
                    } else {
                        current
                    }
                }
            }
            val mergeResult = peopleRepository.mergePeople(dialog.source.id, dialog.target.id)
            if (!isSameNameMergeDialog(_state.value.dialog, activeDialog.source.id, activeDialog.target.id)) {
                return@launch
            }
            mergeResult.fold(
                onSuccess = {
                    if (collision == null) {
                        clearDialog()
                        _events.emit(
                            PeopleEditEvent.PersonMerged(
                                sourceId = dialog.source.id,
                                targetId = dialog.target.id,
                                confirmationMessage = "Merged into $trimmed",
                            ),
                        )
                    } else {
                        val people = peopleRepository.people.value
                        val sourcePerson = people.firstOrNull { it.id == dialog.source.id }
                        val mergedSource = if (
                            sourcePerson != null &&
                            peopleRepository.peopleLoadState.value is PeopleLoadState.Loaded
                        ) {
                            sourcePerson.copy(name = trimmed)
                        } else {
                            (sourcePerson ?: dialog.source).copy(
                                name = trimmed,
                                photoCount = dialog.source.photoCount + dialog.target.photoCount,
                            )
                        }
                        val existing = people.firstOrNull { it.id == collision.id } ?: collision
                        val pair = selectCollisionMergePair(mergedSource, existing)
                        suggestionIndex = persistentListOf()
                        _state.value = PeopleEditState(
                            dialog = PeopleEditDialog.Merge(
                                source = pair.source,
                                target = pair.target,
                            ),
                        )
                    }
                },
                onFailure = {
                    _state.update { current ->
                        if (isSameNameMergeDialog(current.dialog, activeDialog.source.id, activeDialog.target.id)) {
                            current.copy(
                                dialog = activeDialog,
                                isSaving = false,
                                error = MERGE_ERROR,
                            )
                        } else {
                            current
                        }
                    }
                },
            )
        }
    }

    private suspend fun ensurePeopleLoadedForDialog() {
        val result = peopleRepository.ensurePeopleLoaded()
        if (!_state.value.isListDialog) return
        result.fold(
            onSuccess = { applyPeopleLoaded(peopleRepository.people.value) },
            onFailure = {
                _state.update { current ->
                    if (!current.isListDialog) {
                        current
                    } else if (current.isPeopleLoaded) {
                        current.copy(isLoadingPeople = false)
                    } else {
                        current.copy(
                            isLoadingPeople = false,
                            peopleLoadFailed = true,
                        )
                    }
                }
            },
        )
    }

    private fun refreshDerivedState(people: ImmutableList<Person>) {
        val dialog = _state.value.dialog
        val excludeIds = suggestionExcludedIds(dialog)
        when {
            excludeIds != null -> {
                suggestionIndex = buildNameSuggestionIndex(people, excludeIds)
                _state.update { state ->
                    if (state.dialog == dialog) {
                        state.copy(
                            suggestions = if (state.isPeopleLoaded) {
                                filterNameSuggestions(suggestionIndex, state.draft)
                            } else {
                                persistentListOf()
                            },
                        )
                    } else {
                        state
                    }
                }
            }

            dialog is PeopleEditDialog.Picker -> {
                _state.update { state ->
                    if (state.dialog == dialog) {
                        state.copy(
                            pickerOptions = if (state.isPeopleLoaded) {
                                buildMergePickerOptions(people, dialog.current.id)
                            } else {
                                persistentListOf()
                            },
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    private fun applyPeopleLoaded(people: ImmutableList<Person>) {
        val dialog = _state.value.dialog
        val excludeIds = suggestionExcludedIds(dialog)
        when {
            excludeIds != null -> {
                suggestionIndex = buildNameSuggestionIndex(people, excludeIds)
                _state.update { state ->
                    if (state.dialog == dialog) {
                        state.copy(
                            suggestions = filterNameSuggestions(suggestionIndex, state.draft),
                            isPeopleLoaded = true,
                            isLoadingPeople = false,
                            peopleLoadFailed = false,
                        )
                    } else {
                        state
                    }
                }
            }

            dialog is PeopleEditDialog.Picker -> {
                _state.update { state ->
                    if (state.dialog == dialog) {
                        state.copy(
                            pickerOptions = buildMergePickerOptions(people, dialog.current.id),
                            isPeopleLoaded = true,
                            isLoadingPeople = false,
                            peopleLoadFailed = false,
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    private fun suggestionExcludedIds(dialog: PeopleEditDialog): Set<String>? = when (dialog) {
        is PeopleEditDialog.Name -> setOf(dialog.person.id)
        is PeopleEditDialog.NameMerge -> setOf(dialog.source.id, dialog.target.id)
        else -> null
    }

    private fun isSameNameMergeDialog(
        dialog: PeopleEditDialog,
        sourceId: String,
        targetId: String,
    ): Boolean = dialog is PeopleEditDialog.NameMerge &&
        dialog.source.id == sourceId &&
        dialog.target.id == targetId

    private fun clearDialog() {
        suggestionIndex = persistentListOf()
        _state.value = PeopleEditState()
    }

    private companion object {
        const val NAME_UPDATE_ERROR = "Couldn't update person"
        const val NAME_MERGE_NAME_ERROR = "Couldn't name this person"
        const val MERGE_ERROR = "Couldn't merge people"
    }
}
