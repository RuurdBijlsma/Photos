package dev.ruurd.photos.data.repository

import dev.ruurd.photos.core.common.AppDispatchers
import dev.ruurd.photos.domain.model.TimelineGroupingMode
import dev.ruurd.photos.domain.repository.PeopleRepository
import dev.ruurd.photos.domain.repository.TimelineProjectionSource
import dev.ruurd.photos.domain.repository.TimelineProjectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
            if (peopleRepository.personMedia.value[personId] == null) {
                launch { peopleRepository.refreshPersonMedia(personId) }
            }
            emitAll(
                peopleRepository.observePersonMedia(personId).map { media ->
                    if (media == null) {
                        TimelineProjectionState.Loading
                    } else {
                        TimelineProjectionState.Loaded(
                            hydrator.hydrate(
                                items = media.items,
                                groupingMode = TimelineGroupingMode.BY_MONTH,
                                linkLocalCopies = true,
                            ),
                        )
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
