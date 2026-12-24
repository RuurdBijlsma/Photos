package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.PeopleRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * `ViewerSource.Person` fallback projection for viewers created without the entry's
 * `PersonDetailViewModel` override (e.g. a restored/detached viewer). Subscription-scoped so
 * closing the viewer stops the cache observer instead of leaking one in `applicationScope`.
 */
class PersonProjectionSource(
    private val personId: String,
    private val peopleRepository: PeopleRepository,
    private val hydrator: RemoteMediaHydrator,
    scope: CoroutineScope,
    dispatchers: AppDispatchers,
) : TimelineProjectionSource {

    override val state: StateFlow<TimelineProjectionState> = flow {
        coroutineScope {
            val refreshFailed = MutableStateFlow(false)
            if (peopleRepository.personMedia.value[personId] == null) {
                launch {
                    val result = peopleRepository.refreshPersonMedia(personId)
                    if (result.isFailure) refreshFailed.value = true
                }
            }
            emitAll(
                combine(
                    peopleRepository.observePersonMedia(personId),
                    refreshFailed,
                ) { media, failed ->
                    when {
                        media != null -> TimelineProjectionState.Loaded(
                            hydrator.hydrate(
                                items = media.items,
                                groupingMode = TimelineGroupingMode.BY_MONTH,
                                linkLocalCopies = true,
                            ),
                        )

                        failed -> TimelineProjectionState.Loaded(persistentListOf())

                        else -> TimelineProjectionState.Loading
                    }
                },
            )
        }
    }
        .flowOn(dispatchers.default)
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS),
            initialValue = TimelineProjectionState.Loading,
        )

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
    }
}
