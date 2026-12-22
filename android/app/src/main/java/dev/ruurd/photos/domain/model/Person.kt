package dev.ruurd.photos.domain.model

import androidx.compose.runtime.Immutable
import dev.ruurd.photos.core.network.proto.PersonInfo
import dev.ruurd.photos.core.network.proto.SimpleTimelineItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/** A server-side person cluster summary from `GET /api/people` / `GET /api/people/{id}`. */
@Immutable
data class Person(
    val id: String,
    val name: String?,
    val photoCount: Int,
    val faceThumbId: String?,
    val faceClusterIds: ImmutableList<String>,
) {
    val displayName: String? get() = name?.trim()?.takeIf { it.isNotEmpty() }

    val isUnnamed: Boolean get() = displayName == null

    val mainClusterId: String? get() = faceThumbId ?: faceClusterIds.firstOrNull()
}

/** Recognized people attached to one media item in `GET /api/photos/{cloudId}/item`. */
@Immutable
data class PersonRef(
    val id: String,
    val name: String?,
    val faceThumbId: String? = null,
)

data class PersonMedia(
    val person: Person,
    val items: ImmutableList<SimpleTimelineItem>,
)

sealed interface PeopleLoadState {
    data object Idle : PeopleLoadState

    data object Loading : PeopleLoadState

    data object Refreshing : PeopleLoadState

    data object Loaded : PeopleLoadState

    data class Error(val message: String) : PeopleLoadState
}

/** Emitted after a successful person mutation, once `mediaDetailsRepository.clear()` has run. */
data class PeopleInvalidation(
    val personId: String,
    val revision: Long,
)

class PersonNotFoundException : Exception("Person not found")

internal fun PersonInfo.toDomain(): Person = Person(
    id = id,
    name = if (hasName()) name.trim().takeIf { it.isNotEmpty() } else null,
    photoCount = photoCount,
    faceThumbId = if (hasFaceThumbId()) faceThumbId.trim().takeIf { it.isNotEmpty() } else null,
    faceClusterIds = faceClusterIdsList.toImmutableList(),
)
