package dev.ruurd.photos.features.people

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.domain.model.PeopleLoadState
import dev.ruurd.photos.domain.model.Person
import dev.ruurd.photos.domain.repository.PeopleRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class PeopleUiState(
    val people: ImmutableList<Person> = persistentListOf(),
    val carouselPeople: ImmutableList<Person> = persistentListOf(),
    val sections: ImmutableList<PeopleSection> = persistentListOf(),
    val gridEntries: ImmutableList<PeopleGridEntry> = persistentListOf(),
    val loadState: PeopleLoadState = PeopleLoadState.Idle,
) {
    val totalCount: Int get() = people.size
    val isLoading: Boolean get() = loadState is PeopleLoadState.Loading
    val isRefreshing: Boolean get() = loadState is PeopleLoadState.Refreshing
    val errorMessage: String? get() = (loadState as? PeopleLoadState.Error)?.message
}

/**
 * Session-scoped People state shared by the Collections carousel and the People overview screen.
 * Intentionally performs no network calls in [init] so cold start is unaffected.
 */
class PeopleViewModel(
    private val peopleRepository: PeopleRepository,
    dispatchers: AppDispatchers,
) : ViewModel() {

    private val editController = PeopleEditController(
        peopleRepository = peopleRepository,
        scope = viewModelScope,
    )

    /** Kept separate from [uiState] so edit dialog keystrokes don't recompose MainRoute. */
    val editState: StateFlow<PeopleEditState> = editController.state

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val derivedPeople = peopleRepository.people
        .map { people ->
            val sections = buildPeopleSections(people)
            DerivedPeople(
                people = people,
                carouselPeople = flattenPeopleSections(sections),
                sections = sections,
                gridEntries = buildPeopleGridEntries(sections),
            )
        }
        .flowOn(dispatchers.default)

    val uiState: StateFlow<PeopleUiState> = combine(
        derivedPeople,
        peopleRepository.peopleLoadState,
    ) { derived, loadState ->
        PeopleUiState(
            people = derived.people,
            carouselPeople = derived.carouselPeople,
            sections = derived.sections,
            gridEntries = derived.gridEntries,
            loadState = loadState,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PeopleUiState(),
    )

    init {
        viewModelScope.launch {
            editController.events.collect { event ->
                when (event) {
                    is PeopleEditEvent.PersonMerged -> {
                        event.confirmationMessage?.let { _messages.emit(it) }
                    }
                }
            }
        }
    }

    fun refreshPeople() {
        viewModelScope.launch {
            val result = peopleRepository.refreshPeople(force = true)
            if (result.isFailure && peopleRepository.people.value.isNotEmpty()) {
                _messages.emit(REFRESH_ERROR_MESSAGE)
            }
        }
    }

    fun ensureLoaded() {
        viewModelScope.launch {
            peopleRepository.ensurePeopleLoaded()
        }
    }

    fun canStartDrag(isOnline: Boolean): Boolean = isOnline && !editController.state.value.isSaving && !editController.state.value.isOpen

    fun notifyDragBlocked(isOnline: Boolean) {
        if (!isOnline) {
            _messages.tryEmit(OFFLINE_MERGE_MESSAGE)
        }
    }

    fun onPersonDropped(draggedId: String, droppedOnId: String) {
        if (draggedId == droppedOnId) return
        val editState = editController.state.value
        if (editState.isSaving || editState.isOpen) return
        val people = peopleRepository.people.value
        val dragged = people.firstOrNull { it.id == draggedId }
        val droppedOn = people.firstOrNull { it.id == droppedOnId }
        if (dragged == null || droppedOn == null) {
            _messages.tryEmit(PERSON_MISSING_MESSAGE)
            return
        }
        val drop = mergeDropDirection(dragged = dragged, droppedOn = droppedOn)
        val peopleById = mapOf(dragged.id to dragged, droppedOn.id to droppedOn)
        val source = peopleById.getValue(drop.sourceId)
        val target = peopleById.getValue(drop.targetId)
        editController.requestMerge(source = source, target = target)
    }

    fun onRequestRename(person: Person) {
        editController.requestRename(person)
    }

    fun onAccessibilityMerge(personId: String, isOnline: Boolean) {
        if (!isOnline) {
            _messages.tryEmit(OFFLINE_MERGE_MESSAGE)
            return
        }
        val person = peopleRepository.people.value.firstOrNull { it.id == personId }
        if (person == null) {
            _messages.tryEmit(PERSON_MISSING_MESSAGE)
            return
        }
        editController.requestMergePicker(person)
    }

    fun onDraftChanged(value: String) {
        editController.onDraftChanged(value)
    }

    fun onConfirmEdit() {
        editController.confirm()
    }

    fun onDismissEdit() {
        editController.dismiss()
    }

    fun onPickerSelected(person: Person) {
        editController.onPickerSelected(person)
    }

    fun onRetryPeopleLoad() {
        editController.retryPeopleLoad()
    }

    private data class DerivedPeople(
        val people: ImmutableList<Person>,
        val carouselPeople: ImmutableList<Person>,
        val sections: ImmutableList<PeopleSection>,
        val gridEntries: ImmutableList<PeopleGridEntry>,
    )

    private companion object {
        const val OFFLINE_MERGE_MESSAGE = "Connect to merge people."
        const val PERSON_MISSING_MESSAGE = "That person is no longer available."
        const val REFRESH_ERROR_MESSAGE = "Couldn't refresh people."
    }
}
